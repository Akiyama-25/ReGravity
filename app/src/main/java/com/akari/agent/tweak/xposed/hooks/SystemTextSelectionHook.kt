package com.akari.agent.tweak.xposed.hooks

import com.akari.agent.tweak.prefs.TweakConfig
import com.akari.agent.tweak.xposed.ResolvedAnchors
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import java.lang.reflect.Modifier

/**
 * 恢复系统原生文本选择器并保留 Quote：
 * 1. 拦截 ProvidableCompositionLocal.provides(value)：当 App 试图向 LocalTextContextMenuToolbarProvider
 *    注入自定义弹窗 Provider (nbl) 时，将其替换为 null，让 Compose 自动回落到原生 Android ActionMode.TYPE_FLOATING。
 * 2. 拦截菜单过滤辅助类 (ndz) 的白名单判断方法 e(Object, List)：当其返回 null 时改为返回 Boolean.TRUE，
 *    自动放行全部系统菜单项（全选、翻译、分享、PROCESS_TEXT），完整保留 Quote，并维持原版 Copy 去重逻辑。
 */
object SystemTextSelectionHook {
    private const val TAG = "AkariTweak/TextSelection"

    fun install(
        classLoader: ClassLoader,
        anchors: ResolvedAnchors,
        config: TweakConfig,
    ) {
        // 第 1 步：解除 App 自有文本选择器弹窗样式 -> 回归系统原生 ActionMode
        val customProviderName = anchors.customTextProviderClass
        if (customProviderName != null) {
            val customProviderClass = XposedHelpers.findClassIfExists(customProviderName, classLoader)
            if (customProviderClass != null) {
                hookCompositionLocalProvides(classLoader, customProviderClass)
            }
        }

        // 第 2 步：放开菜单项白名单过滤，保留 Quote + 恢复全部系统选项 + 自动去重 Copy
        val filterHelperName = anchors.selectionFilterHelperClass
        if (filterHelperName != null && config.keepQuoteAction) {
            val filterHelperClass = XposedHelpers.findClassIfExists(filterHelperName, classLoader)
            if (filterHelperClass != null) {
                hookSelectionFilter(filterHelperClass)
            }
        }
    }

    private fun hookCompositionLocalProvides(
        classLoader: ClassLoader,
        customProviderClass: Class<*>,
    ) {
        // nwq.aX 通过 dpk.b(nblVar) 构造 ProvidedValue；拦截该自定义 Provider 的构造与注入
        // 更通用且零误伤的方式：Hook customProviderClass 的 showTextContextMenu 方法不生效，
        // 而是直接找到 ProvidableCompositionLocal 基类（dpk）并拦截单参 (Object) 返回 ProvidedValue 的方法
        val providableLocalClass = findProvidableCompositionLocal(classLoader)
        if (providableLocalClass == null) {
            XposedBridge.log("$TAG: ProvidableCompositionLocal not found, skipping style override")
            return
        }

        providableLocalClass.declaredMethods
            .filter {
                !Modifier.isStatic(it.modifiers) &&
                    it.parameterTypes.size == 1 &&
                    it.parameterTypes[0] == Any::class.java &&
                    it.returnType != Void.TYPE
            }
            .forEach { method ->
                XposedBridge.hookMethod(method, object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        val provided = param.args[0]
                        if (provided != null && customProviderClass.isInstance(provided)) {
                            // 替换为 null -> Compose 自动启用内置 AndroidTextContextMenuToolbarProvider (ActionMode)
                            param.args[0] = null
                        }
                    }
                })
            }

        XposedBridge.log("$TAG: hooked ${providableLocalClass.name} to bypass ${customProviderClass.name}")
    }

    private fun findProvidableCompositionLocal(classLoader: ClassLoader): Class<*>? {
        // 优先从已知锚点类 dpk 验证（具有抽象/非静态 provides(Object)）
        return XposedHelpers.findClassIfExists("dpk", classLoader)
    }

    private fun hookSelectionFilter(filterHelperClass: Class<*>) {
        // ndz.e(Object key, List annotations): Boolean?
        // 对 Copy / PillCopy 返回 true/false 做去重，对其他所有项原版返回 null（导致 mzl 丢弃非 Quote 项）
        val targetMethod = filterHelperClass.declaredMethods.firstOrNull { method ->
            Modifier.isStatic(method.modifiers) &&
                method.returnType == java.lang.Boolean::class.java &&
                method.parameterTypes.size == 2 &&
                method.parameterTypes[0] == Any::class.java &&
                List::class.java.isAssignableFrom(method.parameterTypes[1])
        }

        if (targetMethod == null) {
            XposedBridge.log("$TAG: filter method (Object, List) -> Boolean not found in ${filterHelperClass.name}")
            return
        }

        XposedBridge.hookMethod(targetMethod, object : XC_MethodHook() {
            override fun afterHookedMethod(param: MethodHookParam) {
                // 仅当原方法返回 null（非 Copy 去重项）时改为 true -> 放行全选/翻译/分享/PROCESS_TEXT 以及 Quote
                if (param.result == null) {
                    param.result = java.lang.Boolean.TRUE
                }
            }
        })

        XposedBridge.log("$TAG: hooked ${filterHelperClass.name}.${targetMethod.name} -> allow system items + Quote")
    }
}
