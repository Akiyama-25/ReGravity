package com.akari.agent.tweak.xposed.hooks

import android.graphics.Typeface
import com.akari.agent.tweak.prefs.TweakConfig
import com.akari.agent.tweak.xposed.ResolvedAnchors
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import java.lang.reflect.Modifier

/**
 * 全局系统字体替换：
 * 1. 拦截字体工厂 (jwp) 中所有返回 FontFamily (fee) 的方法，直接返回 FontFamily.Default
 * 2. 拦截字体工厂 (jwp) 中接收 FontFamily 构建正文 TextStyle 的方法（如 jwp.k），以及 TextStyle (fcj) 构造与 copy 方法 (fcj.y)：
 *    - 捕获 jwp.l() 内联构造的 Akari-sans 正文字体（fehVar）并替换为 FontFamily.Default
 *    - 完整保留代码块等宽字体（Akari-sans-code / monospace）
 *    - 可选在构造/复制阶段直接清空 Akari-sans 专属 OpenType 特性（"ss02" 1, "calt" 0, "liga" 0）
 * 3. 兜底拦截 Typeface.create("Akari-sans*" / "Google Sans*", style)，接管非 Compose 辅助页面
 */
object SystemFontHook {
    private const val TAG = "AkariTweak/Font"

    fun install(
        classLoader: ClassLoader,
        anchors: ResolvedAnchors,
        config: TweakConfig,
    ) {
        val fontFamilyClass = anchors.fontFamilyClass?.let {
            XposedHelpers.findClassIfExists(it, classLoader)
        }
        val fontFactoryClass = anchors.fontFactoryClass?.let {
            XposedHelpers.findClassIfExists(it, classLoader)
        }
        val typographyClass = anchors.typographyClass?.let {
            XposedHelpers.findClassIfExists(it, classLoader)
        }

        if (fontFamilyClass != null) {
            val defaultFontFamily = resolveDefaultFontFamily(fontFamilyClass)
            if (defaultFontFamily != null) {
                if (fontFactoryClass != null) {
                    hookFontFactory(fontFactoryClass, fontFamilyClass, defaultFontFamily)
                }

                // 通过 Typography (dgr) 的 30 参主构造自动推导 TextStyle (fcj) 类，免硬编码类名
                val textStyleClass = resolveTextStyleClass(typographyClass)
                if (textStyleClass != null) {
                    hookTextStyleConstruction(
                        textStyleClass = textStyleClass,
                        fontFamilyClass = fontFamilyClass,
                        defaultFontFamily = defaultFontFamily,
                        clearFontFeatures = config.clearFontFeatureSettings,
                    )
                } else {
                    XposedBridge.log("$TAG: TextStyle class could not be resolved from Typography")
                }
            }
        }

        // 兜底：拦截 XML View 页面对 Akari-sans / Google Sans 的加载
        if (config.hookLegacyTypeface) {
            XposedHelpers.findAndHookMethod(
                Typeface::class.java,
                "create",
                String::class.java,
                Int::class.javaPrimitiveType,
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        val family = param.args[0] as? String ?: return
                        if (family.contains("@TARGET_FONT_FAMILY@", ignoreCase = true) ||
                            family.contains("Google Sans", ignoreCase = true)
                        ) {
                            param.args[0] = null
                        }
                    }
                }
            )
        }
    }

    /**
     * 在 FontFamily (fee) 静态字段中找到 FontFamily.Default（字段类型为 fee 基类本身：fee.e = new fea()）。
     */
    private fun resolveDefaultFontFamily(fontFamilyClass: Class<*>): Any? {
        val exactField = fontFamilyClass.declaredFields.firstOrNull { field ->
            Modifier.isStatic(field.modifiers) && field.type == fontFamilyClass
        }
        return runCatching {
            exactField?.apply { isAccessible = true }?.get(null)
        }.getOrNull()
    }

    private fun resolveTextStyleClass(typographyClass: Class<*>?): Class<*>? {
        if (typographyClass == null) return null
        val ctor30 = typographyClass.declaredConstructors.firstOrNull { c ->
            val p = c.parameterTypes
            p.size == 30 && p.all { it == p[0] }
        } ?: return null
        return ctor30.parameterTypes[0]
    }

    /**
     * 判断某个 FontFamily 是否为等宽/代码字体（需保留，避免破坏代码块排版）。
     */
    private fun isMonospaceOrCodeFont(fontFamily: Any): Boolean {
        val desc = runCatching { fontFamily.toString() }.getOrDefault("")
        return desc.contains("monospace", ignoreCase = true) ||
            desc.contains("code", ignoreCase = true) ||
            desc.contains("FontFamily.Serif", ignoreCase = true) ||
            desc.contains("FontFamily.Cursive", ignoreCase = true)
    }

    /**
     * 判断是否为宿主自定义的非等宽 FontFamily（如 Akari-sans / Akari Sans 可下载字体列表），应替换为 FontFamily.Default。
     */
    private fun shouldReplaceFontFamily(fontFamily: Any?, defaultFontFamily: Any): Boolean {
        if (fontFamily == null || fontFamily === defaultFontFamily) return false
        if (isMonospaceOrCodeFont(fontFamily)) return false
        val desc = runCatching { fontFamily.toString() }.getOrDefault("")
        // 仅替换 FontListFontFamily / Akari-sans / Google Sans，不误伤系统通用 GenericFontFamily
        return desc.startsWith("FontListFontFamily(") ||
            desc.contains("@TARGET_FONT_FAMILY@", ignoreCase = true) ||
            desc.contains("Google Sans", ignoreCase = true)
    }

    private fun shouldClearFeatureSettings(value: String?): Boolean {
        if (value == null) return false
        return value.contains("\"ss02\"") ||
            (value.contains("\"calt\"") && value.contains("\"liga\""))
    }

    private fun hookFontFactory(
        fontFactoryClass: Class<*>,
        fontFamilyClass: Class<*>,
        defaultFontFamily: Any,
    ) {
        var retHooked = 0
        var argHooked = 0

        for (method in fontFactoryClass.declaredMethods) {
            if (!Modifier.isStatic(method.modifiers) || Modifier.isAbstract(method.modifiers)) continue

            // 1. 直接返回 FontFamily 的方法 (jwp.i / jwp.m) -> 直接返回 FontFamily.Default，跳过构建可下载字体列表
            if (method.returnType == fontFamilyClass) {
                XposedBridge.hookMethod(method, object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        param.result = defaultFontFamily
                    }
                })
                retHooked++
                continue
            }

            // 2. 接收 FontFamily 参数的辅助方法（如 jwp.k(fee, float, float) 用于构造 jwp.l() 里的 5 个正文样式）
            val feeParamIndices = method.parameterTypes.mapIndexedNotNull { idx, t ->
                if (t == fontFamilyClass) idx else null
            }
            if (feeParamIndices.isNotEmpty()) {
                XposedBridge.hookMethod(method, object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        for (idx in feeParamIndices) {
                            if (shouldReplaceFontFamily(param.args[idx], defaultFontFamily)) {
                                param.args[idx] = defaultFontFamily
                            }
                        }
                    }
                })
                argHooked++
            }
        }

        XposedBridge.log(
            "$TAG: hooked FontFactory (${fontFactoryClass.name}): returnHooked=$retHooked, argHooked=$argHooked"
        )
    }

    /**
     * 在 TextStyle (fcj) 构造与 copy (fcj.y) 阶段直接不可变替换：
     * - 兜底捕获 jwp.l() / jwp.c() 及任意路径构造的 Akari-sans TextStyle（包括全部对话正文）
     * - 准确清除 Akari-sans 专属 fontFeatureSettings（修复原版误用 "defpackage." 前缀导致完全失效的 Bug）
     */
    private fun hookTextStyleConstruction(
        textStyleClass: Class<*>,
        fontFamilyClass: Class<*>,
        defaultFontFamily: Any,
        clearFontFeatures: Boolean,
    ) {
        var ctorHooked = 0
        var copyHooked = 0

        // 1. Hook fcj 的带 FontFamily + String 参数的构造函数（如 12 参合成主构造）
        for (ctor in textStyleClass.declaredConstructors) {
            val params = ctor.parameterTypes
            val feeIdx = params.indexOfFirst { it == fontFamilyClass }
            val strIdx = params.indexOfFirst { it == String::class.java }
            if (feeIdx < 0 && strIdx < 0) continue

            XposedBridge.hookMethod(ctor, object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    if (feeIdx >= 0 && shouldReplaceFontFamily(param.args[feeIdx], defaultFontFamily)) {
                        param.args[feeIdx] = defaultFontFamily
                    }
                    if (clearFontFeatures && strIdx >= 0) {
                        val feat = param.args[strIdx] as? String
                        if (shouldClearFeatureSettings(feat)) {
                            param.args[strIdx] = null
                        }
                    }
                }
            })
            ctorHooked++
        }

        // 2. Hook fcj 的静态 copy 方法（如 fcj.y(fcj, ..., fee, String, ..., int mask)）
        for (method in textStyleClass.declaredMethods) {
            if (!Modifier.isStatic(method.modifiers) || Modifier.isAbstract(method.modifiers)) continue
            if (method.returnType != textStyleClass) continue
            val params = method.parameterTypes
            val feeIdx = params.indexOfFirst { it == fontFamilyClass }
            val strIdx = params.indexOfFirst { it == String::class.java }
            if (feeIdx < 0 && strIdx < 0) continue

            XposedBridge.hookMethod(method, object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    if (feeIdx >= 0 && shouldReplaceFontFamily(param.args[feeIdx], defaultFontFamily)) {
                        param.args[feeIdx] = defaultFontFamily
                    }
                    if (clearFontFeatures && strIdx >= 0) {
                        val feat = param.args[strIdx] as? String
                        if (shouldClearFeatureSettings(feat)) {
                            param.args[strIdx] = null
                        }
                    }
                }
            })
            copyHooked++
        }

        XposedBridge.log(
            "$TAG: hooked TextStyle (${textStyleClass.name}): ctors=$ctorHooked, copyMethods=$copyHooked, clearFeatures=$clearFontFeatures"
        )
    }
}
