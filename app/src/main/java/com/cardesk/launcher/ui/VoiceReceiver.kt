package com.cardesk.launcher.ui

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.cardesk.launcher.core.log.LogTags
import com.cardesk.launcher.core.log.Logx
import com.cardesk.launcher.core.voice.VoiceProtocol
import com.cardesk.launcher.core.voice.VoiceRuntime

/**
 * 零听语音结果的接收端（P2）。
 *
 * 这五条 action 都是**隐式广播**，所以清单 + 动态各注册一份
 * （理由与 `OemKeyReceiver` / `WheelReceiver` 一样）。重复由
 * [VoiceRuntime] 的「同文 2.5 秒去重」兜住。
 *
 * ## 为什么不吃掉广播
 *
 * 原车语音助手同样要这些结果（它自己要显示「好的，正在为您导航」）。
 * 我们只是**旁听**，从不 `abortBroadcast()` —— 这也是原版的做法。
 */
class VoiceReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context?, intent: Intent?) {
        if (context == null || intent == null) return
        val action = intent.action ?: return
        if (!VoiceProtocol.ACTIONS.contains(action)) return
        val app = context.applicationContext ?: context
        runCatching { VoiceRuntime.onIntent(app, intent) }
            .onFailure { Logx.w(LogTags.KEYS, "语音流转：处理广播异常", it, "action" to action) }
    }
}
