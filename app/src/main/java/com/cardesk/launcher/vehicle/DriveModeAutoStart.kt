package com.cardesk.launcher.vehicle

import android.content.Context

/**
 * 独立桌面不执行后台自动驾驶模式切换。
 * 旧版配置原样保留；启动广播和桌面启动入口继续兼容但没有副作用。
 * 驾驶模式只能在前台明确确认后进入既有手动流程。
 */
object DriveModeAutoStart {
    // 兼容其他模块的既有等待常量，不再由本执行入口使用。
    const val WAIT_TIMEOUT_MS = 30_000L
    const val WAIT_POLL_MS = 500L

    @Suppress("UNUSED_PARAMETER")
    fun apply(context: Context, trigger: String) = Unit
}
