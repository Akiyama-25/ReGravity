package com.akari.agent.tweak.xposed

import android.app.Application
import android.view.ActionMode
import android.view.View
import de.robv.android.xposed.XposedBridge
import org.luckypray.dexkit.DexKitBridge
import java.io.File
import java.lang.reflect.Modifier
import java.util.Properties

data class ResolvedAnchors(
    val themeValuesClass: String? = null,            // defpackage.dac ("Values(colorScheme=")
    val colorSchemeClass: String? = null,            // defpackage.cyj ("ColorScheme(primary=")
    val typographyClass: String? = null,             // defpackage.dgr ("Typography(displayLarge=")
    val shapesClass: String? = null,                 // defpackage.dcp ("Shapes(extraSmall=")
    val extendedColorsClass: String? = null,         // defpackage.jwl ("AgyExtendedColors(success=")
    val selectionColorsClass: String? = null,        // defpackage.cwe ("SelectionColors(selectionHandleColor=")
    val fontFamilyClass: String? = null,             // defpackage.fee ("FontFamily.SansSerif")
    val fontFactoryClass: String? = null,            // defpackage.jwp ("Akari-sans" + ss02)
    val foregroundTrackerClass: String? = null,      // defpackage.kcz (ActivityLifecycleCallbacks + 700ms)
    val pushCustomizerClass: String? = null,         // defpackage.lnf ("PushNotificationCustomizer")
    val pushEventHandlerClass: String? = null,       // defpackage.lni ("PushNotificationEventHandler")
    val providableLocalSubclasses: List<String> = emptyList(), // concrete subclasses of ProvidableCompositionLocal (dpu, dtm, ...)
    val customTextProviderClass: String? = null,     // defpackage.nbl (0-arg ctor impl of TextContextMenuProvider clt)
    val selectionFilterHelperClass: String? = null,  // defpackage.ndz ("agy_pill_icon_decoration" + static (Object, List) -> Boolean)
    val quoteMenuItemKeyClass: String? = null,       // defpackage.nbz ("QuoteMenuItemKey")
)

object DexKitResolver {
    private const val TAG = "AkariTweak/DexKit"
    private const val CACHE_SCHEMA_VERSION = "3"
    private const val CACHE_FILE_NAME = "akari_tweak_dexkit_anchors_v3.properties"

