package com.akari.agent.tweak.xposed.hooks

import android.app.Activity
import android.app.Application
import android.app.Notification
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import com.akari.agent.tweak.prefs.TweakConfig
import com.akari.agent.tweak.xposed.ResolvedAnchors
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import java.lang.reflect.Modifier
import java.util.concurrent.CancellationException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * 通知链路优化（方案 A：推送到达时「抢跑预热」）：
 * - 捕获前后台追踪器 (kcz) 单例，监测真实 Activity 前台计数
 * - 优先在 PushNotificationEventHandler (lni.b) 的 afterHookedMethod 触发：
 *   1. 确保宿主原生的后台 prefetch (InteractionActionsJobService) 先以真实后台态完成调度，不被误屏蔽
 *   2. 精准过滤：跳过组汇总通知 (FLAG_GROUP_SUMMARY)、重浮通知 (reason=RESURFACE)、回复状态短暂提示 (timeoutAfter > 0)
 *      与非 Agent 渠道，仅针对真正的 agent_input_needed / agent_task_complete 新推送触发
 *   3. 预热前先取消 kcz 内部残留的 700ms 后台防抖协程 (abpn/Job)，避免刚切后台 700ms 内来推送被防抖协程覆盖回 false
 * - 超时未打开 App 自动恢复挂起并释放 WakeLock
 */
object NotificationPrewarmHook {
    private const val TAG = "AkariTweak/Prewarm"
    private val AGENT_CHANNELS = setOf("agent_input_needed", "agent_task_complete")

    @Volatile
    private var trackerInstance: Any? = null

    private val mainHandler = Handler(Looper.getMainLooper())
    private val realActivityCount = AtomicInteger(0)
    private val isPrewarming = AtomicBoolean(false)
    private var wakeLock: PowerManager.WakeLock? = null
    private var cooldownRunnable: Runnable? = null

