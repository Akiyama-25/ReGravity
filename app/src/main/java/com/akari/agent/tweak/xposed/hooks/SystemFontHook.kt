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
 * 2. 可选清空 Akari-sans 专属 OpenType 特性字符串 ("ss02" 1, "calt" 0, "liga" 0)
 * 3. 兜底拦截 Typeface.create("Akari-sans*", style)，接管非 Compose 辅助页面
 */
object SystemFontHook {
    private const val TAG = "AkariTweak/Font"

    fun install(
        classLoader: ClassLoader,
        anchors: ResolvedAnchors,
        config: TweakConfig,
    ) {
        val fontFamilyClassName = anchors.fontFamilyClass
        val fontFactoryClassName = anchors.fontFactoryClass

        if (fontFamilyClassName != null && fontFactoryClassName != null) {
            val fontFamilyClass = XposedHelpers.findClassIfExists(fontFamilyClassName, classLoader)
            val fontFactoryClass = XposedHelpers.findClassIfExists(fontFactoryClassName, classLoader)

            if (fontFamilyClass != null && fontFactoryClass != null) {
                val defaultFontFamily = resolveDefaultFontFamily(fontFamilyClass)
                if (defaultFontFamily != null) {
                    fontFactoryClass.declaredMethods
                        .filter { Modifier.isStatic(it.modifiers) && it.returnType == fontFamilyClass }
                        .forEach { method ->
                            XposedBridge.hookMethod(method, object : XC_MethodHook() {
                                override fun beforeHookedMethod(param: MethodHookParam) {
                                    param.result = defaultFontFamily
                                }
                            })
                        }
                    XposedBridge.log("$TAG: hooked FontFactory (${fontFactoryClass.name}) -> FontFamily.Default")
                }

                // 可选：清除为 Akari Sans 定制的 fontFeatureSettings
                if (config.clearFontFeatureSettings) {
                    hookClearFontFeatures(fontFactoryClass)
                }
            }
        }

        // 兜底：拦截 XML View 页面对 Akari-sans 的加载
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
     * 在 FontFamily (fee) 静态字段中找到 FontFamily.Default（类型为 fee 基类本身或其无参默认子类，非 GenericFontFamily）。
     */
    private fun resolveDefaultFontFamily(fontFamilyClass: Class<*>): Any? {
        // 优先查找字段类型为 fontFamilyClass 本身的静态字段 (fee.e = new fea())
        val exactField = fontFamilyClass.declaredFields.firstOrNull { field ->
            Modifier.isStatic(field.modifiers) && field.type == fontFamilyClass
        }
        return runCatching {
            exactField?.apply { isAccessible = true }?.get(null)
        }.getOrNull()
    }

    private fun hookClearFontFeatures(fontFactoryClass: Class<*>) {
        // TextStyle (fcj) 构造在 jwp 中用于生成排版；通过查找返回 TextStyle 的方法并清空 featureSettings
        val textStyleMethods = fontFactoryClass.declaredMethods.filter { method ->
            Modifier.isStatic(method.modifiers) &&
                method.returnType != Void.TYPE &&
                method.returnType.name.startsWith("defpackage.") &&
                method.parameterTypes.size >= 3
        }
        for (m in textStyleMethods) {
            XposedBridge.hookMethod(m, object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    val result = param.result ?: return
                    // 查找字符串字段值为 ""ss02" 1, "calt" 0, "liga" 0" 的内部 SpanStyle 并清空（容错跳过）
                    clearFeatureStringRecursively(result, depth = 0)
                }
            })
        }
    }

    private fun clearFeatureStringRecursively(obj: Any, depth: Int) {
        if (depth > 2) return
        for (field in obj.javaClass.declaredFields) {
            if (Modifier.isStatic(field.modifiers)) continue
            runCatching {
                field.isAccessible = true
                val v = field.get(obj)
                if (v is String && v.contains("\"ss02\"")) {
                    field.set(obj, null)
                } else if (v != null && depth < 2 && v.javaClass.name.startsWith("defpackage.")) {
                    clearFeatureStringRecursively(v, depth + 1)
                }
            }
        }
    }
}
