package com.cardesk.launcher.core.wheel

import android.content.Context
import com.cardesk.launcher.core.Prefs
import com.cardesk.launcher.core.a11y.LeapA11y
import com.cardesk.launcher.core.lock.LockSound
import com.cardesk.launcher.core.log.LogTags
import com.cardesk.launcher.core.log.Logx
import com.cardesk.launcher.core.media.leap.LeapFeed
import com.cardesk.launcher.core.voice.LeapAssist
import com.cardesk.launcher.core.voice.LeapWake
import com.cardesk.launcher.core.voice.VoiceRuntime

/**
 * 接管功能（P0～P4）的**统一入口**。
 *
 * ## 为什么要一个 Hub
 *
 * 这些能力每一块都要「按开关启停」，而开关散在设置页四个地方。
 * 与其让每页各记一套「谁启动过谁」，不如把入口收在一个幂等函数里：
 *
 * - 桌面启动（MainActivity）、开机广播、任何一条方控/语音广播到达时都调一次；
 * - 每块内部自己判断开关，重复调用没有副作用。
 *
 * ## 哪块常驻、哪块按需
 *
 * | 块 | 形态 |
 * |---|---|
 * | 方控接管 | 广播驱动（清单注册），只在收到按键时才干活 |
 * | 歌名同步 | 媒体监听驱动（曲目变了才推） |
 * | 语音流转 | 广播驱动 + 一个轮询 logcat 的线程（可关） |
 * | 锁车音效 | 一个 1.5 秒轮询线程（只在开关打开时存在） |
 * | 语音助手 / 唤醒词 | 按需绑定，用完就断 |
 */
object TakeoverHub {

    @Volatile
    private var installed = false

    /** 幂等安装：把「开关已打开」的模块拉起来。 */
    fun install(context: Context) {
        val app = context.applicationContext ?: context
        val prefs = Prefs(app)
        WheelMediaType.install(app)
        if (prefs.leapWheelOn) {
            WheelRuntime.install(app)
            WheelMediaType.enable(app)
        }
        if (prefs.leapFeedOn) LeapFeed.install(app)
        if (prefs.leapVoiceOn) VoiceRuntime.install(app)
        LockSound.install(app)
        if (prefs.leapAssistOn) {
            runCatching { LeapWake.sync(app) }
                .onFailure { Logx.w(LogTags.KEYS, "接管：唤醒词注册失败", it) }
        }
        if (!installed) {
            installed = true
            Logx.i(
                LogTags.KEYS, "接管：已安装",
                "wheel" to prefs.leapWheelOn,
                "feed" to prefs.leapFeedOn,
                "voice" to prefs.leapVoiceOn,
                "lock" to prefs.leapLockSoundOn,
                "assist" to prefs.leapAssistOn,
                "a11y" to LeapA11y.enabled(app),
            )
        }
    }

    /** 某项开关变化后调用（设置页每一行都会调）。 */
    fun sync(context: Context) {
        val app = context.applicationContext ?: context
        val prefs = Prefs(app)
        if (prefs.leapWheelOn) {
            WheelRuntime.install(app)
            WheelMediaType.enable(app)
        } else {
            WheelMediaType.disable(app)
        }
        if (prefs.leapFeedOn) LeapFeed.install(app)
        if (prefs.leapVoiceOn) VoiceRuntime.install(app) else VoiceRuntime.syncLog()
        LockSound.sync(app)
    }

    /** 语音助手开关变化。 */
    fun syncAssist(context: Context) {
        val app = context.applicationContext ?: context
        val prefs = Prefs(app)
        if (prefs.leapAssistOn) {
            runCatching { LeapWake.sync(app) }
        } else {
            runCatching { LeapWake.stop(app) }
            runCatching { LeapAssist.release(app) }
        }
    }
}
