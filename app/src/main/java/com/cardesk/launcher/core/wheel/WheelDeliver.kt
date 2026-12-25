package com.cardesk.launcher.core.wheel

import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.os.SystemClock
import android.view.KeyEvent
import com.cardesk.launcher.core.Prefs
import com.cardesk.launcher.core.log.LogTags
import com.cardesk.launcher.core.log.Logx
import com.cardesk.launcher.core.media.MusicController
import com.cardesk.launcher.core.media.MusicSessionTracker

/**
 * 方控按键的**三档投递**（P0 的执行端）。
 *
 * ## 为什么要三档
 *
 * 车机上「当前在放音乐的那个 App」不一定有可用的媒体会话：
 *
 * | 目标 | 会话（transportControls） | 点名广播 | 系统分发 |
 * |---|---|---|---|
 * | QQ 音乐车机 / 酷我 / 网易云车机 | 能用（网易云要定向 dispatch） | 能用 | 会打到别人身上 |
 * | 原车内置音源（U 盘 / 蓝牙 / FM） | 没有会话 | 不认 | 车机自己处理 |
 *
 * 所以按顺序试，第一档成就返回；三档是原版 `Engine` 的口径。
 *
 * ## 不流转名单
 *
 * 有些包**必须**让车机自己处理（原车多媒体、内置酷狗），
 * 命中名单就原样放行 —— 我们连 65535 都不补（补了会把它们也压掉）。
 *
 * ## 三档都失败时的表现
 *
 * 什么都不做，只记一条日志。**绝不去拉起播放器** —— 用户按一下方控发现
 * 音乐被莫名其妙拉起来，比没反应更糟（这是桌面第 332 轮的教训）。
 */
object WheelDeliver {

    /** 自动：会话 → 点名广播 → 系统分发。 */
    const val MODE_AUTO = 0

    /** 只用媒体会话。 */
    const val MODE_SESSION = 1

    /** 只发点名广播。 */
    const val MODE_BROADCAST = 2

    /** 只走系统分发。 */
    const val MODE_SYSTEM = 3

    /** 投递结果（设置页「最近按键」那行会带上它）。 */
    data class Result(val ok: Boolean, val path: String, val target: String)

    /** 解析「不流转名单」（逗号分隔包名）。 */
    fun bypassSet(prefs: Prefs): Set<String> =
        prefs.leapWheelBypass.split(',', '，')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .toSet()

    // The marker only declines local handling. It never grants permission.
    internal const val EXTRA_FORWARDED = "com.cardesk.launcher.extra.FORWARDED_MEDIA"

    private fun currentPackage(): String = MusicController.get().track?.pkg
        ?: runCatching { MusicSessionTracker.get().boundController()?.packageName }.getOrNull()
        ?: ""

    internal fun bypassed(bypass: Set<String>, target: String = currentPackage()): Boolean =
        target.isNotEmpty() && bypass.any { target == it || target.startsWith("$it.") }

    /**
     * 投递一次按键。
     *
     * @param act 语义（上一首 / 下一首 / 播放暂停）
     * @param mode [MODE_AUTO] 等四档
     * @param bypass 不流转名单（命中即返回 `放行`）
     */
    fun deliver(context: Context, act: WheelProtocol.Act, mode: Int, bypass: Set<String>): Result {
        val keyCode = WheelProtocol.keyCodeOf(act)
        if (keyCode == 0) return Result(false, "无按键", "")
        val tracker = MusicSessionTracker.get()
        val target = currentPackage()

        if (bypassed(bypass, target)) {
            Logx.i(LogTags.KEYS, "方控投递：命中不流转名单，放行", "act" to WheelProtocol.nameOf(act), "pkg" to target)
            return Result(false, "放行($target)", target)
        }

        // ① 会话
        if (mode == MODE_AUTO || mode == MODE_SESSION) {
            val hasSession = runCatching { tracker.boundController() != null }.getOrDefault(false)
            if (hasSession) {
                if (sendViaSession(act, target)) {
                    return Result(true, "会话", target)
                }
            } else if (mode == MODE_SESSION) {
                Logx.i(LogTags.KEYS, "方控投递：仅会话模式但没有会话", "act" to WheelProtocol.nameOf(act))
                return Result(false, "无会话", target)
            }
        }

        // ② 点名广播
        if (mode == MODE_AUTO || mode == MODE_BROADCAST) {
            if (sendViaBroadcast(context, keyCode, target)) {
                return Result(true, if (target.isEmpty()) "广播(全局)" else "广播($target)", target)
            }
        }

        // ③ 系统分发
        if (mode == MODE_AUTO || mode == MODE_SYSTEM) {
            if (sendViaSystem(context, keyCode)) {
                return Result(true, "系统分发", target)
            }
        }
        return Result(false, "都失败", target)
    }

