package com.akari.agent.tweak

import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.core.view.WindowCompat
import com.akari.agent.tweak.ui.TweakApp
import com.akari.agent.tweak.ui.theme.AkariTweakTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        // 完整沉浸全面屏 Edge-to-Edge：状态栏与导航栏全透明，图标深浅自动跟随系统
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT),
        )
        super.onCreate(savedInstanceState)

        WindowCompat.setDecorFitsSystemWindows(window, false)
        // 关闭系统导航栏对比度遮罩，彻底消除底部手势条灰底
        window.isNavigationBarContrastEnforced = false

        setContent {
            AkariTweakTheme {
                TweakApp()
            }
        }
    }
}
