package com.akari.agent.tweak.xposed

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import de.robv.android.xposed.XposedBridge
import org.luckypray.dexkit.DexKitBridge

data class ResolvedAnchors(
    val themeValuesClass: String? = null,          // defpackage.dac ("Values(colorScheme=")
    val colorSchemeClass: String? = null,          // defpackage.cyj ("ColorScheme(primary=")
    val typographyClass: String? = null,           // defpackage.dgr ("Typography(displayLarge=")
    val shapesClass: String? = null,               // defpackage.dcp ("Shapes(extraSmall=")
    val extendedColorsClass: String? = null,       // defpackage.jwl ("AgyExtendedColors(success=")
    val fontFamilyClass: String? = null,           // defpackage.fee ("FontFamily.SansSerif")
    val fontFactoryClass: String? = null,          // defpackage.jwp ("Akari-sans" + ss02)
    val foregroundTrackerClass: String? = null,    // defpackage.kcz (ActivityLifecycleCallbacks + 700ms)
    val pushCustomizerClass: String? = null,       // defpackage.lnf ("PushNotificationCustomizer")
    val textToolbarLocalClass: String? = null,     // defpackage.clu / holder of LocalTextContextMenuToolbarProvider
    val customTextProviderClass: String? = null,   // defpackage.nbl (implements clt without startActionMode)
    val selectionFilterHelperClass: String? = null // defpackage.ndz ("agy_pill_icon_decoration")
)

object DexKitResolver {
    private const val TAG = "AkariTweak/DexKit"
    private const val CACHE_PREFS = "akari_tweak_dexkit_cache"
    private const val KEY_HOST_VERSION = "host_version_code"

    fun resolve(apkPath: String, context: Context?, hostVersionCode: Long): ResolvedAnchors {
        val prefs = context?.getSharedPreferences(CACHE_PREFS, Context.MODE_PRIVATE)
        if (prefs != null && prefs.getLong(KEY_HOST_VERSION, -1L) == hostVersionCode) {
            val cached = readCache(prefs)
            if (cached.themeValuesClass != null && cached.fontFamilyClass != null) {
                return cached
            }
        }

        System.loadLibrary("dexkit")
        val resolved = DexKitBridge.create(apkPath).use { bridge ->
            val themeValues = bridge.findClass {
                matcher { usingStrings("Values(colorScheme=") }
            }.singleOrNull()?.name

            val colorScheme = bridge.findClass {
                matcher { usingStrings("ColorScheme(primary=") }
            }.singleOrNull()?.name

            val typography = bridge.findClass {
                matcher { usingStrings("Typography(displayLarge=") }
            }.singleOrNull()?.name

            val shapes = bridge.findClass {
                matcher { usingStrings("Shapes(extraSmall=") }
            }.singleOrNull()?.name

            val extendedColors = bridge.findClass {
                matcher { usingStrings("AgyExtendedColors(success=") }
            }.singleOrNull()?.name

            val fontFamily = bridge.findClass {
                matcher { usingStrings("FontFamily.SansSerif") }
            }.singleOrNull()?.name

            val fontFactory = bridge.findClass {
                matcher { usingStrings("@TARGET_FONT_FAMILY@", "\"ss02\" 1, \"calt\" 0, \"liga\" 0") }
            }.singleOrNull()?.name

            val pushCustomizer = bridge.findClass {
                matcher { usingStrings("@TARGET_PUSH_CUSTOMIZER@") }
            }.singleOrNull()?.name

            val selectionFilterHelper = bridge.findClass {
                matcher { usingStrings("agy_pill_icon_decoration") }
            }.singleOrNull()?.name

            // 定位 kcz：实现 ActivityLifecycleCallbacks，且存在 700L 常量与 onActivityStarted / onActivityStopped
            val foregroundTracker = bridge.findClass {
                matcher {
                    interfaces {
                        add(Application.ActivityLifecycleCallbacks::class.java.name)
                    }
                    methods {
                        add { name = "onActivityStarted" }
                        add { name = "onActivityStopped" }
                        add {
                            name = "<clinit>"
                            usingNumbers(700)
                        }
                    }
                }
            }.firstOrNull()?.name

            // 定位自定义文本菜单 Provider (nbl)：与原生 cke (调用 startActionMode) 实现同一接口，但不调用 startActionMode
            val platformActionModeRunner = bridge.findClass {
                matcher {
                    methods {
                        add {
                            invokeMethods {
                                add { name = "startActionMode" }
                            }
                        }
                    }
                }
            }.firstOrNull()

            val customTextProvider = findCustomTextProvider(bridge, platformActionModeRunner?.name)

            ResolvedAnchors(
                themeValuesClass = themeValues,
                colorSchemeClass = colorScheme,
                typographyClass = typography,
                shapesClass = shapes,
                extendedColorsClass = extendedColors,
                fontFamilyClass = fontFamily,
                fontFactoryClass = fontFactory,
                foregroundTrackerClass = foregroundTracker,
                pushCustomizerClass = pushCustomizer,
                customTextProviderClass = customTextProvider,
                selectionFilterHelperClass = selectionFilterHelper,
            )
        }

        XposedBridge.log("$TAG: resolved=$resolved")
        if (prefs != null) {
            writeCache(prefs, hostVersionCode, resolved)
        }
        return resolved
    }

