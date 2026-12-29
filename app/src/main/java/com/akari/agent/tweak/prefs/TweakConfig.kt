package com.akari.agent.tweak.prefs

import android.annotation.SuppressLint
import android.content.Context
import android.content.SharedPreferences
import com.akari.agent.tweak.BuildConfig
import de.robv.android.xposed.XSharedPreferences

data class TweakConfig(
    // 1. Material 3 Expressive 视觉替换
    val enableM3E: Boolean = true,
    val enableMonetDynamicColor: Boolean = true,
    val enableAmoledDark: Boolean = false,
    val enableExpressiveMotion: Boolean = true,
    val enableEmphasizedTypography: Boolean = true,
    val enableExpressiveShapes: Boolean = true,
    // 2. 全局系统字体
    val enableSystemFont: Boolean = true,
    val clearFontFeatureSettings: Boolean = true,
    val hookLegacyTypeface: Boolean = true,
    // 3. 通知链路优化（方案 A：推送抢跑预热）
    val enableNotificationPrewarm: Boolean = true,
    val prewarmWindowSeconds: Int = 20,
    val acquirePrewarmWakeLock: Boolean = true,
    // 4. 系统原生文本选择器（保留 Quote）
    val enableSystemTextSelection: Boolean = true,
    val keepQuoteAction: Boolean = true,
) {
    companion object {
        const val PREFS_NAME = "akari_agent_tweak_prefs"

        const val KEY_ENABLE_M3E = "enable_m3e"
        const val KEY_ENABLE_MONET = "enable_monet"
        const val KEY_ENABLE_AMOLED = "enable_amoled"
        const val KEY_ENABLE_MOTION = "enable_motion"
        const val KEY_ENABLE_EMPHASIZED_TYPOGRAPHY = "enable_emphasized_typography"
        const val KEY_ENABLE_EXPRESSIVE_SHAPES = "enable_expressive_shapes"

        const val KEY_ENABLE_SYSTEM_FONT = "enable_system_font"
        const val KEY_CLEAR_FONT_FEATURES = "clear_font_features"
        const val KEY_HOOK_LEGACY_TYPEFACE = "hook_legacy_typeface"

        const val KEY_ENABLE_PREWARM = "enable_prewarm"
        const val KEY_PREWARM_SECONDS = "prewarm_seconds"
        const val KEY_PREWARM_WAKELOCK = "prewarm_wakelock"

        const val KEY_ENABLE_SYSTEM_TEXT_SELECTION = "enable_system_text_selection"
        const val KEY_KEEP_QUOTE = "keep_quote"

        @Suppress("DEPRECATION")
        @SuppressLint("WorldReadableFiles")
        fun getAppPrefs(context: Context): SharedPreferences {
            return try {
                context.getSharedPreferences(PREFS_NAME, Context.MODE_WORLD_READABLE)
            } catch (_: SecurityException) {
                // 未在 LSPosed 中启用模块或框架未接管 MODE_WORLD_READABLE 时降级
                context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            }
        }

        fun loadFromApp(prefs: SharedPreferences): TweakConfig = TweakConfig(
            enableM3E = prefs.getBoolean(KEY_ENABLE_M3E, true),
            enableMonetDynamicColor = prefs.getBoolean(KEY_ENABLE_MONET, true),
            enableAmoledDark = prefs.getBoolean(KEY_ENABLE_AMOLED, false),
            enableExpressiveMotion = prefs.getBoolean(KEY_ENABLE_MOTION, true),
            enableEmphasizedTypography = prefs.getBoolean(KEY_ENABLE_EMPHASIZED_TYPOGRAPHY, true),
            enableExpressiveShapes = prefs.getBoolean(KEY_ENABLE_EXPRESSIVE_SHAPES, true),
            enableSystemFont = prefs.getBoolean(KEY_ENABLE_SYSTEM_FONT, true),
            clearFontFeatureSettings = prefs.getBoolean(KEY_CLEAR_FONT_FEATURES, true),
            hookLegacyTypeface = prefs.getBoolean(KEY_HOOK_LEGACY_TYPEFACE, true),
            enableNotificationPrewarm = prefs.getBoolean(KEY_ENABLE_PREWARM, true),
            prewarmWindowSeconds = prefs.getInt(KEY_PREWARM_SECONDS, 20).coerceIn(10, 45),
            acquirePrewarmWakeLock = prefs.getBoolean(KEY_PREWARM_WAKELOCK, true),
            enableSystemTextSelection = prefs.getBoolean(KEY_ENABLE_SYSTEM_TEXT_SELECTION, true),
            keepQuoteAction = prefs.getBoolean(KEY_KEEP_QUOTE, true),
        )

        fun saveToApp(prefs: SharedPreferences, config: TweakConfig) {
            prefs.edit()
                .putBoolean(KEY_ENABLE_M3E, config.enableM3E)
                .putBoolean(KEY_ENABLE_MONET, config.enableMonetDynamicColor)
                .putBoolean(KEY_ENABLE_AMOLED, config.enableAmoledDark)
                .putBoolean(KEY_ENABLE_MOTION, config.enableExpressiveMotion)
                .putBoolean(KEY_ENABLE_EMPHASIZED_TYPOGRAPHY, config.enableEmphasizedTypography)
                .putBoolean(KEY_ENABLE_EXPRESSIVE_SHAPES, config.enableExpressiveShapes)
                .putBoolean(KEY_ENABLE_SYSTEM_FONT, config.enableSystemFont)
                .putBoolean(KEY_CLEAR_FONT_FEATURES, config.clearFontFeatureSettings)
                .putBoolean(KEY_HOOK_LEGACY_TYPEFACE, config.hookLegacyTypeface)
                .putBoolean(KEY_ENABLE_PREWARM, config.enableNotificationPrewarm)
                .putInt(KEY_PREWARM_SECONDS, config.prewarmWindowSeconds.coerceIn(10, 45))
                .putBoolean(KEY_PREWARM_WAKELOCK, config.acquirePrewarmWakeLock)
                .putBoolean(KEY_ENABLE_SYSTEM_TEXT_SELECTION, config.enableSystemTextSelection)
                .putBoolean(KEY_KEEP_QUOTE, config.keepQuoteAction)
                .apply()
        }

        fun loadFromXposed(): TweakConfig {
            val xprefs = XSharedPreferences(BuildConfig.APPLICATION_ID, PREFS_NAME)
            xprefs.makeWorldReadable()
            xprefs.reload()
            return loadFromApp(xprefs)
        }
    }
}
