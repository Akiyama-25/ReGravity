package com.akari.agent.tweak.xposed.hooks

import com.akari.agent.tweak.prefs.TweakConfig
import com.akari.agent.tweak.xposed.ResolvedAnchors
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import java.lang.reflect.Modifier

/**
 * 恢复系统原生文本选择器并按需保留 Quote：
 * 1. Hook ProvidableCompositionLocal (dpk) 的具体子类（如 dpu/dtm/dpn/dtl）上的 provides(Object) 具体实现方法
 *    （绝不 Hook 抽象方法 dpk.b），当宿主尝试注入自定义弹窗 Provider (nbl) 时将值替换为 null，
 *    让 Compose 的 ProvideDefaultPlatformTextContextMenu 自动回落至原生 Android ActionMode.TYPE_FLOATING (cke)。
 * 2. Hook 菜单过滤辅助类 (ndz) 的静态方法 e(Object key, List annotations): Boolean?：
 *    - 原版返回非 null（Copy / CleanCopy 去重逻辑）时保持原样；
 *    - 原版返回 null 时：若关闭 keepQuoteAction 且 key 为 QuoteMenuItemKey (nbz) 则返回 false，
 *      其余全部返回 true，放行全选、翻译、分享、PROCESS_TEXT 等系统菜单项以及（开启时的）Quote / Comment。
 */
object SystemTextSelectionHook {
    private const val TAG = "AkariTweak/TextSelection"

    fun install(
        classLoader: ClassLoader,
        anchors: ResolvedAnchors,
        config: TweakConfig,
    ) {
        // 第 1 步：屏蔽 App 自绘文本选择弹窗 Provider (nbl) -> 自动回落系统原生悬浮 ActionMode
        val customProviderName = anchors.customTextProviderClass
        if (customProviderName != null) {
            val customProviderClass = XposedHelpers.findClassIfExists(customProviderName, classLoader)
            if (customProviderClass != null) {
                hookProvidableLocalSubclasses(classLoader, anchors.providableLocalSubclasses, customProviderClass)
            } else {
                XposedBridge.log("$TAG: custom provider class not found: $customProviderName")
            }
        } else {
            XposedBridge.log("$TAG: customTextProviderClass anchor missing, skipping popup override")
        }

        // 第 2 步：解除菜单项白名单过滤，放行全部系统项并按配置决定是否保留 Quote（维持 Copy/CleanCopy 去重）
        val filterHelperName = anchors.selectionFilterHelperClass
        if (filterHelperName != null) {
            val filterHelperClass = XposedHelpers.findClassIfExists(filterHelperName, classLoader)
            val quoteKeyClass = anchors.quoteMenuItemKeyClass?.let {
                XposedHelpers.findClassIfExists(it, classLoader)
            }
            if (filterHelperClass != null) {
                hookSelectionFilter(filterHelperClass, quoteKeyClass, config.keepQuoteAction)
            } else {
                XposedBridge.log("$TAG: filter helper class not found: $filterHelperName")
            }
        } else {
            XposedBridge.log("$TAG: selectionFilterHelperClass anchor missing, skipping filter override")
        }
    }

    private fun hookProvidableLocalSubclasses(
        classLoader: ClassLoader,
        subclassNames: List<String>,
        customProviderClass: Class<*>,
    ) {
        if (subclassNames.isEmpty()) {
            XposedBridge.log("$TAG: providableLocalSubclasses anchor empty, skipping popup override")
            return
        }

        var hookedCount = 0
        for (subclassName in subclassNames) {
            val cls = XposedHelpers.findClassIfExists(subclassName, classLoader) ?: continue
            if (Modifier.isAbstract(cls.modifiers)) continue

            val concreteProvidesMethods = cls.declaredMethods.filter { method ->
                !Modifier.isStatic(method.modifiers) &&
                    !Modifier.isAbstract(method.modifiers) &&
                    !method.isSynthetic &&
                    !method.isBridge &&
                    method.parameterTypes.size == 1 &&
                    method.parameterTypes[0] == Any::class.java &&
                    method.returnType != Void.TYPE
            }

            for (method in concreteProvidesMethods) {
                runCatching {
                    XposedBridge.hookMethod(method, object : XC_MethodHook() {
                        override fun beforeHookedMethod(param: MethodHookParam) {
                            val provided = param.args[0]
                            if (provided != null && customProviderClass.isInstance(provided)) {
                                // 替换为 null -> Compose 自动启用内置 AndroidTextContextMenuToolbarProvider (ActionMode)
                                param.args[0] = null
                            }
                        }
                    })
                    hookedCount++
                }.onFailure {
                    XposedBridge.log("$TAG: failed to hook ${cls.name}.${method.name}: $it")
                }
            }
        }

        XposedBridge.log(
            "$TAG: hooked $hookedCount concrete provides() methods across $subclassNames to bypass ${customProviderClass.name}"
        )
    }

    private fun hookSelectionFilter(
        filterHelperClass: Class<*>,
        quoteKeyClass: Class<*>?,
        keepQuoteAction: Boolean,
    ) {
        // ndz.e(Object key, List annotations): Boolean?
        val targetMethod = filterHelperClass.declaredMethods.firstOrNull { method ->
            Modifier.isStatic(method.modifiers) &&
                !Modifier.isAbstract(method.modifiers) &&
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
                // 仅在原方法返回 null（非 Copy / CleanCopy 去重项）时介入
                if (param.result != null) return

                val key = param.args[0]
                if (!keepQuoteAction && quoteKeyClass != null && quoteKeyClass.isInstance(key)) {
                    param.result = java.lang.Boolean.FALSE
                } else {
                    param.result = java.lang.Boolean.TRUE
                }
            }
        })

        XposedBridge.log(
            "$TAG: hooked ${filterHelperClass.name}.${targetMethod.name} (keepQuote=$keepQuoteAction, quoteKey=${quoteKeyClass?.name})"
        )
    }
}