    private fun findCustomTextProvider(bridge: DexKitBridge, actionModeRunnerName: String?): String? {
        // 原生 cke 类被 ckd(actionModeRunner) 引用，且 cke 实现 TextContextMenuProvider 接口 (clt)
        val platformProvider = if (actionModeRunnerName != null) {
            bridge.findClass {
                matcher {
                    methods {
                        add {
                            invokeMethods {
                                add {
                                    declaredClass = actionModeRunnerName
                                    name = "<init>"
                                }
                            }
                        }
                    }
                }
            }.firstOrNull { it.interfaces.size == 1 }
        } else null

        val providerInterface = platformProvider?.interfaces?.firstOrNull()?.name ?: return null

        // 查找同一接口的另一个实现类（即 App 自定义的 nbl）
        return bridge.findClass {
            matcher {
                interfaces {
                    add(providerInterface)
                }
            }
        }.firstOrNull { it.name != platformProvider.name }?.name
    }

    private fun readCache(prefs: SharedPreferences): ResolvedAnchors = ResolvedAnchors(
        themeValuesClass = prefs.getString("themeValuesClass", null),
        colorSchemeClass = prefs.getString("colorSchemeClass", null),
        typographyClass = prefs.getString("typographyClass", null),
        shapesClass = prefs.getString("shapesClass", null),
        extendedColorsClass = prefs.getString("extendedColorsClass", null),
        fontFamilyClass = prefs.getString("fontFamilyClass", null),
        fontFactoryClass = prefs.getString("fontFactoryClass", null),
        foregroundTrackerClass = prefs.getString("foregroundTrackerClass", null),
        pushCustomizerClass = prefs.getString("pushCustomizerClass", null),
        textToolbarLocalClass = prefs.getString("textToolbarLocalClass", null),
        customTextProviderClass = prefs.getString("customTextProviderClass", null),
        selectionFilterHelperClass = prefs.getString("selectionFilterHelperClass", null),
    )

    private fun writeCache(prefs: SharedPreferences, versionCode: Long, a: ResolvedAnchors) {
        prefs.edit()
            .putLong(KEY_HOST_VERSION, versionCode)
            .putString("themeValuesClass", a.themeValuesClass)
            .putString("colorSchemeClass", a.colorSchemeClass)
            .putString("typographyClass", a.typographyClass)
            .putString("shapesClass", a.shapesClass)
            .putString("extendedColorsClass", a.extendedColorsClass)
            .putString("fontFamilyClass", a.fontFamilyClass)
            .putString("fontFactoryClass", a.fontFactoryClass)
            .putString("foregroundTrackerClass", a.foregroundTrackerClass)
            .putString("pushCustomizerClass", a.pushCustomizerClass)
            .putString("textToolbarLocalClass", a.textToolbarLocalClass)
            .putString("customTextProviderClass", a.customTextProviderClass)
            .putString("selectionFilterHelperClass", a.selectionFilterHelperClass)
            .apply()
    }
}
