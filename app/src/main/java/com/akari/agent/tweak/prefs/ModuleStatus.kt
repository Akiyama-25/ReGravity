package com.akari.agent.tweak.prefs

object ModuleStatus {
    // HookEntry 会在模块自身进程里 Hook 此方法返回 true
    fun isActivated(): Boolean = false
}
