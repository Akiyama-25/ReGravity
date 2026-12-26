package com.akari.agent.tweak.ui

import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.FontDownload
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.SelectAll
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LargeTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.akari.agent.tweak.BuildConfig
import com.akari.agent.tweak.prefs.ModuleStatus
import com.akari.agent.tweak.prefs.TweakConfig
import kotlinx.coroutines.CancellationException
import kotlin.math.roundToInt

private enum class Screen { Home, About }

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun TweakApp() {
    val context = LocalContext.current
    val prefs = remember { TweakConfig.getAppPrefs(context) }
    var config by remember { mutableStateOf(TweakConfig.loadFromApp(prefs)) }
    var currentScreen by remember { mutableStateOf(Screen.Home) }
    var backProgress by remember { mutableFloatStateOf(0f) }

    fun updateConfig(transform: (TweakConfig) -> TweakConfig) {
        val next = transform(config)
        config = next
        TweakConfig.saveToApp(prefs, next)
    }

    // 预见性返回手势（Predictive Back）：在子页侧滑时呈现平滑缩放与圆角过渡
    PredictiveBackHandler(enabled = currentScreen != Screen.Home) { progressFlow ->
        try {
            progressFlow.collect { event ->
                backProgress = event.progress
            }
            backProgress = 0f
            currentScreen = Screen.Home
        } catch (_: CancellationException) {
            backProgress = 0f
        }
    }

    Surface(
        modifier = Modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.surfaceContainerLowest,
    ) {
        AnimatedContent(
            targetState = currentScreen,
            transitionSpec = {
                (fadeIn() + scaleIn(initialScale = 0.96f)) togetherWith
                    (fadeOut() + scaleOut(targetScale = 0.96f))
            },
            label = "screen_transition",
        ) { screen ->
            when (screen) {
                Screen.Home -> HomeScreen(
                    config = config,
                    isActivated = ModuleStatus.isActivated(),
                    onUpdate = ::updateConfig,
                    onOpenAbout = { currentScreen = Screen.About },
                )

                Screen.About -> AboutScreen(
                    backProgress = backProgress,
                    onBack = { currentScreen = Screen.Home },
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun HomeScreen(
    config: TweakConfig,
    isActivated: Boolean,
    onUpdate: ((TweakConfig) -> TweakConfig) -> Unit,
    onOpenAbout: () -> Unit,
) {
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()

    Scaffold(
        modifier = Modifier
            .fillMaxSize()
            .nestedScroll(scrollBehavior.nestedScrollConnection),
        containerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            LargeTopAppBar(
                title = {
                    Text(
                        text = "Akari Agent Tweak",
                        fontWeight = FontWeight.SemiBold,
                    )
                },
                actions = {
                    IconButton(onClick = onOpenAbout) {
                        Icon(
                            imageVector = Icons.Rounded.Info,
                            contentDescription = "关于与 Hook 说明",
                        )
                    }
                },
                colors = TopAppBarDefaults.largeTopAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
                    scrolledContainerColor = MaterialTheme.colorScheme.surfaceContainer,
                ),
                scrollBehavior = scrollBehavior,
            )
        },
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(top = innerPadding.calculateTopPadding())
                .navigationBarsPadding(),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            item {
                StatusBannerCard(isActivated = isActivated)
            }

            item {
                SectionHeader(
                    icon = Icons.Rounded.Palette,
                    title = "Material 3 Expressive 视觉替换",
                )
                Spacer(Modifier.height(8.dp))
                ExpressiveGroupCard {
                    ToggleRow(
                        title = "启用官方 M3E 替换",
                        subtitle = "接管宿主 MaterialTheme 配色与动效体系（重启目标 App 生效）",
                        checked = config.enableM3E,
                        onCheckedChange = { v -> onUpdate { it.copy(enableM3E = v) } },
                    )
                    GroupDivider()
                    ToggleRow(
                        title = "系统 Monet 动态取色",
                        subtitle = "将宿主硬编码静态色表替换为 Android 14+ 48 色动态色板",
                        checked = config.enableMonetDynamicColor,
                        enabled = config.enableM3E,
                        onCheckedChange = { v -> onUpdate { it.copy(enableMonetDynamicColor = v) } },
                    )
                    GroupDivider()
                    ToggleRow(
                        title = "AMOLED 纯黑深色表面",
                        subtitle = "深色模式下将主背景与基础表面色设为 #000000",
                        checked = config.enableAmoledDark,
                        enabled = config.enableM3E && config.enableMonetDynamicColor,
                        onCheckedChange = { v -> onUpdate { it.copy(enableAmoledDark = v) } },
                    )
                    GroupDivider()
                    ToggleRow(
                        title = "Expressive 弹簧动效",
                        subtitle = "将 Standard 动效替换为官方 M3 Expressive 高弹性曲线",
                        checked = config.enableExpressiveMotion,
                        enabled = config.enableM3E,
                        onCheckedChange = { v -> onUpdate { it.copy(enableExpressiveMotion = v) } },
                    )
                }
            }

            item {
                SectionHeader(
                    icon = Icons.Rounded.FontDownload,
                    title = "全局系统字体",
                )
                Spacer(Modifier.height(8.dp))
                ExpressiveGroupCard {
                    ToggleRow(
                        title = "替换为系统默认字体",
                        subtitle = "跳过 Akari Sans 可下载字体，保留字号/行高/字重与代码块等宽字体",
                        checked = config.enableSystemFont,
                        onCheckedChange = { v -> onUpdate { it.copy(enableSystemFont = v) } },
                    )
                    GroupDivider()
                    ToggleRow(
                        title = "清除自带 OpenType 特性",
                        subtitle = "移除 ss02/calt/liga 覆写，避免部分系统字体标点异常",
                        checked = config.clearFontFeatureSettings,
                        enabled = config.enableSystemFont,
                        onCheckedChange = { v -> onUpdate { it.copy(clearFontFeatureSettings = v) } },
                    )
                    GroupDivider()
                    ToggleRow(
                        title = "兜底接管 XML 辅助页面",
                        subtitle = "拦截 Typeface.create 对 Akari-sans 的调用",
                        checked = config.hookLegacyTypeface,
                        enabled = config.enableSystemFont,
                        onCheckedChange = { v -> onUpdate { it.copy(hookLegacyTypeface = v) } },
                    )
                }
            }

            item {
                SectionHeader(
                    icon = Icons.Rounded.Bolt,
                    title = "通知链路优化（方案 A）",
                )
                Spacer(Modifier.height(8.dp))
                ExpressiveGroupCard {
                    ToggleRow(
                        title = "推送到达自动抢跑预热",
                        subtitle = "收到远程 Agent 通知瞬间提前唤醒 WebRTC Mesh 建连同步，点进 App 即出字",
                        checked = config.enableNotificationPrewarm,
                        onCheckedChange = { v -> onUpdate { it.copy(enableNotificationPrewarm = v) } },
                    )
                    GroupDivider()
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 18.dp, vertical = 14.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "预热窗口时长",
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            Text(
                                text = "${config.prewarmWindowSeconds} 秒",
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.primary,
                                fontWeight = FontWeight.Bold,
                            )
                        }
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = "超时未打开 App 将自动恢复挂起以节省电量",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Slider(
                            value = config.prewarmWindowSeconds.toFloat(),
                            onValueChange = { v ->
                                onUpdate { it.copy(prewarmWindowSeconds = v.roundToInt()) }
                            },
                            valueRange = 10f..45f,
                            steps = 6,
                            enabled = config.enableNotificationPrewarm,
                        )
                    }
                    GroupDivider()
                    ToggleRow(
                        title = "预热期间申请短时 WakeLock",
                        subtitle = "防止息屏瞬间 CPU 休眠导致 WebRTC 握手中断",
                        checked = config.acquirePrewarmWakeLock,
                        enabled = config.enableNotificationPrewarm,
                        onCheckedChange = { v -> onUpdate { it.copy(acquirePrewarmWakeLock = v) } },
                    )
                }
            }

            item {
                SectionHeader(
                    icon = Icons.Rounded.SelectAll,
                    title = "系统原生文本选择器",
                )
                Spacer(Modifier.height(8.dp))
                ExpressiveGroupCard {
                    ToggleRow(
                        title = "恢复系统悬浮 ActionMode",
                        subtitle = "解除 App 自有文本选择弹窗样式，恢复系统原生长按菜单",
                        checked = config.enableSystemTextSelection,
                        onCheckedChange = { v -> onUpdate { it.copy(enableSystemTextSelection = v) } },
                    )
                    GroupDivider()
                    ToggleRow(
                        title = "保留 Quote 并放行系统项",
                        subtitle = "恢复全选、翻译、分享及 PROCESS_TEXT，同时保留原版 Quote 与复制去重",
                        checked = config.keepQuoteAction,
                        enabled = config.enableSystemTextSelection,
                        onCheckedChange = { v -> onUpdate { it.copy(keepQuoteAction = v) } },
                    )
                }
            }

            item {
                Spacer(Modifier.height(12.dp))
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AboutScreen(
    backProgress: Float,
    onBack: () -> Unit,
) {
    // 跟随系统 Predictive Back 进度呈现平滑缩放与圆角预览
    val scale = 1f - (backProgress * 0.08f)
    val corner = (backProgress * 28f).dp

    Surface(
        modifier = Modifier
            .fillMaxSize()
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
                transformOrigin = TransformOrigin.Center
            },
        shape = RoundedCornerShape(corner),
        color = MaterialTheme.colorScheme.surfaceContainerLowest,
        tonalElevation = (backProgress * 4f).dp,
    ) {
        Scaffold(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
            contentWindowInsets = WindowInsets(0, 0, 0, 0),
            topBar = {
                TopAppBar(
                    title = { Text("关于与 Hook 架构") },
                    navigationIcon = {
                        IconButton(onClick = onBack) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                                contentDescription = "返回",
                            )
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
                    ),
                )
            },
        ) { innerPadding ->
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(top = innerPadding.calculateTopPadding())
                    .navigationBarsPadding(),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                item {
                    ExpressiveGroupCard {
                        InfoRow("模块版本", "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
                        GroupDivider()
                        InfoRow("目标作用域", "@TARGET_PACKAGE@")
                        GroupDivider()
                        InfoRow("混淆定位", "DexKit 2.0 动态锚点 + 按版本缓存")
                        GroupDivider()
                        InfoRow("UI 设计规范", "Material 3 Expressive + Edge-to-Edge + Predictive Back")
                    }
                }
                item {
                    Card(
                        shape = RoundedCornerShape(24.dp),
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.secondaryContainer,
                        ),
                    ) {
                        Column(modifier = Modifier.padding(18.dp)) {
                            Text(
                                text = "生效说明",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSecondaryContainer,
                            )
                            Spacer(Modifier.height(6.dp))
                            Text(
                                text = "1. 在 LSPosed 中勾选「Akari Agent」(com.akari.agent) 并启用本模块。\n" +
                                    "2. 建议在系统省电策略中将目标 App 设为「无限制」，确保通知到达时可顺利完成后台 WebRTC 预热。\n" +
                                    "3. 修改开关后，强行停止并重新打开目标 App 即可生效。",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSecondaryContainer,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun StatusBannerCard(isActivated: Boolean) {
    val containerColor = if (isActivated) {
        MaterialTheme.colorScheme.primaryContainer
    } else {
        MaterialTheme.colorScheme.errorContainer
    }
    val contentColor = if (isActivated) {
        MaterialTheme.colorScheme.onPrimaryContainer
    } else {
        MaterialTheme.colorScheme.onErrorContainer
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(28.dp),
        colors = CardDefaults.cardColors(containerColor = containerColor),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 18.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = if (isActivated) Icons.Rounded.CheckCircle else Icons.Rounded.Warning,
                contentDescription = null,
                tint = contentColor,
                modifier = Modifier.size(28.dp),
            )
            Spacer(Modifier.width(14.dp))
            Column {
                Text(
                    text = if (isActivated) "LSPosed 模块已激活" else "LSPosed 模块未激活",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = contentColor,
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = if (isActivated) {
                        "作用域：com.akari.agent · 配置已就绪"
                    } else {
                        "请在 LSPosed 管理器中启用本模块并勾选 com.akari.agent"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = contentColor.copy(alpha = 0.85f),
                )
            }
        }
    }
}

@Composable
private fun SectionHeader(icon: ImageVector, title: String) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.padding(horizontal = 6.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(18.dp),
        )
        Spacer(Modifier.width(8.dp))
        Text(
            text = title,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.primary,
        )
    }
}

@Composable
private fun ExpressiveGroupCard(content: @Composable () -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainer,
        ),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            content()
        }
    }
}

@Composable
private fun GroupDivider() {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 18.dp)
            .height(1.dp),
    ) {
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f),
        ) {}
    }
}

@Composable
private fun ToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    enabled: Boolean = true,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 18.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = if (enabled) 1f else 0.45f),
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = if (enabled) 1f else 0.45f),
            )
        }
        Spacer(Modifier.width(12.dp))
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            enabled = enabled,
        )
    }
}

@Composable
private fun InfoRow(label: String, value: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 18.dp, vertical = 14.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onSurface,
        )
        Spacer(Modifier.width(12.dp))
        Text(
            text = value,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
