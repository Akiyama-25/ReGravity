package com.akari.agent.tweak.prefs

import android.annotation.SuppressLint
import android.content.Context

object ModuleStatus {
    /**
     * HookEntry 在自注入场景下会 Hook 此方法返回 true；
     * 在标准 LSPosed 中仅勾选目标宿主而不勾选模块自身时，本方法保持 false，
     * 此时通过 isActivated(context) 结合 MODE_WORLD_READABLE 检测准确判断模块是否已激活。
     */
    fun isActivated(): Boolean = false

    @Suppress("DEPRECATION")
    @SuppressLint("WorldReadableFiles")
    fun isActivated(context: Context): Boolean {
        if (isActivated()) return true
        return try {
            context.getSharedPreferences(TweakConfig.PREFS_NAME, Context.MODE_WORLD_READABLE)
            true
        } catch (_: SecurityException) {
            false
        }
    }
}
