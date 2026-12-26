# 构建问题记录（AkariAgentTweak / ReGravity）

记录时间：2026-12-26
目标 APK：com.google.android.apps.antigravity，versionName 2026.12.18.1048586977（versionCode 1000000144）
模块源码来源：AkariAgentTweak-src.zip（脱敏 Akari 版本）

## 1. 环境与复现

- 机器：InstaBox 沙盒 runami（4 vCPU / 8 GB / Debian / OpenJDK 21.0.12）
- Gradle 8.11.1（`setup-gradle` 同版本），AGP 8.7.3，Kotlin 2.1.10，compileSdk 36，minSdk 34，targetSdk 36
- Android SDK：`platforms/android-36` + `build-tools;36.0.0`
- 命令：`gradle :app:assembleDebug --no-daemon --console=plain --stacktrace`
- 结果：**BUILD FAILED in 1m 52s**，29 个 task 执行完毕，卡在 `:app:compileDebugKotlin`

## 2. 编译错误（源码问题，当前阻塞）

4 处未解析引用，全部在 `app/src/main/java/com/akari/agent/tweak/xposed/DexKitResolver.kt`：

| 行:列 | 报错 | 现写法 | DexKit 2.0.2 实际对应 |
| --- | --- | --- | --- |
| 86:21 | Unresolved reference 'usingEqNumbers' | `usingEqNumbers(700L)` | `usingNumbers(700)`（MethodMatcher.usingNumbers） |
| 134:29 | Unresolved reference 'usingTypes' | `methods { add { usingTypes(name) } }` | MethodMatcher 无 `usingTypes`，只有 `paramTypes` / `returnType` / `invokeMethods` 等 |
| 138:32 | Unresolved reference 'interfaceNames' | `it.interfaceNames.size == 1` | ClassData 无该属性，用 `it.interfaces`（ClassDataList）或 `it.interfaceCount` |
| 141:51 | Unresolved reference 'interfaceNames' | `platformProvider?.interfaceNames?.firstOrNull()` | 同上，`it.interfaces.firstOrNull()?.name` |

根因：DexKitResolver 按新版 DexKit 的 DSL 写（`findClass { matcher { ... } }` 配 `usingEqNumbers` / `usingTypes` / `interfaceNames`），而 `gradle/libs.versions.toml` 里 `org.luckypray:dexkit` 钉的是 **2.0.2**。
两条修法：把这几处改成 2.0.2 的 API；或把 dexkit 升到实际支持这些 API 的版本（升版需要重新验证 `findClass {}`、`methods { add { name = ... } }` 等写法）。

其余文件全部编译通过（HookEntry、四个 hook、TweakApp、TweakConfig、MainActivity、TweakTheme），只差这 4 行。

## 3. 运行期阻断（源码问题，根因是目标被混淆）

`SystemTextSelectionHook` 要 hook 的 `defpackage.dpk.b(Object)` 是**抽象方法**（`provides()` 留在抽象基类 `dpk` 上，具体实现是 `dtm.b`）。LSPosed 的 `XposedBridge.hookMethod` 遇到抽象方法会直接抛：

```
IllegalArgumentException: Cannot hook abstract methods: public abstract drz dpk.b(java.lang.Object)
```

而 `HookEntry.installEarlyHooks()` 没有 try/catch，异常会把 `handleLoadPackage` 整个打断，后面的
`XposedHelpers.findAndHookMethod(Application, "onCreate", ...)` 根本不会执行 →
`M3ExpressiveHook` 与 `NotificationPrewarmHook` 永远装不上。

表现：LSPosed 里显示已激活，作用域也对，但界面毫无变化，日志里只有一条 IllegalArgumentException。

修法（择一或并用）：
- 改为 hook 具体实现的 `b(Object)`（`defpackage.dtm`）或 hook `CompositionLocalProvider` 的调用点；
- `installEarlyHooks` / `installRuntimeHooks` 外层包 `runCatching`，单个 hook 失败不拖垮其它 hook。

