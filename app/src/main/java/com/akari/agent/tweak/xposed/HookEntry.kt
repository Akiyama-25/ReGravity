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
            runCatching {
                XposedHelpers.findAndHookMethod(
                    ModuleStatus::class.java.name,
                    lpparam.classLoader,
                    "isActivated",
                    XC_MethodReplacement.returnConstant(true)
                )
            }
            return
        }

        if (lpparam.packageName != TARGET_PACKAGE) return
        // 仅在主进程注入
        if (lpparam.processName != TARGET_PACKAGE) return

        val config = TweakConfig.loadFromXposed()
        XposedBridge.log("$TAG: loaded in ${lpparam.packageName}, config=$config")

        val apkPath = lpparam.appInfo.sourceDir
        val dataDir = lpparam.appInfo.dataDir

        // 在 Application.onCreate 之前借助文件缓存解析核心锚点（避免 jwp <clinit> 抢跑）
        val earlyAnchors = runCatching {
            DexKitResolver.resolve(apkPath, dataDir)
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
                    val anchors = earlyAnchors ?: runCatching {
                        DexKitResolver.resolve(apkPath, app.applicationInfo.dataDir)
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
            runCatching {
                SystemFontHook.install(classLoader, anchors, config)
            }.onFailure {
                XposedBridge.log("$TAG: SystemFontHook failed: $it")
            }
        }
        if (config.enableM3E && config.enableEmphasizedTypography) {
            runCatching {
                M3ExpressiveHook.installEarlyTypography(classLoader, anchors)
            }.onFailure {
                XposedBridge.log("$TAG: M3ExpressiveHook early typography failed: $it")
            }
        }
        if (config.enableSystemTextSelection) {
            runCatching {
                SystemTextSelectionHook.install(classLoader, anchors, config)
            }.onFailure {
                XposedBridge.log("$TAG: SystemTextSelectionHook failed: $it")
            }
        }
    }

    private fun installRuntimeHooks(
        app: Application,
        classLoader: ClassLoader,
        anchors: ResolvedAnchors,
        config: TweakConfig,
    ) {
        if (config.enableM3E) {
            runCatching {
                M3ExpressiveHook.install(app, classLoader, anchors, config)
            }.onFailure {
                XposedBridge.log("$TAG: M3ExpressiveHook failed: $it")
            }
        }
        if (config.enableNotificationPrewarm) {
            runCatching {
                NotificationPrewarmHook.install(app, classLoader, anchors, config)
            }.onFailure {
                XposedBridge.log("$TAG: NotificationPrewarmHook failed: $it")
            }
        }
    }
}