    fun resolve(apkPath: String, dataDir: String?): ResolvedAnchors {
        val apkFile = File(apkPath)
        val apkSignature = "$CACHE_SCHEMA_VERSION:${apkFile.lastModified()}:${apkFile.length()}"
        val cacheFile = dataDir?.let { File(File(it, "cache"), CACHE_FILE_NAME) }

        if (cacheFile != null) {
            readCache(cacheFile, apkSignature)?.let { cached ->
                XposedBridge.log("$TAG: loaded cached anchors=$cached")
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

            val selectionColors = bridge.findClass {
                matcher { usingStrings("SelectionColors(selectionHandleColor=") }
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

            val pushEventHandler = bridge.findClass {
                matcher { usingStrings("@TARGET_PACKAGE_SLASH@/mobile/notifications/actions/PushNotificationEventHandler") }
            }.singleOrNull()?.name

            // ndz 与 lur 均包含 "agy_pill_icon_decoration"，通过静态方法 (Object, List) -> Boolean 精确区分 ndz
            val selectionFilterHelper = bridge.findClass {
                matcher {
                    usingStrings("agy_pill_icon_decoration")
                    methods {
                        add {
                            modifiers = Modifier.STATIC
                            returnType = java.lang.Boolean::class.java.name
                            paramTypes(Any::class.java.name, List::class.java.name)
                        }
                    }
                }
            }.firstOrNull()?.name

            val quoteMenuItemKey = bridge.findClass {
                matcher { usingStrings("QuoteMenuItemKey") }
            }.singleOrNull()?.name

            // 定位 kcz：实现 ActivityLifecycleCallbacks，且存在 onActivityStarted / onActivityStopped 与 700ms 防抖常量
            val foregroundTracker = bridge.findClass {
                matcher {
                    interfaces {
                        add(Application.ActivityLifecycleCallbacks::class.java.name)
                    }
                    methods {
                        add { name = "onActivityStarted" }
                        add { name = "onActivityStopped" }
                        add { usingNumbers(700) }
                    }
                }
            }.firstOrNull()?.name

            val customTextProvider = findCustomTextProvider(bridge)
            val providableLocalSubclasses = findProvidableLocalSubclasses(bridge, themeValues)

            ResolvedAnchors(
                themeValuesClass = themeValues,
                colorSchemeClass = colorScheme,
                typographyClass = typography,
                shapesClass = shapes,
                extendedColorsClass = extendedColors,
                selectionColorsClass = selectionColors,
                fontFamilyClass = fontFamily,
                fontFactoryClass = fontFactory,
                foregroundTrackerClass = foregroundTracker,
                pushCustomizerClass = pushCustomizer,
                pushEventHandlerClass = pushEventHandler,
                providableLocalSubclasses = providableLocalSubclasses,
                customTextProviderClass = customTextProvider,
                selectionFilterHelperClass = selectionFilterHelper,
                quoteMenuItemKeyClass = quoteMenuItemKey,
            )
        }

        XposedBridge.log("$TAG: resolved=$resolved")
        if (cacheFile != null && resolved.themeValuesClass != null && resolved.fontFamilyClass != null) {
            writeCache(cacheFile, apkSignature, resolved)
        }
        return resolved
    }

    /**
     * 定位 App 自定义的 TextContextMenuProvider (nbl)：
     * 1. 先定位 Compose 原生平台实现 cke：实现 Runnable + TextContextMenuProvider (clt) 两个接口，
     *    且持有 android.view.ActionMode 与 android.view.View 字段。
     * 2. 提取第二个接口即 TextContextMenuProvider (clt)。
     * 3. 在 clt 的非 cke 实现类中，匹配存在无参构造函数的类即 App 自定义 nbl（排除需要 1 参构造的 Compose 内置 clo）。
     */
    private fun findCustomTextProvider(bridge: DexKitBridge): String? {
        val platformProvider = bridge.findClass {
            matcher {
                interfaces {
                    add(Runnable::class.java.name)
                    count = 2
                }
                fields {
                    addForType(ActionMode::class.java.name)
                    addForType(View::class.java.name)
                }
            }
        }.firstOrNull() ?: return null

        val providerInterface = platformProvider.interfaces
            .firstOrNull { it.name != Runnable::class.java.name }
            ?.name
            ?: return null

        val impls = bridge.findClass {
            matcher {
                interfaces {
                    add(providerInterface)
                }
            }
        }.filter { it.name != platformProvider.name }

        // 优先匹配无参构造的自定义实现 (nbl)
        val noArgImpl = impls.firstOrNull { cls ->
            cls.methods.any { it.isConstructor && it.paramCount == 0 }
        }
        return noArgImpl?.name ?: impls.firstOrNull()?.name
    }

    /**
     * 定位 ProvidableCompositionLocal (dpk) 的全部具体子类 (dpu, dtm, dpn, dtl)：
     * 1. 从 MaterialTheme (dad) 入手：调用了 themeValuesClass (dac) 构造函数，且持有指向抽象类 dpk 的 static 字段。
     * 2. 查找所有继承该抽象基类的具体子类，避免对抽象方法 dpk.b(Object) 直接 Hook 触发 IllegalArgumentException。
     */
    private fun findProvidableLocalSubclasses(
        bridge: DexKitBridge,
        themeValuesClassName: String?,
    ): List<String> {
        if (themeValuesClassName == null) return emptyList()

        val themeHolders = bridge.findClass {
            matcher {
                methods {
                    add {
                        invokeMethods {
                            add {
                                declaredClass = themeValuesClassName
                                name = "<init>"
                            }
                        }
                    }
                }
            }
        }

        val baseLocalName = themeHolders
            .asSequence()
            .filter { it.name != themeValuesClassName }
            .flatMap { it.fields.asSequence() }
            .filter { Modifier.isStatic(it.modifiers) && it.typeName != themeValuesClassName }
            .map { it.typeName }
            .distinct()
            .firstOrNull { candidateName ->
                val cls = bridge.getClassData(candidateName) ?: return@firstOrNull false
                Modifier.isAbstract(cls.modifiers) && cls.methods.any { m ->
                    !Modifier.isStatic(m.modifiers) &&
                        !m.isConstructor &&
                        Modifier.isAbstract(m.modifiers) &&
                        m.paramCount == 1 &&
                        m.paramTypeNames.firstOrNull() == Any::class.java.name &&
                        m.returnTypeName != "void"
                }
            } ?: return emptyList()

        return bridge.findClass {
            matcher {
                superClass = baseLocalName
            }
        }.filter { !Modifier.isAbstract(it.modifiers) }
            .map { it.name }
            .sorted()
    }

    private fun readCache(cacheFile: File, expectedSignature: String): ResolvedAnchors? {
        if (!cacheFile.isFile) return null
        return runCatching {
            val props = Properties()
            cacheFile.inputStream().use { props.load(it) }
            if (props.getProperty("apkSignature") != expectedSignature) return null
            val themeValues = props.getProperty("themeValuesClass")?.ifEmpty { null }
            val fontFamily = props.getProperty("fontFamilyClass")?.ifEmpty { null }
            if (themeValues == null || fontFamily == null) return null

            val subclassesRaw = props.getProperty("providableLocalSubclasses").orEmpty()
            val subclasses = if (subclassesRaw.isBlank()) {
                emptyList()
            } else {
                subclassesRaw.split(',').filter { it.isNotBlank() }
            }

            ResolvedAnchors(
                themeValuesClass = themeValues,
                colorSchemeClass = props.getProperty("colorSchemeClass")?.ifEmpty { null },
                typographyClass = props.getProperty("typographyClass")?.ifEmpty { null },
                shapesClass = props.getProperty("shapesClass")?.ifEmpty { null },
                extendedColorsClass = props.getProperty("extendedColorsClass")?.ifEmpty { null },
                selectionColorsClass = props.getProperty("selectionColorsClass")?.ifEmpty { null },
                fontFamilyClass = fontFamily,
                fontFactoryClass = props.getProperty("fontFactoryClass")?.ifEmpty { null },
                foregroundTrackerClass = props.getProperty("foregroundTrackerClass")?.ifEmpty { null },
                pushCustomizerClass = props.getProperty("pushCustomizerClass")?.ifEmpty { null },
                pushEventHandlerClass = props.getProperty("pushEventHandlerClass")?.ifEmpty { null },
                providableLocalSubclasses = subclasses,
                customTextProviderClass = props.getProperty("customTextProviderClass")?.ifEmpty { null },
                selectionFilterHelperClass = props.getProperty("selectionFilterHelperClass")?.ifEmpty { null },
                quoteMenuItemKeyClass = props.getProperty("quoteMenuItemKeyClass")?.ifEmpty { null },
            )
        }.getOrNull()
    }

    private fun writeCache(cacheFile: File, apkSignature: String, a: ResolvedAnchors) {
        runCatching {
            cacheFile.parentFile?.mkdirs()
            val props = Properties().apply {
                setProperty("apkSignature", apkSignature)
                setProperty("themeValuesClass", a.themeValuesClass.orEmpty())
                setProperty("colorSchemeClass", a.colorSchemeClass.orEmpty())
                setProperty("typographyClass", a.typographyClass.orEmpty())
                setProperty("shapesClass", a.shapesClass.orEmpty())
                setProperty("extendedColorsClass", a.extendedColorsClass.orEmpty())
                setProperty("selectionColorsClass", a.selectionColorsClass.orEmpty())
                setProperty("fontFamilyClass", a.fontFamilyClass.orEmpty())
                setProperty("fontFactoryClass", a.fontFactoryClass.orEmpty())
                setProperty("foregroundTrackerClass", a.foregroundTrackerClass.orEmpty())
                setProperty("pushCustomizerClass", a.pushCustomizerClass.orEmpty())
                setProperty("pushEventHandlerClass", a.pushEventHandlerClass.orEmpty())
                setProperty("providableLocalSubclasses", a.providableLocalSubclasses.joinToString(","))
                setProperty("customTextProviderClass", a.customTextProviderClass.orEmpty())
                setProperty("selectionFilterHelperClass", a.selectionFilterHelperClass.orEmpty())
                setProperty("quoteMenuItemKeyClass", a.quoteMenuItemKeyClass.orEmpty())
            }
            cacheFile.outputStream().use { props.store(it, "AkariAgentTweak DexKit anchor cache") }
        }.onFailure {
            XposedBridge.log("$TAG: failed to write cache: $it")
        }
    }
}
