# ReGravity

面向 Antigravity Android 客户端（`com.google.android.apps.antigravity`，versionName 2026.12.18.1048586977）的 LSPosed 模块，提供四项增强：

1. **Material 3 Expressive 视觉替换** —— 通过 DexKit 定位 `MaterialTheme` 聚合容器与 48 色 `ColorScheme`，把硬编码色表换成 Android 14+ 系统 Monet 动态取色（支持浅色 / 深色 / 可选 AMOLED 纯黑表面），并把 `MotionScheme` 换成官方 M3 Expressive 弹簧参数。
2. **全局系统字体替换** —— 拦截字体工厂返回的 `FontFamily`，直接回落 `FontFamily.Default`，保留字号 / 行高 / 字重与等宽代码字体。
3. **通知链路优化** —— 捕获前后台追踪器与推送通知定制器，后台收到推送瞬间临时置前台状态，提前完成 WebRTC Mesh 握手与远端输出同步。
4. **系统原生文本选择器（保留 Quote）** —— 解除 App 自有的文本弹窗 Provider，回归原生 ActionMode，并放开菜单项过滤。

## 仓库结构

```
app/                           模块本体（Kotlin + Jetpack Compose 配置界面）
gradle/libs.versions.toml      版本目录（AGP 8.7.3 / Kotlin 2.1.10 / DexKit 2.0.2 / Xposed API 82）
tools/placeholder-map.txt      目标标识占位符映射
tools/apply_placeholders.py    占位符展开脚本（带 --check）
docs/BUILD_ISSUES.md           当前已知的构建与运行期问题记录
.github/workflows/build.yml    构建工作流
```

## 占位符机制

源码里不直接写目标应用的标识，而是用令牌表示，构建前统一展开：

| 令牌 | 展开值 |
| --- | --- |
| `@TARGET_PACKAGE@` | `com.google.android.apps.antigravity` |
| `@TARGET_PACKAGE_SLASH@` | `com/google/android/apps/antigravity` |
| `@TARGET_MAIN_ACTIVITY@` | `com.google.android.apps.antigravity.mobile.MobileMainActivity` |
| `@TARGET_PUSH_CUSTOMIZER@` | `com/google/android/apps/antigravity/mobile/notifications/actions/PushNotificationCustomizer` |
| `@TARGET_FONT_FAMILY@` | `google-sans` |
| `@TARGET_FONT_FAMILY_DISPLAY@` | `Google Sans` |

映射以 `tools/placeholder-map.txt` 为唯一来源；`LEGACY_*` 键用于还原逆向副本里的脱敏占位符（源码中若出现则一并展开）。

```bash
python3 tools/apply_placeholders.py            # 就地展开
python3 tools/apply_placeholders.py --check    # 展开并检查是否仍有残留，有则以非 0 退出
python3 tools/apply_placeholders.py --dry-run  # 只统计
```

## 构建

GitHub Actions（`.github/workflows/build.yml`）：push / PR / 手动触发，自动安装 Android SDK 36、展开占位符、`gradle :app:assembleDebug`，APK 作为 Artifacts（`ReGravity-debug`）上传。

本地构建要求：JDK 17、Android SDK platform 36 与 build-tools 36.0.0、Gradle 8.11.1，构建前先跑一次占位符展开。

## 已知问题

见 [docs/BUILD_ISSUES.md](docs/BUILD_ISSUES.md)：

- 当前 `:app:compileDebugKotlin` 有 4 处 DexKit API 报错（代码按新版 DexKit DSL 写，而依赖钉在 2.0.2）。
- 运行期 `SystemTextSelectionHook` 对抽象方法 `defpackage.dpk.b(Object)` 调用 `XposedBridge.hookMethod` 会抛异常，且 `installEarlyHooks` 未捕获，会连带中断后续 hook 的安装。

## 使用

1. 安装构建出的 APK，在 LSPosed 管理器中启用 **ReGravity**，勾选作用域 `com.google.android.apps.antigravity`。
2. 建议把目标应用加入系统省电白名单，保证后台收到推送时可顺利完成预热。
3. 修改模块设置后，强停并重启目标应用生效。