    /** ① 走媒体会话。 */
    private fun sendViaSession(act: WheelProtocol.Act, target: String): Boolean = runCatching {
        when (act) {
            WheelProtocol.Act.NEXT -> MusicController.get().next()
            WheelProtocol.Act.PREV -> MusicController.get().previous()
            /* 播放 / 暂停必须走 tracker 的仲裁（它知道当前显示的是「正在放」还是「暂停」），
               自己无条件 transportControls.play/pause 会把状态翻反。 */
            WheelProtocol.Act.TOGGLE -> MusicSessionTracker.get().playPauseFromMediaKey("方控")
            else -> return false
        }
        Logx.i(LogTags.KEYS, "方控投递：会话", "act" to WheelProtocol.nameOf(act), "pkg" to target)
        true
    }.getOrElse {
        Logx.w(LogTags.KEYS, "方控投递：会话下发异常", it, "act" to WheelProtocol.nameOf(act))
        false
    }

    /**
     * ② 点名广播：先 `queryBroadcastReceivers` 确认真的有接收方，再连发 down + up。
     *
     * 原版这么做是因为「没有接收方的广播」在某些车机上会回退给系统默认播放器，
     * 于是按了方控反而把另一个 App 拉起来。
     */
    private fun sendViaBroadcast(context: Context, keyCode: Int, target: String): Boolean {
        val down = KeyEvent(KeyEvent.ACTION_DOWN, keyCode)
        val up = KeyEvent(down.downTime, down.eventTime + 16, KeyEvent.ACTION_UP, keyCode, 0)
        val base = Intent(Intent.ACTION_MEDIA_BUTTON).addFlags(Intent.FLAG_RECEIVER_FOREGROUND)
        if (target == context.packageName) return false
        if (target.isNotEmpty()) base.setPackage(target)
        else base.putExtra(EXTRA_FORWARDED, true)
        val probe = Intent(base).putExtra(Intent.EXTRA_KEY_EVENT, down)
        val receivers = runCatching { context.packageManager.queryBroadcastReceivers(probe, 0).size }
            .getOrDefault(0)
        if (receivers <= 0 && target.isNotEmpty()) {
            Logx.i(LogTags.KEYS, "方控投递：点名广播没有接收方", "pkg" to target)
            return false
        }
        return runCatching {
            context.sendOrderedBroadcast(Intent(base).putExtra(Intent.EXTRA_KEY_EVENT, down), null)
            // 少数 App 只消费 UP（网易云就是），两条都要发。
            context.sendOrderedBroadcast(Intent(base).putExtra(Intent.EXTRA_KEY_EVENT, up), null)
            Logx.i(
                LogTags.KEYS, "方控投递：点名广播",
                "pkg" to target.ifEmpty { "全局" }, "key" to keyCode, "receivers" to receivers,
            )
            true
        }.getOrElse {
            Logx.w(LogTags.KEYS, "方控投递：广播失败", it, "key" to keyCode)
            false
        }
    }

    /** ③ `AudioManager.dispatchMediaKeyEvent` 兜底。 */
    private fun sendViaSystem(context: Context, keyCode: Int): Boolean = runCatching {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val now = SystemClock.uptimeMillis()
        am.dispatchMediaKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0))
        am.dispatchMediaKeyEvent(KeyEvent(now, now + 16, KeyEvent.ACTION_UP, keyCode, 0))
        Logx.i(LogTags.KEYS, "方控投递：系统分发", "key" to keyCode)
        true
    }.getOrElse {
        Logx.w(LogTags.KEYS, "方控投递：系统分发失败", it, "key" to keyCode)
        false
    }
}