## 4. 目标标识不一致（已由占位符机制在 CI 解决）

模块源码里写的是脱敏树的命名，与真实目标不一致，共 6 处：

| 位置 | 原值 | 应为 |
| --- | --- | --- |
| `HookEntry.kt` TARGET_PACKAGE | `com.akari.agent` | `com.google.android.apps.antigravity` |
| `res/values/arrays.xml` xposed_scope | `com.akari.agent` | 同上 |
| `M3ExpressiveHook.kt` MAIN_ACTIVITY | `com.akari.agent.mobile.MobileMainActivity` | `com.google.android.apps.antigravity.mobile.MobileMainActivity` |
| `DexKitResolver.kt` 字体串 | `Akari-sans` | `google-sans` |
| `DexKitResolver.kt` PushNotificationCustomizer 路径 | `com/akari/agent/mobile/notifications/actions/PushNotificationCustomizer` | `com/google/android/apps/antigravity/...` |
| `SystemFontHook.kt` legacy Typeface 过滤 | `Akari-sans` | `google-sans`（另保留 `Google Sans`） |

现状：这些字面量已替换为 `@TARGET_*@` 令牌，构建前由 `tools/apply_placeholders.py` 按 `tools/placeholder-map.txt` 展开；`--check` 会在有残留时让 CI 直接失败。

## 5. 已核对：其余锚点对真实目标成立

- 混淆类名一致（脱敏只改字符串，不动 defpackage 名）：
  `dac`（MaterialTheme Values，`Values(colorScheme=`）、`cyj`（48-long ColorScheme，`ColorScheme(primary=`）、`dgr`（Typography，`Typography(displayLarge=`）、`dcp`（Shapes，`Shapes(extraSmall=`）、`jwl`（`AgyExtendedColors(success=`）、`fee`（FontFamily，`FontFamily.SansSerif`）、`jwp`（字体工厂，google-sans + ss02）、`lnf`（PushNotificationCustomizer）、`ndz`（`agy_pill_icon_decoration`）、`dpk`（CompositionLocal）、`kcz`（ActivityLifecycleCallbacks + 700ms + 两个 StateFlow 字段）
- `dax`（MotionScheme）方法序号与标准实现 `daw` 一致：
  `a` = defaultEffects(1.0, 1600)、`b` = defaultSpatial(0.9, 700)、`c` = fastEffects(1.0, 3800)、`d` = fastSpatial(0.9, 1400)、`e` = slowEffects(1.0, 800)、`f` = slowSpatial(0.9, 300)
- `cyj` 48 个参数顺序按 `toString` 核对：… outline, outlineVariant, scrim, surfaceBright, surfaceDim, surfaceContainer, surfaceContainerHigh, surfaceContainerHighest, surfaceContainerLow, surfaceContainerLowest, primaryFixed …（模块的浅色 / 深色数组顺序与之一致）
- 版本绑定：defpackage 名每版都会变，本模块只对 2026.12.18.1048586977（versionCode 1000000144）成立；升版后需要重新按同样方法核对，DexKit 的结构匹配能吸收一部分变化。

## 6. 原始日志片段

```
> Task :app:compileDebugKotlin FAILED
e: file:///.../xposed/DexKitResolver.kt:86:21 Unresolved reference 'usingEqNumbers'.
e: file:///.../xposed/DexKitResolver.kt:134:29 Unresolved reference 'usingTypes'.
e: file:///.../xposed/DexKitResolver.kt:138:32 Unresolved reference 'interfaceNames'.
e: file:///.../xposed/DexKitResolver.kt:141:51 Unresolved reference 'interfaceNames'.

FAILURE: Build failed with an exception.
* What went wrong:
Execution failed for task ':app:compileDebugKotlin'.

BUILD FAILED in 1m 52s
29 actionable tasks: 29 executed
```