    fun install(
        app: Application,
        classLoader: ClassLoader,
        anchors: ResolvedAnchors,
        config: TweakConfig,
    ) {
        val trackerName = anchors.foregroundTrackerClass
        if (trackerName == null) {
            XposedBridge.log("$TAG: missing foregroundTrackerClass anchor")
            return
        }

        val trackerClass = XposedHelpers.findClassIfExists(trackerName, classLoader) ?: return

        // 1. 捕获 kcz 单例 & 跟踪真实前台 Activity 数量
        XposedBridge.hookAllConstructors(trackerClass, object : XC_MethodHook() {
            override fun afterHookedMethod(param: MethodHookParam) {
                trackerInstance = param.thisObject
                XposedBridge.log("$TAG: captured ForegroundTracker (${trackerClass.name})")
            }
        })

        XposedHelpers.findAndHookMethod(
            trackerClass, "onActivityStarted", Activity::class.java,
            object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    trackerInstance = param.thisObject
                    realActivityCount.incrementAndGet()
                    // 用户已经点进 App，取消预热自动回落计时器，交还正常前台生命周期
                    cancelPrewarmTimerOnly()
                }
            }
        )

        XposedHelpers.findAndHookMethod(
            trackerClass, "onActivityStopped", Activity::class.java,
            object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    realActivityCount.updateAndGet { (it - 1).coerceAtLeast(0) }
                }
            }
        )

        // 2. 优先 Hook PushNotificationEventHandler (lni.b) afterHookedMethod，避免干扰宿主原生 prefetch 调度
        val eventHandlerClass = anchors.pushEventHandlerClass?.let {
            XposedHelpers.findClassIfExists(it, classLoader)
        }
        if (eventHandlerClass != null && hookPushEventHandler(app, eventHandlerClass, config)) {
            return
        }

        // 兜底：若未找到 lni，则仅 Hook PushNotificationCustomizer (lnf) 的 3 参主定制方法，并延迟 150ms 让原生 prefetch 先执行
        val customizerClass = anchors.pushCustomizerClass?.let {
            XposedHelpers.findClassIfExists(it, classLoader)
        } ?: return
        hookPushCustomizerFallback(app, customizerClass, config)
    }

    private fun hookPushEventHandler(
        app: Application,
        eventHandlerClass: Class<*>,
        config: TweakConfig,
    ): Boolean {
        // lni.b(ryh, List, Notification, snr, Continuation): Object
        val targetMethod = eventHandlerClass.declaredMethods.firstOrNull { method ->
            Modifier.isPublic(method.modifiers) &&
                !Modifier.isStatic(method.modifiers) &&
                !method.isSynthetic &&
                method.parameterTypes.size == 5 &&
                method.parameterTypes.any { it == Notification::class.java }
        } ?: return false

        val notificationArgIdx = targetMethod.parameterTypes.indexOfFirst { it == Notification::class.java }
        val eventInfoArgIdx = notificationArgIdx + 1

        XposedBridge.hookMethod(targetMethod, object : XC_MethodHook() {
            override fun afterHookedMethod(param: MethodHookParam) {
                if (realActivityCount.get() > 0) return

                // suspend 函数首次挂起返回 COROUTINE_SUSPENDED，此时尚未走到调度 prefetch 的收尾段，等恢复完成后再预热
                if (param.result?.toString() == "COROUTINE_SUSPENDED") return

                val notification = param.args.getOrNull(notificationArgIdx) as? Notification ?: return
                if (!isEligibleAgentNotification(notification)) return

                // 跳过 RESURFACE（重启/更新后系统重浮的旧通知，非新到达推送）
                val eventInfo = param.args.getOrNull(eventInfoArgIdx)
                if (eventInfo != null && eventInfo.toString().contains("reason=RESURFACE")) return

                triggerPrewarm(app, config, channelId = notification.channelId)
            }
        })

        XposedBridge.log("$TAG: hooked PushNotificationEventHandler (${eventHandlerClass.name}.${targetMethod.name})")
        return true
    }

    private fun hookPushCustomizerFallback(
        app: Application,
        customizerClass: Class<*>,
        config: TweakConfig,
    ) {
        // 仅 Hook 3 参主定制方法 lnf.a(ryh, rkf, sno)，跳过汇总通知 b(List, sno) 与空方法 c(rkf)
        val mainMethod = customizerClass.declaredMethods.firstOrNull { method ->
            Modifier.isPublic(method.modifiers) &&
                !Modifier.isStatic(method.modifiers) &&
                !method.isSynthetic &&
                method.parameterTypes.size == 3
        } ?: return

        XposedBridge.hookMethod(mainMethod, object : XC_MethodHook() {
            override fun afterHookedMethod(param: MethodHookParam) {
                if (realActivityCount.get() > 0) return
                // 延迟 150ms，留出 PushNotificationEventHandler.b() 以真实后台态调度原生 prefetch 的时间窗
                mainHandler.postDelayed({
                    if (realActivityCount.get() == 0) {
                        triggerPrewarm(app, config, channelId = "fallback")
                    }
                }, 150L)
            }
        })
        XposedBridge.log("$TAG: hooked PushNotificationCustomizer fallback (${customizerClass.name}.${mainMethod.name})")
    }

    private fun isEligibleAgentNotification(notification: Notification): Boolean {
        // 1. 排除分组汇总通知
        if ((notification.flags and Notification.FLAG_GROUP_SUMMARY) != 0) return false
        // 2. 排除快捷回复完成/失败后的 5 秒自动消失状态通知（lnf.java 中设置了 timeoutAfter = 5000ms）
        if (notification.timeoutAfter > 0L) return false
        // 3. 仅针对远程 Agent 任务/待输入通知渠道触发预热
        val channelId = notification.channelId
        return channelId != null && channelId in AGENT_CHANNELS
    }

    private fun triggerPrewarm(app: Application, config: TweakConfig, channelId: String?) {
        if (realActivityCount.get() > 0) return
        val tracker = trackerInstance ?: return

        val durationMs = config.prewarmWindowSeconds.coerceIn(10, 45) * 1000L
        XposedBridge.log(
            "$TAG: push arrived in background (channel=$channelId) -> prewarming WebRTC Mesh for ${durationMs}ms"
        )

        isPrewarming.set(true)
        if (config.acquirePrewarmWakeLock) {
            acquireWakeLock(app, durationMs + 2000L)
        }

        // 先取消 kcz 内部可能仍在倒计时的 700ms 后台防抖协程 (kcz.d: abpn)，避免其到期把 StateFlow 覆盖回 false
        cancelPendingDebounceJob(tracker)

        // 将 kcz 内部的 MutableStateFlow<Boolean> 置为 true，唤醒 MeshSessionManagerImpl
        setTrackerForegroundState(tracker, true)

        cooldownRunnable?.let { mainHandler.removeCallbacks(it) }
        val task = Runnable {
            if (realActivityCount.get() == 0 && isPrewarming.compareAndSet(true, false)) {
                XposedBridge.log("$TAG: prewarm window expired without user open -> suspending Mesh")
                setTrackerForegroundState(tracker, false)
            }
            releaseWakeLock()
        }
        cooldownRunnable = task
        mainHandler.postDelayed(task, durationMs)
    }

    private fun cancelPrewarmTimerOnly() {
        cooldownRunnable?.let { mainHandler.removeCallbacks(it) }
        cooldownRunnable = null
        isPrewarming.set(false)
        releaseWakeLock()
    }

    /**
     * 取消 kcz 内部正在倒计时的 700ms 后台防抖协程 Job (abpn.w(CancellationException) / cancel(CancellationException))。
     */
    private fun cancelPendingDebounceJob(tracker: Any) {
        for (field in tracker.javaClass.declaredFields) {
            if (Modifier.isStatic(field.modifiers)) continue
            runCatching {
                field.isAccessible = true
                val value = field.get(tracker) ?: return@runCatching
                val cancelMethod = value.javaClass.methods.firstOrNull { m ->
                    m.parameterTypes.size == 1 &&
                        m.parameterTypes[0] == CancellationException::class.java &&
                        m.returnType == Void.TYPE
                } ?: return@runCatching
                cancelMethod.invoke(value, null)
                field.set(tracker, null)
                XposedBridge.log("$TAG: cancelled pending 700ms background debounce job (${field.name})")
            }
        }
    }

    private fun setTrackerForegroundState(tracker: Any, foreground: Boolean) {
        val updated = HashSet<Any>()
        for (field in tracker.javaClass.declaredFields) {
            if (Modifier.isStatic(field.modifiers)) continue
            runCatching {
                field.isAccessible = true
                val value = field.get(tracker) ?: return@runCatching
                if (!updated.add(value)) return@runCatching
                val getter = value.javaClass.methods.firstOrNull {
                    it.parameterTypes.isEmpty() && (it.name == "getValue" || it.name == "e")
                } ?: return@runCatching
                val current = getter.invoke(value)
                if (current is Boolean) {
                    val setter = value.javaClass.methods.firstOrNull {
                        it.parameterTypes.size == 1 &&
                            it.parameterTypes[0] == Any::class.java &&
                            (it.name == "setValue" || it.name == "f")
                    }
                    setter?.invoke(value, foreground)
                }
            }
        }
    }

    private fun acquireWakeLock(context: Context, timeoutMs: Long) {
        runCatching {
            val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return
            val wl = wakeLock ?: pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "AkariTweak:MeshPrewarm")
                .also {
                    it.setReferenceCounted(false)
                    wakeLock = it
                }
            wl.acquire(timeoutMs)
        }
    }

    private fun releaseWakeLock() {
        runCatching {
            wakeLock?.let { if (it.isHeld) it.release() }
        }
    }
}
