package com.cardesk.launcher.ui

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.cardesk.launcher.core.log.LogTags
import com.cardesk.launcher.core.log.Logx
import com.cardesk.launcher.core.wheel.WheelProtocol
import com.cardesk.launcher.core.wheel.WheelRuntime

/**
 * 零跑方控广播的接收端（P0）。
 *
 * ## 为什么清单 + 动态各注册一份
 *
 * 与 `OemKeyReceiver` 同一个理由：Android 8 起隐式广播不再投递给后台应用的
 * **清单**接收器，而桌面在导航/音乐里时就是后台态。两条通路都注册，
 * 由 [WheelRuntime] 的 350ms 去重兜住重复。
 *
 * ## 为什么不像原版那样建一个前台服务
 *
 * 原版 `GuardService` 是**常驻前台服务**（带通知），它常驻是为了做 UI 与日志环。
 * 我们桌面本身就是常驻进程（HOME 应用），广播到达即证明进程活着 ⇒
 * [WheelRuntime.install] 幂等拉起即可，不需要第二条通知。
 */
class WheelReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context?, intent: Intent?) {
        if (context == null || intent == null) return
        val action = intent.action ?: return
        if (!WheelProtocol.isWheelAction(action)) return
        val app = context.applicationContext ?: context
        val handled = runCatching { WheelRuntime.onIntent(app, intent) }
            .onFailure { Logx.w(LogTags.KEYS, "方控接管：处理广播异常", it, "action" to action) }
            .getOrDefault(false)
        if (!handled || !isOrderedBroadcast) return
        // 车机这几条多半是普通广播 ⇒ abort 会抛，吞掉即可。
        runCatching { abortBroadcast() }
    }
}
