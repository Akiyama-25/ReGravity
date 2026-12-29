package com.akari.agent.tweak.xposed.hooks

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Bundle
import com.akari.agent.tweak.prefs.TweakConfig
import com.akari.agent.tweak.xposed.ResolvedAnchors
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import java.lang.ref.WeakReference
import java.lang.reflect.Modifier
import java.lang.reflect.Proxy
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * 完整官方 Material 3 Expressive 动态取色与动效替换：
 * 1. ColorScheme (48 色 M3E Token) -> 严格按 Android 14+ (API 34+) 官方语义系统色构建（含浅色 / 深色 / 保留色调的 AMOLED 纯黑）
 * 2. LocalTextSelectionColors (cwe) -> 同步文本选中手柄与选区高亮色为 Monet primary
 * 3. AgyExtendedColors (jwl) -> 同步品牌蓝/链接/语音强调/光环/毛玻璃表面为 Monet 色板，保留 Diff/语法高亮/告警等功能语义色
 * 4. MotionScheme (dax) -> 免硬编码动态推导 SpringSpec 与方法映射，切换为官方 M3 Expressive 弹簧并修复 equals 自反性
 * 5. MobileMainActivity & ConversationBubbleActivity Window 背景联动
 */
object M3ExpressiveHook {
    private const val TAG = "AkariTweak/M3E"
    private const val MAIN_ACTIVITY = "@TARGET_MAIN_ACTIVITY@"
    private const val BUBBLE_ACTIVITY = "@TARGET_PACKAGE@.mobile.ConversationBubbleActivity"

    @Volatile
    private var topActivityRef: WeakReference<Activity>? = null

    private data class SchemeCacheKey(
        val isDark: Boolean,
        val amoledDark: Boolean,
        val primaryArgb: Int,
        val surfaceArgb: Int,
    )

    @Volatile
    private var cachedSchemeKey: SchemeCacheKey? = null

    @Volatile
    private var cachedColorScheme: Any? = null

    @Volatile
    private var cachedMotionProxy: Any? = null

    @Volatile
    private var cachedExpressiveShapes: Any? = null

    @Volatile
    private var typographyHookInstalled = false

    private val motionProxyLock = Any()
    private val shapesLock = Any()

    /**
     * 早期安装 M3E 15 档 Emphasized 强调字重 Hook（需在 jwp.<clinit> 静态初始化 jwp.c 之前挂载）。
     */
    fun installEarlyTypography(
        classLoader: ClassLoader,
        anchors: ResolvedAnchors,
    ) {
        if (typographyHookInstalled) return
        val typographyClassName = anchors.typographyClass ?: return
        val typographyClass = XposedHelpers.findClassIfExists(typographyClassName, classLoader) ?: return
        if (hookEmphasizedTypography(typographyClass)) {
            typographyHookInstalled = true
        }
    }

