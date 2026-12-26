package com.akari.agent.tweak.xposed.hooks

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.res.Configuration
import android.graphics.drawable.ColorDrawable
import com.akari.agent.tweak.prefs.TweakConfig
import com.akari.agent.tweak.xposed.ResolvedAnchors
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import java.lang.reflect.Proxy

/**
 * 完整官方 Material 3 Expressive 替换：
 * 1. ColorScheme (48 色 M3E Token) -> 接入 Android 14+ 系统 Monet 动态取色（支持浅色 / 深色 / AMOLED 纯黑）
 * 2. MotionScheme -> 将默认 Standard 弹簧替换为官方 M3 Expressive 弹簧参数
 * 3. MobileMainActivity Window 背景联动，避免暗色/冷启闪屏
 */
object M3ExpressiveHook {
    private const val TAG = "AkariTweak/M3E"
    private const val MAIN_ACTIVITY = "@TARGET_MAIN_ACTIVITY@"

    fun install(
        app: Application,
        classLoader: ClassLoader,
        anchors: ResolvedAnchors,
        config: TweakConfig,
    ) {
        val valuesClassName = anchors.themeValuesClass ?: return
        val valuesClass = XposedHelpers.findClassIfExists(valuesClassName, classLoader) ?: return

        // 查找 4 参主构造函数 (ColorScheme, Typography, Shapes, MotionScheme)
        val mainCtor = valuesClass.declaredConstructors.firstOrNull { it.parameterTypes.size == 4 }
        if (mainCtor == null) {
            XposedBridge.log("$TAG: MaterialTheme Values 4-arg constructor not found")
            return
        }

        val colorSchemeClass = mainCtor.parameterTypes[0]
        val motionSchemeInterface = mainCtor.parameterTypes[3]

        val expressiveMotionProxy = if (config.enableExpressiveMotion) {
            buildExpressiveMotionProxy(classLoader, motionSchemeInterface)
        } else null

        XposedBridge.hookMethod(mainCtor, object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                // 1. 替换 ColorScheme 为 Android 14+ 官方 Monet 动态 48 色
                if (config.enableMonetDynamicColor) {
                    val isDark = isSystemDark(app)
                    val dynamicScheme = buildDynamicColorScheme(app, colorSchemeClass, isDark, config.enableAmoledDark)
                    if (dynamicScheme != null) {
                        param.args[0] = dynamicScheme
                    }
                }
                // 2. 替换 MotionScheme 为官方 Material 3 Expressive 弹簧曲线
                if (expressiveMotionProxy != null) {
                    param.args[3] = expressiveMotionProxy
                }
            }
        })

        // 3. 同步 MobileMainActivity Window 背景，消除冷启和深浅色切换闪烁
        if (config.enableMonetDynamicColor) {
            hookMainActivityWindowBackground(app, classLoader, config.enableAmoledDark)
        }

        XposedBridge.log("$TAG: hooked MaterialTheme Values (${valuesClass.name})")
    }

    private fun isSystemDark(context: Context): Boolean {
        return (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
    }

    /**
     * 将标准 32-bit ARGB 打包为 Compose Color(ULong) 对应的 Java long（高 32 位为 ARGB）。
     */
    private fun toComposeColorLong(argb: Int): Long {
        return (argb.toLong() and 0xFFFFFFFFL) shl 32
    }

    private fun sysColor(context: Context, resId: Int): Long {
        return toComposeColorLong(context.getColor(resId))
    }

    /**
     * 按官方 Material 3 Expressive ColorScheme 48 参构造函数顺序构建动态取色表。
     */
    private fun buildDynamicColorScheme(
        context: Context,
        colorSchemeClass: Class<*>,
        isDark: Boolean,
        amoledDark: Boolean,
    ): Any? {
        val ctor48 = colorSchemeClass.declaredConstructors.firstOrNull {
            it.parameterTypes.size == 48 && it.parameterTypes.all { t -> t == Long::class.javaPrimitiveType }
        } ?: return null

        val c = { id: Int -> sysColor(context, id) }
        val pureBlack = toComposeColorLong(0xFF000000.toInt())
        val amoledSurfaceLow = toComposeColorLong(0xFF0B0B0D.toInt())
        val amoledSurface = toComposeColorLong(0xFF111215.toInt())
        val amoledSurfaceHigh = toComposeColorLong(0xFF191B20.toInt())
        val amoledSurfaceHighest = toComposeColorLong(0xFF23262D.toInt())

        val args: Array<Any> = if (!isDark) {
            arrayOf(
                c(android.R.color.system_accent1_600), // primary
                c(android.R.color.system_accent1_0),   // onPrimary
                c(android.R.color.system_accent1_100), // primaryContainer
                c(android.R.color.system_accent1_900), // onPrimaryContainer
                c(android.R.color.system_accent1_200), // inversePrimary
                c(android.R.color.system_accent2_600), // secondary
                c(android.R.color.system_accent2_0),   // onSecondary
                c(android.R.color.system_accent2_100), // secondaryContainer
                c(android.R.color.system_accent2_900), // onSecondaryContainer
                c(android.R.color.system_accent3_600), // tertiary
                c(android.R.color.system_accent3_0),   // onTertiary
                c(android.R.color.system_accent3_100), // tertiaryContainer
                c(android.R.color.system_accent3_900), // onTertiaryContainer
                c(android.R.color.system_neutral1_10), // background
                c(android.R.color.system_neutral1_900),// onBackground
                c(android.R.color.system_neutral1_10), // surface
                c(android.R.color.system_neutral1_900),// onSurface
                c(android.R.color.system_neutral2_100),// surfaceVariant
                c(android.R.color.system_neutral2_700),// onSurfaceVariant
                c(android.R.color.system_accent1_600), // surfaceTint
                c(android.R.color.system_neutral1_800),// inverseSurface
                c(android.R.color.system_neutral1_50), // inverseOnSurface
                toComposeColorLong(0xFFB3261E.toInt()),// error
                toComposeColorLong(0xFFFFFFFF.toInt()),// onError
                toComposeColorLong(0xFFF9DEDC.toInt()),// errorContainer
                toComposeColorLong(0xFF410E0B.toInt()),// onErrorContainer
                c(android.R.color.system_neutral2_500),// outline
                c(android.R.color.system_neutral2_200),// outlineVariant
                pureBlack,                             // scrim
                c(android.R.color.system_neutral1_10), // surfaceBright
                c(android.R.color.system_neutral1_100),// surfaceDim
                c(android.R.color.system_neutral1_50), // surfaceContainer
                c(android.R.color.system_neutral1_100),// surfaceContainerHigh
                c(android.R.color.system_neutral1_200),// surfaceContainerHighest
                c(android.R.color.system_neutral1_10), // surfaceContainerLow
                c(android.R.color.system_neutral1_0),  // surfaceContainerLowest
                c(android.R.color.system_accent1_100), // primaryFixed
                c(android.R.color.system_accent1_200), // primaryFixedDim
                c(android.R.color.system_accent1_900), // onPrimaryFixed
                c(android.R.color.system_accent1_700), // onPrimaryFixedVariant
                c(android.R.color.system_accent2_100), // secondaryFixed
                c(android.R.color.system_accent2_200), // secondaryFixedDim
                c(android.R.color.system_accent2_900), // onSecondaryFixed
                c(android.R.color.system_accent2_700), // onSecondaryFixedVariant
                c(android.R.color.system_accent3_100), // tertiaryFixed
                c(android.R.color.system_accent3_200), // tertiaryFixedDim
                c(android.R.color.system_accent3_900), // onTertiaryFixed
                c(android.R.color.system_accent3_700), // onTertiaryFixedVariant
            )
        } else {
            val bg = if (amoledDark) pureBlack else c(android.R.color.system_neutral1_900)
            val surf = if (amoledDark) pureBlack else c(android.R.color.system_neutral1_900)
            val surfLow = if (amoledDark) amoledSurfaceLow else c(android.R.color.system_neutral1_900)
            val surfCont = if (amoledDark) amoledSurface else c(android.R.color.system_neutral1_800)
            val surfHigh = if (amoledDark) amoledSurfaceHigh else c(android.R.color.system_neutral1_800)
            val surfHighest = if (amoledDark) amoledSurfaceHighest else c(android.R.color.system_neutral1_700)

            arrayOf(
                c(android.R.color.system_accent1_200), // primary
                c(android.R.color.system_accent1_800), // onPrimary
                c(android.R.color.system_accent1_700), // primaryContainer
                c(android.R.color.system_accent1_100), // onPrimaryContainer
                c(android.R.color.system_accent1_600), // inversePrimary
                c(android.R.color.system_accent2_200), // secondary
                c(android.R.color.system_accent2_800), // onSecondary
                c(android.R.color.system_accent2_700), // secondaryContainer
                c(android.R.color.system_accent2_100), // onSecondaryContainer
                c(android.R.color.system_accent3_200), // tertiary
                c(android.R.color.system_accent3_800), // onTertiary
                c(android.R.color.system_accent3_700), // tertiaryContainer
                c(android.R.color.system_accent3_100), // onTertiaryContainer
                bg,                                    // background
                c(android.R.color.system_neutral1_100),// onBackground
                surf,                                  // surface
                c(android.R.color.system_neutral1_100),// onSurface
                c(android.R.color.system_neutral2_700),// surfaceVariant
                c(android.R.color.system_neutral2_200),// onSurfaceVariant
                c(android.R.color.system_accent1_200), // surfaceTint
                c(android.R.color.system_neutral1_100),// inverseSurface
                c(android.R.color.system_neutral1_800),// inverseOnSurface
                toComposeColorLong(0xFFF2B8B5.toInt()),// error
                toComposeColorLong(0xFF601410.toInt()),// onError
                toComposeColorLong(0xFF8C1D18.toInt()),// errorContainer
                toComposeColorLong(0xFFF9DEDC.toInt()),// onErrorContainer
                c(android.R.color.system_neutral2_400),// outline
                c(android.R.color.system_neutral2_700),// outlineVariant
                pureBlack,                             // scrim
                c(android.R.color.system_neutral1_700),// surfaceBright
                bg,                                    // surfaceDim
                surfCont,                              // surfaceContainer
                surfHigh,                              // surfaceContainerHigh
                surfHighest,                           // surfaceContainerHighest
                surfLow,                               // surfaceContainerLow
                pureBlack,                             // surfaceContainerLowest
                c(android.R.color.system_accent1_100), // primaryFixed
                c(android.R.color.system_accent1_200), // primaryFixedDim
                c(android.R.color.system_accent1_900), // onPrimaryFixed
                c(android.R.color.system_accent1_700), // onPrimaryFixedVariant
                c(android.R.color.system_accent2_100), // secondaryFixed
                c(android.R.color.system_accent2_200), // secondaryFixedDim
                c(android.R.color.system_accent2_900), // onSecondaryFixed
                c(android.R.color.system_accent2_700), // onSecondaryFixedVariant
                c(android.R.color.system_accent3_100), // tertiaryFixed
                c(android.R.color.system_accent3_200), // tertiaryFixedDim
                c(android.R.color.system_accent3_900), // onTertiaryFixed
                c(android.R.color.system_accent3_700), // onTertiaryFixedVariant
            )
        }

        return runCatching {
            ctor48.isAccessible = true
            ctor48.newInstance(*args)
        }.onFailure {
            XposedBridge.log("$TAG: buildDynamicColorScheme failed: $it")
        }.getOrNull()
    }

    /**
     * 通过动态代理构造官方 Material 3 Expressive MotionScheme：
     * - Spatial: default(0.8f, 380f), fast(0.8f, 800f), slow(0.8f, 200f)
     * - Effects: default(1.0f, 1600f), fast(1.0f, 3800f), slow(1.0f, 800f)
     */
    private fun buildExpressiveMotionProxy(
        classLoader: ClassLoader,
        motionSchemeInterface: Class<*>,
    ): Any? {
        if (!motionSchemeInterface.isInterface) return null
        val springSpecClass = runCatching {
            // 从标准实现类或已知接口方法签名推导 SpringSpec 类
            val method = motionSchemeInterface.methods.firstOrNull { it.parameterTypes.isEmpty() }
            val returnInterface = method?.returnType ?: return null
            // 定位 SpringSpec (3 参: float, float, Object)
            val candidates = listOf("bgz")
            candidates.firstNotNullOfOrNull { name ->
                XposedHelpers.findClassIfExists(name, classLoader)?.takeIf {
                    returnInterface.isAssignableFrom(it) &&
                        it.declaredConstructors.any { c ->
                            c.parameterTypes.contentEquals(
                                arrayOf(Float::class.javaPrimitiveType, Float::class.javaPrimitiveType, Any::class.java)
                            )
                        }
                }
            }
        }.getOrNull() ?: return null

        val springCtor = springSpecClass.getDeclaredConstructor(
            Float::class.javaPrimitiveType,
            Float::class.javaPrimitiveType,
            Any::class.java
        ).apply { isAccessible = true }

        val defaultEffects = springCtor.newInstance(1.0f, 1600f, null)
        val fastEffects = springCtor.newInstance(1.0f, 3800f, null)
        val slowEffects = springCtor.newInstance(1.0f, 800f, null)

        val defaultSpatial = springCtor.newInstance(0.8f, 380f, null)
        val fastSpatial = springCtor.newInstance(0.8f, 800f, null)
        val slowSpatial = springCtor.newInstance(0.8f, 200f, null)

        return Proxy.newProxyInstance(classLoader, arrayOf(motionSchemeInterface)) { _, method, _ ->
            when (method.name) {
                "a" -> defaultEffects
                "b" -> defaultSpatial
                "c" -> fastEffects
                "d" -> fastSpatial
                "e" -> slowEffects
                "f" -> slowSpatial
                "equals" -> false
                "hashCode" -> 0x4D3345
                "toString" -> "ExpressiveMotionSchemeProxy"
                else -> defaultSpatial
            }
        }
    }

    private fun hookMainActivityWindowBackground(
        app: Application,
        classLoader: ClassLoader,
        amoledDark: Boolean,
    ) {
        val mainActClass = XposedHelpers.findClassIfExists(MAIN_ACTIVITY, classLoader) ?: return
        val applyBg: (Activity) -> Unit = { activity ->
            val dark = isSystemDark(activity)
            val bgColor = when {
                dark && amoledDark -> 0xFF000000.toInt()
                dark -> activity.getColor(android.R.color.system_neutral1_900)
                else -> activity.getColor(android.R.color.system_neutral1_10)
            }
            activity.window?.setBackgroundDrawable(ColorDrawable(bgColor))
        }

        XposedHelpers.findAndHookMethod(
            mainActClass, "onCreate", android.os.Bundle::class.java,
            object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    applyBg(param.thisObject as Activity)
                }
            }
        )
        XposedHelpers.findAndHookMethod(
            mainActClass, "onConfigurationChanged", Configuration::class.java,
            object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    applyBg(param.thisObject as Activity)
                }
            }
        )
    }
}
