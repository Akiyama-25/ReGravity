package com.akari.agent.tweak.xposed.hooks

import android.app.Activity
import android.app.Application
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
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * 通知链路优化（方案 A：推送到达时「抢跑预热」）：
 * - 捕获前后台追踪器 (kcz) 单例，监测真实 Activity 前台计数
 * - Hook 推送通知构建入口 (PushNotificationCustomizer / lnf)
 * - 后台收到通知瞬间，立即将 kcz 的全局前台 StateFlow 临时置为 true，并可选申请短时 Partial WakeLock
 * - 让 MeshSessionManagerImpl 提前完成 WebRTC 握手与远端输出同步；若超时未进 App 则自动恢复挂起
 */
object NotificationPrewarmHook {
    private const val TAG = "AkariTweak/Prewarm"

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
        val customizerName = anchors.pushCustomizerClass
        if (trackerName == null || customizerName == null) {
            XposedBridge.log("$TAG: missing anchors (tracker=$trackerName, customizer=$customizerName)")
            return
        }

        val trackerClass = XposedHelpers.findClassIfExists(trackerName, classLoader) ?: return
        val customizerClass = XposedHelpers.findClassIfExists(customizerName, classLoader) ?: return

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

        // 2. Hook PushNotificationCustomizer 的所有非 synthetic 公开实例方法（推送到达构建通知时触发）
        customizerClass.declaredMethods
            .filter { Modifier.isPublic(it.modifiers) && !Modifier.isStatic(it.modifiers) && !it.isSynthetic }
            .forEach { method ->
                XposedBridge.hookMethod(method, object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        triggerPrewarm(app, config)
                    }
                })
            }

        XposedBridge.log("$TAG: installed push prewarm hook (${customizerClass.name})")
    }

    private fun triggerPrewarm(app: Application, config: TweakConfig) {
        if (realActivityCount.get() > 0) return // 已在前台，无需预热
        val tracker = trackerInstance ?: return

        val durationMs = config.prewarmWindowSeconds.coerceIn(10, 45) * 1000L
        XposedBridge.log("$TAG: push arrived in background -> prewarming WebRTC Mesh for ${durationMs}ms")

        isPrewarming.set(true)
        if (config.acquirePrewarmWakeLock) {
            acquireWakeLock(app, durationMs + 2000L)
        }

        // 将 kcz 内部的 MutableStateFlow<Boolean> 全部置为 true，唤醒 MeshSessionManagerImpl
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

    private fun setTrackerForegroundState(tracker: Any, foreground: Boolean) {
        // kcz 中有两个 MutableStateFlow<Boolean> 字段（b = debounced, h = immediate），其 setter 方法为单参 (Object) -> Unit
        for (field in tracker.javaClass.declaredFields) {
            if (Modifier.isStatic(field.modifiers)) continue
            runCatching {
                field.isAccessible = true
                val value = field.get(tracker) ?: return@runCatching
                // 检查该对象是否为持有 Boolean 的 StateFlow（有 getValue()/e() 返回 Boolean，且有 setValue(Object)/f(Object)）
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
