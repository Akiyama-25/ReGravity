package com.akari.agent.tweak.xposed

import android.app.Application
import com.akari.agent.tweak.BuildConfig
import com.akari.agent.tweak.prefs.ModuleStatus
import com.akari.agent.tweak.prefs.TweakConfig
import com.akari.agent.tweak.xposed.hooks.M3ExpressiveHook
import com.akari.agent.tweak.xposed.hooks.NotificationPrewarmHook
import com.akari.agent.tweak.xposed.hooks.SystemFontHook
import com.akari.agent.tweak.xposed.hooks.SystemTextSelectionHook
import de.robv.android.xposed.IXposedHookLoadPackage
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XC_MethodReplacement
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import de.robv.android.xposed.callbacks.XC_LoadPackage

class HookEntry : IXposedHookLoadPackage {

    companion object {
        private const val TARGET_PACKAGE = "@TARGET_PACKAGE@"
        private const val TAG = "AkariTweak"
    }

    override fun handleLoadPackage(lpparam: XC_LoadPackage.LoadPackageParam) {
        // 1. 模块自身激活态检测
        if (lpparam.packageName == BuildConfig.APPLICATION_ID) {
            XposedHelpers.findAndHookMethod(
                ModuleStatus::class.java.name,
                lpparam.classLoader,
                "isActivated",
                XC_MethodReplacement.returnConstant(true)
            )
            return
        }

        if (lpparam.packageName != TARGET_PACKAGE) return
        // 仅在主进程注入
        if (lpparam.processName != TARGET_PACKAGE) return

        val config = TweakConfig.loadFromXposed()
        XposedBridge.log("$TAG: loaded in ${lpparam.packageName}, config=$config")

        // 先在 Application.onCreate 之前用 DexKit 解析核心锚点（避免 jwp <clinit> 抢跑）
        val earlyAnchors = runCatching {
            DexKitResolver.resolve(lpparam.appInfo.sourceDir, null, 0L)
        }.onFailure {
            XposedBridge.log("$TAG: early DexKit resolve failed: $it")
        }.getOrNull()

        if (earlyAnchors != null) {
            installEarlyHooks(lpparam.classLoader, earlyAnchors, config)
        }

        // 在 Application.onCreate 中获取 Context 以支持 Monet 动态色与 WakeLock
        XposedHelpers.findAndHookMethod(
            Application::class.java,
            "onCreate",
            object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    val app = param.thisObject as Application
                    val versionCode = runCatching {
                        app.packageManager.getPackageInfo(app.packageName, 0).longVersionCode
                    }.getOrDefault(0L)

                    val anchors = earlyAnchors ?: runCatching {
                        DexKitResolver.resolve(lpparam.appInfo.sourceDir, app, versionCode)
                    }.onFailure {
                        XposedBridge.log("$TAG: late DexKit resolve failed: $it")
                    }.getOrNull() ?: return

                    if (earlyAnchors == null) {
                        installEarlyHooks(lpparam.classLoader, anchors, config)
                    }
                    installRuntimeHooks(app, lpparam.classLoader, anchors, config)
                }
            }
        )
    }

    private fun installEarlyHooks(
        classLoader: ClassLoader,
        anchors: ResolvedAnchors,
        config: TweakConfig,
    ) {
        if (config.enableSystemFont) {
            SystemFontHook.install(classLoader, anchors, config)
        }
        if (config.enableSystemTextSelection) {
            SystemTextSelectionHook.install(classLoader, anchors, config)
        }
    }

    private fun installRuntimeHooks(
        app: Application,
        classLoader: ClassLoader,
        anchors: ResolvedAnchors,
        config: TweakConfig,
    ) {
        if (config.enableM3E) {
            M3ExpressiveHook.install(app, classLoader, anchors, config)
        }
        if (config.enableNotificationPrewarm) {
            NotificationPrewarmHook.install(app, classLoader, anchors, config)
        }
    }
}