    fun install(
        app: Application,
        classLoader: ClassLoader,
        anchors: ResolvedAnchors,
        config: TweakConfig,
    ) {
        trackTopActivity(app)

        if (config.enableEmphasizedTypography && !typographyHookInstalled) {
            installEarlyTypography(classLoader, anchors)
        }

        val valuesClassName = anchors.themeValuesClass
        if (valuesClassName == null) {
            XposedBridge.log("$TAG: themeValuesClass anchor missing")
            return
        }
        val valuesClass = XposedHelpers.findClassIfExists(valuesClassName, classLoader) ?: return

        // 查找 4 参主构造函数 (ColorScheme, Typography, Shapes, MotionScheme)
        val mainCtor = valuesClass.declaredConstructors.firstOrNull { it.parameterTypes.size == 4 }
        if (mainCtor == null) {
            XposedBridge.log("$TAG: MaterialTheme Values 4-arg constructor not found")
            return
        }

        val colorSchemeClass = mainCtor.parameterTypes[0]
        val shapesClass = mainCtor.parameterTypes[2]
        val motionSchemeInterface = mainCtor.parameterTypes[3]

        XposedBridge.hookMethod(mainCtor, object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                // 1. 替换 ColorScheme 为 Android 14+ 官方 48 色 Monet 动态色板
                if (config.enableMonetDynamicColor) {
                    val ctx = activeContext(app)
                    val isDark = isDarkMode(ctx, param.args[0])
                    val dynamicScheme = getOrBuildDynamicColorScheme(
                        context = ctx,
                        colorSchemeClass = colorSchemeClass,
                        isDark = isDark,
                        amoledDark = config.enableAmoledDark,
                    )
                    if (dynamicScheme != null) {
                        param.args[0] = dynamicScheme
                    }
                }
                // 2. 替换 Shapes 为 M3E 柔和增强圆角梯度
                if (config.enableExpressiveShapes) {
                    val expressiveShapes = getOrBuildExpressiveShapes(shapesClass, param.args[2])
                    if (expressiveShapes != null) {
                        param.args[2] = expressiveShapes
                    }
                }
                // 3. 替换 MotionScheme 为官方 Material 3 Expressive 弹簧曲线（免硬编码推导）
                if (config.enableExpressiveMotion && motionSchemeInterface.isInterface) {
                    val proxy = getOrBuildExpressiveMotionProxy(
                        classLoader = classLoader,
                        motionSchemeInterface = motionSchemeInterface,
                        sampleMotionScheme = param.args[3],
                    )
                    if (proxy != null) {
                        param.args[3] = proxy
                    }
                }
            }
        })
        XposedBridge.log("$TAG: hooked MaterialTheme Values (${valuesClass.name})")

        if (config.enableMonetDynamicColor) {
            // 4. 同步 LocalTextSelectionColors (cwe)，消除原版蓝色选区高亮与光标水滴
            hookSelectionColors(app, classLoader, anchors.selectionColorsClass)

            // 5. 同步 AgyExtendedColors (jwl) 中的品牌蓝/表面玻璃/光环色，保留功能语义色
            hookExtendedColors(app, classLoader, anchors.extendedColorsClass, config.enableAmoledDark)

            // 6. 同步主窗口与气泡窗口背景色，消除冷启与深浅色切换闪烁
            hookActivityWindowBackground(classLoader, MAIN_ACTIVITY, config.enableAmoledDark)
            hookActivityWindowBackground(classLoader, BUBBLE_ACTIVITY, config.enableAmoledDark)
        }
    }

    private fun trackTopActivity(app: Application) {
        app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {
                topActivityRef = WeakReference(activity)
            }

            override fun onActivityStarted(activity: Activity) {
                topActivityRef = WeakReference(activity)
            }

            override fun onActivityResumed(activity: Activity) {
                topActivityRef = WeakReference(activity)
            }

            override fun onActivityPaused(activity: Activity) = Unit
            override fun onActivityStopped(activity: Activity) = Unit
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
            override fun onActivityDestroyed(activity: Activity) {
                if (topActivityRef?.get() === activity) {
                    topActivityRef = null
                }
            }
        })
    }

    private fun activeContext(app: Application): Context {
        return topActivityRef?.get()?.takeIf { !it.isDestroyed } ?: app
    }

    private fun isSystemDark(context: Context): Boolean {
        return (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
    }

    /**
     * 优先参考宿主当前上下文夜色配置；若宿主在局部覆盖了深浅主题，可通过传入 ColorScheme 的背景亮度兜底判断。
     */
    private fun isDarkMode(context: Context, originalColorScheme: Any?): Boolean {
        if (originalColorScheme != null && originalColorScheme !== cachedColorScheme) {
            // cyj 第 14 个 long 字段（通常为 background），但为防止字段重排，仅当系统夜间模式判定可用时直接跟随系统配置
            return isSystemDark(context)
        }
        return isSystemDark(context)
    }

    private fun toComposeColorLong(argb: Int): Long {
        return (argb.toLong() and 0xFFFFFFFFL) shl 32
    }

    private fun extractAlpha(composeColorLong: Long): Int {
        return ((composeColorLong ushr 32).toInt() ushr 24) and 0xFF
    }

    private fun withAlpha(argb: Int, alpha: Int): Int {
        return ((alpha and 0xFF) shl 24) or (argb and 0x00FFFFFF)
    }

    private fun withAlphaFraction(argb: Int, fraction: Float): Int {
        val alpha = (255f * fraction).roundToInt().coerceIn(0, 255)
        return withAlpha(argb, alpha)
    }

    /**
     * 将系统暗色容器色按比例向纯黑压暗，既保证 OLED 极暗省电，又保留淡淡的 Monet 壁纸色调与层级感。
     */
    private fun blendTowardBlack(argb: Int, blackRatio: Float): Int {
        val keep = (1f - blackRatio).coerceIn(0f, 1f)
        val r = (Color.red(argb) * keep).roundToInt().coerceIn(0, 255)
        val g = (Color.green(argb) * keep).roundToInt().coerceIn(0, 255)
        val b = (Color.blue(argb) * keep).roundToInt().coerceIn(0, 255)
        return Color.argb(255, r, g, b)
    }

    private fun sysColor(context: Context, resId: Int): Long {
        return toComposeColorLong(context.getColor(resId))
    }

    private fun getOrBuildDynamicColorScheme(
        context: Context,
        colorSchemeClass: Class<*>,
        isDark: Boolean,
        amoledDark: Boolean,
    ): Any? {
        val primaryArgb = context.getColor(
            if (isDark) android.R.color.system_primary_dark else android.R.color.system_primary_light
        )
        val surfaceArgb = context.getColor(
            if (isDark) android.R.color.system_surface_dark else android.R.color.system_surface_light
        )
        val key = SchemeCacheKey(isDark, amoledDark, primaryArgb, surfaceArgb)
        if (key == cachedSchemeKey && cachedColorScheme != null) {
            return cachedColorScheme
        }

        val built = buildDynamicColorScheme(context, colorSchemeClass, isDark, amoledDark)
        if (built != null) {
            cachedSchemeKey = key
            cachedColorScheme = built
        }
        return built
    }

    /**
     * 严格按 Android 14+ (API 34+) 官方 Material 3 动态取色规范构建 48 参 ColorScheme，
     * 完整保留 surfaceContainer 五级层级、动态 error 色与 fixed 色系。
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
        val pureBlack = toComposeColorLong(Color.BLACK)

        val args: Array<Any> = if (!isDark) {
            arrayOf(
                c(android.R.color.system_primary_light),                    // 1. primary
                c(android.R.color.system_on_primary_light),                 // 2. onPrimary
                c(android.R.color.system_primary_container_light),          // 3. primaryContainer
                c(android.R.color.system_on_primary_container_light),       // 4. onPrimaryContainer
                c(android.R.color.system_primary_dark),                     // 5. inversePrimary
                c(android.R.color.system_secondary_light),                  // 6. secondary
                c(android.R.color.system_on_secondary_light),               // 7. onSecondary
                c(android.R.color.system_secondary_container_light),        // 8. secondaryContainer
                c(android.R.color.system_on_secondary_container_light),     // 9. onSecondaryContainer
                c(android.R.color.system_tertiary_light),                   // 10. tertiary
                c(android.R.color.system_on_tertiary_light),                // 11. onTertiary
                c(android.R.color.system_tertiary_container_light),         // 12. tertiaryContainer
                c(android.R.color.system_on_tertiary_container_light),      // 13. onTertiaryContainer
                c(android.R.color.system_background_light),                 // 14. background
                c(android.R.color.system_on_background_light),              // 15. onBackground
                c(android.R.color.system_surface_light),                    // 16. surface
                c(android.R.color.system_on_surface_light),                 // 17. onSurface
                c(android.R.color.system_surface_variant_light),            // 18. surfaceVariant
                c(android.R.color.system_on_surface_variant_light),         // 19. onSurfaceVariant
                c(android.R.color.system_primary_light),                    // 20. surfaceTint
                c(android.R.color.system_surface_dark),                     // 21. inverseSurface
                c(android.R.color.system_on_surface_dark),                  // 22. inverseOnSurface
                c(android.R.color.system_error_light),                      // 23. error
                c(android.R.color.system_on_error_light),                   // 24. onError
                c(android.R.color.system_error_container_light),            // 25. errorContainer
                c(android.R.color.system_on_error_container_light),         // 26. onErrorContainer
                c(android.R.color.system_outline_light),                    // 27. outline
                c(android.R.color.system_outline_variant_light),            // 28. outlineVariant
                c(android.R.color.system_neutral1_1000),                    // 29. scrim
                c(android.R.color.system_surface_bright_light),             // 30. surfaceBright
                c(android.R.color.system_surface_dim_light),                // 31. surfaceDim
                c(android.R.color.system_surface_container_light),          // 32. surfaceContainer
                c(android.R.color.system_surface_container_high_light),     // 33. surfaceContainerHigh
                c(android.R.color.system_surface_container_highest_light),  // 34. surfaceContainerHighest
                c(android.R.color.system_surface_container_low_light),      // 35. surfaceContainerLow
                c(android.R.color.system_surface_container_lowest_light),   // 36. surfaceContainerLowest
                c(android.R.color.system_primary_fixed),                    // 37. primaryFixed
                c(android.R.color.system_primary_fixed_dim),                // 38. primaryFixedDim
                c(android.R.color.system_on_primary_fixed),                 // 39. onPrimaryFixed
                c(android.R.color.system_on_primary_fixed_variant),         // 40. onPrimaryFixedVariant
                c(android.R.color.system_secondary_fixed),                  // 41. secondaryFixed
                c(android.R.color.system_secondary_fixed_dim),              // 42. secondaryFixedDim
                c(android.R.color.system_on_secondary_fixed),               // 43. onSecondaryFixed
                c(android.R.color.system_on_secondary_fixed_variant),       // 44. onSecondaryFixedVariant
                c(android.R.color.system_tertiary_fixed),                   // 45. tertiaryFixed
                c(android.R.color.system_tertiary_fixed_dim),               // 46. tertiaryFixedDim
                c(android.R.color.system_on_tertiary_fixed),                // 47. onTertiaryFixed
                c(android.R.color.system_on_tertiary_fixed_variant),        // 48. onTertiaryFixedVariant
            )
        } else {
            val bg = if (amoledDark) pureBlack else c(android.R.color.system_background_dark)
            val surf = if (amoledDark) pureBlack else c(android.R.color.system_surface_dark)
            val surfDim = if (amoledDark) pureBlack else c(android.R.color.system_surface_dim_dark)
            val surfLowest = if (amoledDark) pureBlack else c(android.R.color.system_surface_container_lowest_dark)
            val surfLow = if (amoledDark) {
                toComposeColorLong(blendTowardBlack(context.getColor(android.R.color.system_surface_container_low_dark), 0.55f))
            } else {
                c(android.R.color.system_surface_container_low_dark)
            }
            val surfCont = if (amoledDark) {
                toComposeColorLong(blendTowardBlack(context.getColor(android.R.color.system_surface_container_dark), 0.45f))
            } else {
                c(android.R.color.system_surface_container_dark)
            }
            val surfHigh = if (amoledDark) {
                toComposeColorLong(blendTowardBlack(context.getColor(android.R.color.system_surface_container_high_dark), 0.35f))
            } else {
                c(android.R.color.system_surface_container_high_dark)
            }
            val surfHighest = if (amoledDark) {
                toComposeColorLong(blendTowardBlack(context.getColor(android.R.color.system_surface_container_highest_dark), 0.25f))
            } else {
                c(android.R.color.system_surface_container_highest_dark)
            }

            arrayOf(
                c(android.R.color.system_primary_dark),                     // 1. primary
                c(android.R.color.system_on_primary_dark),                  // 2. onPrimary
                c(android.R.color.system_primary_container_dark),           // 3. primaryContainer
                c(android.R.color.system_on_primary_container_dark),        // 4. onPrimaryContainer
                c(android.R.color.system_primary_light),                    // 5. inversePrimary
                c(android.R.color.system_secondary_dark),                   // 6. secondary
                c(android.R.color.system_on_secondary_dark),                // 7. onSecondary
                c(android.R.color.system_secondary_container_dark),         // 8. secondaryContainer
                c(android.R.color.system_on_secondary_container_dark),      // 9. onSecondaryContainer
                c(android.R.color.system_tertiary_dark),                    // 10. tertiary
                c(android.R.color.system_on_tertiary_dark),                 // 11. onTertiary
                c(android.R.color.system_tertiary_container_dark),          // 12. tertiaryContainer
                c(android.R.color.system_on_tertiary_container_dark),       // 13. onTertiaryContainer
                bg,                                                         // 14. background
                c(android.R.color.system_on_background_dark),               // 15. onBackground
                surf,                                                       // 16. surface
                c(android.R.color.system_on_surface_dark),                  // 17. onSurface
                c(android.R.color.system_surface_variant_dark),             // 18. surfaceVariant
                c(android.R.color.system_on_surface_variant_dark),          // 19. onSurfaceVariant
                c(android.R.color.system_primary_dark),                     // 20. surfaceTint
                c(android.R.color.system_surface_light),                    // 21. inverseSurface
                c(android.R.color.system_on_surface_light),                 // 22. inverseOnSurface
                c(android.R.color.system_error_dark),                       // 23. error
                c(android.R.color.system_on_error_dark),                    // 24. onError
                c(android.R.color.system_error_container_dark),             // 25. errorContainer
                c(android.R.color.system_on_error_container_dark),          // 26. onErrorContainer
                c(android.R.color.system_outline_dark),                     // 27. outline
                c(android.R.color.system_outline_variant_dark),             // 28. outlineVariant
                c(android.R.color.system_neutral1_1000),                    // 29. scrim
                c(android.R.color.system_surface_bright_dark),              // 30. surfaceBright
                surfDim,                                                    // 31. surfaceDim
                surfCont,                                                   // 32. surfaceContainer
                surfHigh,                                                   // 33. surfaceContainerHigh
                surfHighest,                                                // 34. surfaceContainerHighest
                surfLow,                                                    // 35. surfaceContainerLow
                surfLowest,                                                 // 36. surfaceContainerLowest
                c(android.R.color.system_primary_fixed),                    // 37. primaryFixed
                c(android.R.color.system_primary_fixed_dim),                // 38. primaryFixedDim
                c(android.R.color.system_on_primary_fixed),                 // 39. onPrimaryFixed
                c(android.R.color.system_on_primary_fixed_variant),         // 40. onPrimaryFixedVariant
                c(android.R.color.system_secondary_fixed),                  // 41. secondaryFixed
                c(android.R.color.system_secondary_fixed_dim),              // 42. secondaryFixedDim
                c(android.R.color.system_on_secondary_fixed),               // 43. onSecondaryFixed
                c(android.R.color.system_on_secondary_fixed_variant),       // 44. onSecondaryFixedVariant
                c(android.R.color.system_tertiary_fixed),                   // 45. tertiaryFixed
                c(android.R.color.system_tertiary_fixed_dim),               // 46. tertiaryFixedDim
                c(android.R.color.system_on_tertiary_fixed),                // 47. onTertiaryFixed
                c(android.R.color.system_on_tertiary_fixed_variant),        // 48. onTertiaryFixedVariant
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
     * 拦截 TextSelectionColors (cwe(long handleColor, long backgroundColor))，
     * 将文本选区手柄与选区底色同步为当前 Monet primary（40% 透明度）。
     */
    private fun hookSelectionColors(
        app: Application,
        classLoader: ClassLoader,
        selectionColorsClassName: String?,
    ) {
        if (selectionColorsClassName == null) return
        val cls = XposedHelpers.findClassIfExists(selectionColorsClassName, classLoader) ?: return
        val ctor = cls.declaredConstructors.firstOrNull {
            it.parameterTypes.size == 2 &&
                it.parameterTypes[0] == Long::class.javaPrimitiveType &&
                it.parameterTypes[1] == Long::class.javaPrimitiveType
        } ?: return

        XposedBridge.hookMethod(ctor, object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                val ctx = activeContext(app)
                val dark = isSystemDark(ctx)
                val primaryArgb = ctx.getColor(
                    if (dark) android.R.color.system_primary_dark else android.R.color.system_primary_light
                )
                param.args[0] = toComposeColorLong(primaryArgb)
                param.args[1] = toComposeColorLong(withAlphaFraction(primaryArgb, 0.4f))
            }
        })
        XposedBridge.log("$TAG: hooked TextSelectionColors (${cls.name})")
    }

    /**
     * 拦截 AgyExtendedColors (jwl 30 参构造)：
     * - 保留功能语义色（success、warning、important、diffInsertedLine、diffRemovedLine、syntaxType、syntaxString、swipeArchive、swipeDelete）
     * - 将品牌蓝与玻璃面板色（link、inlineCode、onboardingGlass、onboardingGlowTop、onboardingVoice、newRunHalo、swipePin、swipeUnread）
     *   按当前 Monet 色板替换，并完整保留原版透明度通道。
     */
    private fun hookExtendedColors(
        app: Application,
        classLoader: ClassLoader,
        extendedColorsClassName: String?,
        amoledDark: Boolean,
    ) {
        if (extendedColorsClassName == null) return
        val cls = XposedHelpers.findClassIfExists(extendedColorsClassName, classLoader) ?: return
        val ctor = cls.declaredConstructors.firstOrNull { c ->
            val p = c.parameterTypes
            p.size == 30 &&
                p[9] == Float::class.javaPrimitiveType &&
                p[10] == Float::class.javaPrimitiveType &&
                p[0] == Long::class.javaPrimitiveType &&
                p[29] == Long::class.javaPrimitiveType
        } ?: return

        XposedBridge.hookMethod(ctor, object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                val ctx = activeContext(app)
                val dark = isSystemDark(ctx)

                val primary = ctx.getColor(
                    if (dark) android.R.color.system_primary_dark else android.R.color.system_primary_light
                )
                val primaryContainer = ctx.getColor(
                    if (dark) android.R.color.system_primary_container_dark else android.R.color.system_primary_container_light
                )
                val onPrimaryContainer = ctx.getColor(
                    if (dark) android.R.color.system_on_primary_container_dark else android.R.color.system_on_primary_container_light
                )
                val secondary = ctx.getColor(
                    if (dark) android.R.color.system_secondary_dark else android.R.color.system_secondary_light
                )
                val tertiary = ctx.getColor(
                    if (dark) android.R.color.system_tertiary_dark else android.R.color.system_tertiary_light
                )
                val onSurfaceVariant = ctx.getColor(
                    if (dark) android.R.color.system_on_surface_variant_dark else android.R.color.system_on_surface_variant_light
                )
                val outline = ctx.getColor(
                    if (dark) android.R.color.system_outline_dark else android.R.color.system_outline_light
                )
                val outlineVariant = ctx.getColor(
                    if (dark) android.R.color.system_outline_variant_dark else android.R.color.system_outline_variant_light
                )
                val surfaceContainer = if (dark && amoledDark) {
                    blendTowardBlack(ctx.getColor(android.R.color.system_surface_container_dark), 0.45f)
                } else {
                    ctx.getColor(
                        if (dark) android.R.color.system_surface_container_dark else android.R.color.system_surface_container_light
                    )
                }
                val surfaceContainerHigh = if (dark && amoledDark) {
                    blendTowardBlack(ctx.getColor(android.R.color.system_surface_container_high_dark), 0.35f)
                } else {
                    ctx.getColor(
                        if (dark) android.R.color.system_surface_container_high_dark else android.R.color.system_surface_container_high_light
                    )
                }
                val surfaceContainerLowest = if (dark && amoledDark) {
                    Color.BLACK
                } else {
                    ctx.getColor(
                        if (dark) android.R.color.system_surface_container_lowest_dark else android.R.color.system_surface_container_lowest_light
                    )
                }

                fun replaceKeepingAlpha(index: Int, targetRgb: Int) {
                    val orig = param.args[index] as? Long ?: return
                    val alpha = extractAlpha(orig)
                    param.args[index] = toComposeColorLong(withAlpha(targetRgb, alpha))
                }

                // link & inlineCode
                replaceKeepingAlpha(3, primary)
                replaceKeepingAlpha(4, if (dark) primary else onPrimaryContainer)

                // onboarding 中性面与玻璃态
                replaceKeepingAlpha(11, onSurfaceVariant)       // onboardingBodyGrey
                replaceKeepingAlpha(12, outline)                // onboardingDotIdle
                replaceKeepingAlpha(13, surfaceContainer)       // onboardingGlass
                replaceKeepingAlpha(14, surfaceContainerHigh)   // onboardingGlassControl
                replaceKeepingAlpha(15, surfaceContainerLowest) // onboardingGlassPanel
                replaceKeepingAlpha(16, outlineVariant)         // onboardingGlassStroke
                replaceKeepingAlpha(17, primaryContainer)       // onboardingGlowTop
                replaceKeepingAlpha(18, surfaceContainerHigh)   // onboardingStickerFill

                // onboarding 语音强调与新建任务光环
                replaceKeepingAlpha(19, primary)                // onboardingVoiceAccent
                replaceKeepingAlpha(20, primaryContainer)       // onboardingVoiceGlint
                replaceKeepingAlpha(21, primaryContainer)       // newRunHaloBloom
                replaceKeepingAlpha(22, primary)                // newRunHaloDot
                replaceKeepingAlpha(23, tertiary)               // newRunHaloGradientEnd
                replaceKeepingAlpha(24, primary)                // newRunHaloGradientMiddle
                replaceKeepingAlpha(25, primaryContainer)       // newRunHaloGradientStart

                // 列表侧滑 Pin / Unread（原版为品牌蓝系；Archive 橙 / Delete 红保持原语义色）
                replaceKeepingAlpha(26, primary)                // swipePin
                replaceKeepingAlpha(27, secondary)              // swipeUnread
            }
        })
        XposedBridge.log("$TAG: hooked AgyExtendedColors (${cls.name})")
    }

    /**
     * 免硬编码构建官方 Material 3 Expressive MotionScheme 代理：
     * 通过反射调用宿主传入的 Standard MotionScheme (daw/rie)，读取每个 0 参方法返回的 SpringSpec 刚度值
     * 自动识别 6 个方法（700/1400/300 -> Spatial, 1600/3800/800 -> Effects）并定位 SpringSpec 类。
     */
    private fun getOrBuildExpressiveMotionProxy(
        classLoader: ClassLoader,
        motionSchemeInterface: Class<*>,
        sampleMotionScheme: Any?,
    ): Any? {
        cachedMotionProxy?.let { return it }
        if (sampleMotionScheme == null) return null

        synchronized(motionProxyLock) {
            cachedMotionProxy?.let { return it }
            val built = runCatching {
                buildExpressiveMotionProxyFromSample(classLoader, motionSchemeInterface, sampleMotionScheme)
            }.onFailure {
                XposedBridge.log("$TAG: failed to build Expressive MotionScheme proxy: $it")
            }.getOrNull()
            if (built != null) {
                cachedMotionProxy = built
            }
            return built
        }
    }

    private fun buildExpressiveMotionProxyFromSample(
        classLoader: ClassLoader,
        motionSchemeInterface: Class<*>,
        sampleMotionScheme: Any,
    ): Any? {
        val zeroArgMethods = motionSchemeInterface.methods.filter {
            it.parameterTypes.isEmpty() && it.declaringClass == motionSchemeInterface
        }
        if (zeroArgMethods.size < 6) return null

        var springSpecClass: Class<*>? = null
        val detectedStiffnessByMethod = HashMap<String, Float>()

        for (m in zeroArgMethods) {
            val spec = runCatching { m.invoke(sampleMotionScheme) }.getOrNull() ?: continue
            val specCls = spec.javaClass
            val ctor = specCls.declaredConstructors.firstOrNull { c ->
                c.parameterTypes.contentEquals(
                    arrayOf(Float::class.javaPrimitiveType, Float::class.javaPrimitiveType, Any::class.java)
                )
            } ?: continue

            if (springSpecClass == null) {
                springSpecClass = specCls
            }
            val floatValues = specCls.declaredFields
                .filter { !Modifier.isStatic(it.modifiers) && it.type == Float::class.javaPrimitiveType }
                .mapNotNull { f ->
                    runCatching {
                        f.isAccessible = true
                        f.getFloat(spec)
                    }.getOrNull()
                }
            // SpringSpec 的两个 float 分别是 dampingRatio (~0.5..1.0) 与 stiffness (>= 100f)
            val stiffness = floatValues.maxOrNull() ?: continue
            detectedStiffnessByMethod[m.name] = stiffness
        }

        val resolvedSpringClass = springSpecClass ?: return null
        val springCtor = resolvedSpringClass.getDeclaredConstructor(
            Float::class.javaPrimitiveType,
            Float::class.javaPrimitiveType,
            Any::class.java,
        ).apply { isAccessible = true }

        val defaultEffects = springCtor.newInstance(1.0f, 1600f, null)
        val fastEffects = springCtor.newInstance(1.0f, 3800f, null)
        val slowEffects = springCtor.newInstance(1.0f, 800f, null)

        val defaultSpatial = springCtor.newInstance(0.8f, 380f, null)
        val fastSpatial = springCtor.newInstance(0.8f, 800f, null)
        val slowSpatial = springCtor.newInstance(0.8f, 200f, null)

        val methodToExpressiveSpec = HashMap<String, Any>()
        for ((methodName, stiffness) in detectedStiffnessByMethod) {
            val mapped = when {
                abs(stiffness - 700f) < 50f -> defaultSpatial
                abs(stiffness - 1400f) < 100f -> fastSpatial
                abs(stiffness - 300f) < 50f -> slowSpatial
                abs(stiffness - 1600f) < 100f -> defaultEffects
                abs(stiffness - 3800f) < 200f -> fastEffects
                abs(stiffness - 800f) < 50f -> slowEffects
                else -> defaultSpatial
            }
            methodToExpressiveSpec[methodName] = mapped
        }

        XposedBridge.log(
            "$TAG: built Expressive MotionScheme proxy (springClass=${resolvedSpringClass.name}, mapped=$detectedStiffnessByMethod)"
        )

        return Proxy.newProxyInstance(classLoader, arrayOf(motionSchemeInterface)) { proxy, method, args ->
            when (method.name) {
                "equals" -> args?.firstOrNull() === proxy
                "hashCode" -> System.identityHashCode(proxy)
                "toString" -> "ExpressiveMotionSchemeProxy"
                else -> methodToExpressiveSpec[method.name] ?: defaultSpatial
            }
        }
    }

    private fun hookActivityWindowBackground(
        classLoader: ClassLoader,
        activityClassName: String,
        amoledDark: Boolean,
    ) {
        val actClass = XposedHelpers.findClassIfExists(activityClassName, classLoader) ?: return
        val applyBg: (Activity) -> Unit = { activity ->
            val dark = isSystemDark(activity)
            val bgColor = when {
                dark && amoledDark -> Color.BLACK
                dark -> activity.getColor(android.R.color.system_background_dark)
                else -> activity.getColor(android.R.color.system_background_light)
            }
            activity.window?.setBackgroundDrawable(ColorDrawable(bgColor))
        }

        XposedHelpers.findAndHookMethod(
            actClass, "onCreate", Bundle::class.java,
            object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    applyBg(param.thisObject as Activity)
                }
            }
        )
        runCatching {
            XposedHelpers.findAndHookMethod(
                actClass, "onConfigurationChanged", Configuration::class.java,
                object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        applyBg(param.thisObject as Activity)
                    }
                }
            )
        }
    }

    /**
     * 补全 Material 3 Expressive 15 档 Emphasized 强调字重：
     * 宿主 jwp.c() 构造 30 参 Typography (dgr) 时直接把前 15 档（Baseline）原样复用给了后 15 档（Emphasized）。
     * 本 Hook 拦截 dgr 的 30 参主构造，当 args[15 + i] === args[i] 时按官方 M3E 规范阶梯提升 Emphasized 字重：
     * - Display (0..2)、Headline (3..5)、TitleLarge (6)、Body (9..11)：字重 +100（如 400 -> 500，500 -> 600，上限 800）
     * - TitleMedium/Small (7..8)、LabelLarge/Medium/Small (12..14)：字重 +200（如 500 -> 700 Bold，上限 800）
     * 通过 TextStyle.copy (fcj.y) 仅覆写 fontWeight（bit 2），100% 保留字体族、行高、字号与 OpenType 设置。
     */
    private fun hookEmphasizedTypography(typographyClass: Class<*>): Boolean {
        val ctor30 = typographyClass.declaredConstructors.firstOrNull { c ->
            val p = c.parameterTypes
            p.size == 30 && p.all { it == p[0] }
        } ?: return false

        val textStyleClass = ctor30.parameterTypes[0]

        // 定位 TextStyle 静态 copy 方法 fcj.y(fcj, long, long, FontWeight, FontFamily, String, ..., int mask)
        val copyMethod = textStyleClass.declaredMethods.firstOrNull { m ->
            Modifier.isStatic(m.modifiers) &&
                m.returnType == textStyleClass &&
                m.parameterTypes.size == 16 &&
                m.parameterTypes[0] == textStyleClass &&
                m.parameterTypes[1] == Long::class.javaPrimitiveType &&
                m.parameterTypes[2] == Long::class.javaPrimitiveType &&
                m.parameterTypes[5] == String::class.java &&
                m.parameterTypes[15] == Int::class.javaPrimitiveType
        } ?: return false

        val fontWeightClass = copyMethod.parameterTypes[3]
        val fontWeightCtor = fontWeightClass.declaredConstructors.firstOrNull {
            it.parameterTypes.size == 1 && it.parameterTypes[0] == Int::class.javaPrimitiveType
        }?.apply { isAccessible = true } ?: return false

        val weightIntField = fontWeightClass.declaredFields.firstOrNull {
            !Modifier.isStatic(it.modifiers) && it.type == Int::class.javaPrimitiveType
        }?.apply { isAccessible = true } ?: return false

        copyMethod.isAccessible = true
        // 仅修改 bit 2 (fontWeight)，其余全部沿用原 TextStyle 字段
        val copyOnlyFontWeightMask = 0xFFFFFF xor 4

        XposedBridge.hookMethod(ctor30, object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                for (i in 0 until 15) {
                    val baseStyle = param.args[i] ?: continue
                    val emphStyle = param.args[15 + i]
                    // 仅当宿主未区分 Emphasized 槽位（直接复用同一实例）时补全强调字重
                    if (emphStyle !== baseStyle) continue

                    val baseWeight = extractFontWeight(baseStyle, fontWeightClass, weightIntField) ?: 400
                    val delta = when (i) {
                        7, 8, 12, 13, 14 -> 200 // titleMedium/Small, labelLarge/Medium/Small
                        else -> 100              // display*, headline*, titleLarge, body*
                    }
                    val targetWeight = (baseWeight + delta).coerceIn(500, 800)
                    if (targetWeight == baseWeight) continue

                    runCatching {
                        val newWeightObj = fontWeightCtor.newInstance(targetWeight)
                        val copied = copyMethod.invoke(
                            null,
                            baseStyle,
                            0L,
                            0L,
                            newWeightObj,
                            null,
                            null,
                            0L,
                            null,
                            0,
                            0,
                            0L,
                            null,
                            null,
                            0,
                            0,
                            copyOnlyFontWeightMask,
                        )
                        if (copied != null) {
                            param.args[15 + i] = copied
                        }
                    }
                }
            }
        })

        XposedBridge.log(
            "$TAG: hooked M3E 15-slot Emphasized Typography (${typographyClass.name}, style=${textStyleClass.name})"
        )
        return true
    }

    private fun extractFontWeight(
        textStyle: Any,
        fontWeightClass: Class<*>,
        weightIntField: java.lang.reflect.Field,
    ): Int? {
        for (field in textStyle.javaClass.declaredFields) {
            if (Modifier.isStatic(field.modifiers)) continue
            val sub = runCatching {
                field.isAccessible = true
                field.get(textStyle)
            }.getOrNull() ?: continue

            if (fontWeightClass.isInstance(sub)) {
                return runCatching { weightIntField.getInt(sub) }.getOrNull()
            }

            // TextStyle.b 为 SpanStyle (fbt)，内部持有 FontWeight (fep) 字段
            for (inner in sub.javaClass.declaredFields) {
                if (Modifier.isStatic(inner.modifiers) || inner.type != fontWeightClass) continue
                val fw = runCatching {
                    inner.isAccessible = true
                    inner.get(sub)
                }.getOrNull() ?: continue
                return runCatching { weightIntField.getInt(fw) }.getOrNull()
            }
        }
        return null
    }

    /**
     * 补全 Material 3 Expressive Shapes 圆角梯度增强：
     * 免硬编码从宿主传入的 Shapes (dcp) 推导 RoundedCornerShape (cev) 与 DpCornerSize (cex)，
     * 构造更柔和的 M3E 圆角阶梯（保留 full 与 none 不变）：
     * - extraSmall: 4dp -> 6dp
     * - small: 8dp -> 12dp
     * - medium: 12dp -> 16dp
     * - large: 16dp -> 20dp
     * - largeIncreased: 20dp -> 24dp
     * - extraLarge: 28dp -> 32dp
     * - extraLargeIncreased: 32dp -> 36dp
     * - extraExtraLarge: 48dp -> 48dp
     */
    private fun getOrBuildExpressiveShapes(
        shapesClass: Class<*>,
        sampleShapes: Any?,
    ): Any? {
        cachedExpressiveShapes?.let { return it }
        if (sampleShapes == null) return null

        synchronized(shapesLock) {
            cachedExpressiveShapes?.let { return it }
            val built = runCatching {
                buildExpressiveShapesFromSample(shapesClass, sampleShapes)
            }.onFailure {
                XposedBridge.log("$TAG: buildExpressiveShapes failed: $it")
            }.getOrNull()
            if (built != null) {
                cachedExpressiveShapes = built
            }
            return built
        }
    }

    private fun buildExpressiveShapesFromSample(
        shapesClass: Class<*>,
        sampleShapes: Any,
    ): Any? {
        // 查找 dcp 9 参主构造：(extraSmall, small, medium, large, extraLarge, largeIncreased, extraLargeIncreased, extraExtraLarge, int mask)
        val ctor9 = shapesClass.declaredConstructors.firstOrNull { c ->
            val p = c.parameterTypes
            p.size == 9 &&
                p[8] == Int::class.javaPrimitiveType &&
                (0..7).all { p[it] == p[0] }
        }?.apply { isAccessible = true } ?: return null

        val cornerBasedShapeClass = ctor9.parameterTypes[0]
        val shapeCtor4 = cornerBasedShapeClass.declaredConstructors.firstOrNull { c ->
            val p = c.parameterTypes
            p.size == 4 && p.all { it == p[0] }
        }?.apply { isAccessible = true } ?: return null

        val cornerSizeInterface = shapeCtor4.parameterTypes[0]

        // 从 sampleShapes 的任意一个 RoundedCornerShape 实例中提取 DpCornerSize (cex(float))
        val sampleShape = shapesClass.declaredFields
            .filter { !Modifier.isStatic(it.modifiers) && it.type == cornerBasedShapeClass }
            .firstNotNullOfOrNull { f ->
                runCatching {
                    f.isAccessible = true
                    f.get(sampleShapes)
                }.getOrNull()
            } ?: return null

        val dpCornerSizeCtor = cornerBasedShapeClass.declaredFields
            .filter { !Modifier.isStatic(it.modifiers) && cornerSizeInterface.isAssignableFrom(it.type) }
            .firstNotNullOfOrNull { f ->
                runCatching {
                    f.isAccessible = true
                    val cornerSizeObj = f.get(sampleShape) ?: return@runCatching null
                    cornerSizeObj.javaClass.declaredConstructors.firstOrNull { c ->
                        c.parameterTypes.size == 1 && c.parameterTypes[0] == Float::class.javaPrimitiveType
                    }?.apply { isAccessible = true }
                }.getOrNull()
            } ?: return null

        fun roundedDp(dp: Float): Any {
            val size = dpCornerSizeCtor.newInstance(dp)
            return shapeCtor4.newInstance(size, size, size, size)
        }

        val shapes = ctor9.newInstance(
            roundedDp(6f),   // arg0 -> a: extraSmall
            roundedDp(12f),  // arg1 -> b: small
            roundedDp(16f),  // arg2 -> c: medium
            roundedDp(20f),  // arg3 -> d: large
            roundedDp(32f),  // arg4 -> e: extraLarge
            roundedDp(24f),  // arg5 -> f: largeIncreased
            roundedDp(36f),  // arg6 -> g: extraLargeIncreased
            roundedDp(48f),  // arg7 -> h: extraExtraLarge
            0,               // mask = 0 (使用上述 8 个自定义圆角，保留默认 full / none)
        )
        XposedBridge.log("$TAG: built M3E Expressive Shapes (${shapesClass.name})")
        return shapes
    }
}
