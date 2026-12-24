package com.cardesk.launcher.core.media.leap

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.cardesk.launcher.core.Prefs
import com.cardesk.launcher.core.log.LogTags
import com.cardesk.launcher.core.log.Logx
import com.cardesk.launcher.core.media.MusicController
import com.cardesk.launcher.core.media.TrackInfo
import com.cardesk.launcher.core.media.LyricTimeline
import com.cardesk.launcher.vehicle.leap.LeapIo
import java.io.ByteArrayOutputStream
import java.util.concurrent.Executors

/**
 * 把第三方播放器的**歌名 / 歌手 / 封面**投到中控卡片与仪表（P1）。
 *
 * ## 它靠什么触发
 *
 * 挂在 [MusicController] 的监听上：曲目或播放态一变就推一次。
 * 推的动作在**后台单线程**里做（压缩封面是毫秒级到几十毫秒级，
 * 而 `Settings.Global` 的写入还可能落 ADB，绝不能占主线程）。
 *
 * ## 什么时候**不**推（让位）
 *
 * 原车自己那套音源（多媒体 / 内置酷狗）在放时，中控本来就会显示它自己的歌名。
 * 这时候再推会把「原车正在显示的那首」顶掉 —— 用户看到的是「歌名和声音对不上」。
 * 所以 [shouldYield] 命中就直接跳过，状态写「原车自管 · 已让位」。
 *
 * ## 槽位
 *
 * 见 [LeapFeedProtocol]：占一个**没装**的音源槽位（7 → 13 → 29）。
 * 推完还要把 `LAST_PLAY_MEDIA_TYPE` 写成这个槽位号，中控才会按这个槽位取信息；
 * 槽位 29（QQ 音乐）要在 400ms 后打回 65535，否则原车会以为 QQ 音乐在放而抢按键。
 */
object LeapFeed {

    private const val CLIENT_TAG = "leap-feed"

    /** 封面压到这个尺寸（原版 `COVER_HD_PX` = 1200，这里取 720 够中控 + 仪表用，省 CPU）。 */
    private const val COVER_PX = 720

    /** 封面字节上限（原版 `COVER_MAX_BYTES` = 0x5bcc）。 */
    private const val COVER_MAX_BYTES = 0x5bcc

    /** 推完多久把 QQ 音乐槽位打回 65535（原版 `relockLater` 400ms）。 */
    private const val RELOCK_DELAY_MS = 400L

    private val worker = Executors.newSingleThreadExecutor { r ->
        Thread(r, "leap-feed").apply { isDaemon = true }
    }

    private val main = Handler(Looper.getMainLooper())

    @Volatile
    private var app: Context? = null

    @Volatile
    private var listenerAttached = false

    @Volatile
    private var lastKey: String = ""

    @Volatile
    private var lastPushAt = 0L

    @Volatile
    private var lastSlot = 0

    /** 设置页「同步状态」的三段文字。 */
    @Volatile
    var lastTitle: String = ""
        private set

    @Volatile
    var lastResult: String = "未开始"
        private set

    @Volatile
    var lastCoverInfo: String = ""
        private set

    /** 幂等安装。 */
    fun install(context: Context) {
        val ctx = context.applicationContext ?: context
        app = ctx
        runCatching { MusicController.get().retain(ctx, CLIENT_TAG) }
            .onFailure { Logx.w(LogTags.MEDIA, "歌名同步：媒体总控启动失败", it) }
        if (listenerAttached) return
        synchronized(this) {
            if (listenerAttached) return
            MusicController.get().addListener(object : MusicController.Listener {
                override fun onMediaChanged(track: TrackInfo?) {
                    onTrack(track)
                }

                override fun onLyricChanged(timeline: LyricTimeline?, index: Int, wipe: Float) = Unit
            })
            listenerAttached = true
            Logx.i(LogTags.MEDIA, "歌名同步：监听已挂上")
        }
    }

    /** 曲目变化。 */
    private fun onTrack(track: TrackInfo?) {
        val ctx = app ?: return
        val prefs = Prefs(ctx)
        if (!prefs.leapFeedOn) return
        if (track == null) return
        val key = track.pkg + "|" + track.title + "|" + track.playing
        if (key == lastKey) return
        lastKey = key
        if (shouldYield(prefs, track)) {
            lastTitle = track.title
            lastResult = "原车自管 · 已让位（${track.pkg}）"
            Logx.i(LogTags.MEDIA, "歌名同步：让位", "pkg" to track.pkg, "title" to track.title)
            return
        }
        worker.execute { push(ctx, prefs, track) }
    }

    /** 让位判定：原车自己的音源在放就交给它。 */
    private fun shouldYield(prefs: Prefs, track: TrackInfo): Boolean {
        if (!prefs.leapFeedYield) return false
        val pkg = track.pkg
        if (pkg == LeapFeedProtocol.PKG_STOCK || pkg == LeapFeedProtocol.PKG_STOCK_KUGOU) return true
        // 自己推自己（有些播放器把我们的 info 又转回来）也没意义。
        return pkg == app?.packageName
    }

    /** 真正推一次（后台线程）。 */
    private fun push(context: Context, prefs: Prefs, track: TrackInfo) {
        if (track.title.isBlank()) return
        val installed = { pkg: String ->
            runCatching {
                context.packageManager.getPackageInfo(pkg, 0) != null
            }.getOrDefault(false)
        }
        val slot = LeapFeedProtocol.pickSlot(installed, prefs.leapFeedSlot)
        lastSlot = slot
        val cover = encodeCover(track.artwork)
        val state = if (track.playing) 3 else 2
        val info = LeapFeedProtocol.buildInfo(
            slot = slot,
            state = state,
            title = track.title,
            artist = track.artist,
            album = track.album,
            durationMs = track.durationMs,
            coverBytes = cover?.size ?: 0,
        )
        // ① 中控取信息的主通道（原版发两条：一条点名，一条隐式）
        val transfer = Intent(LeapFeedProtocol.A_IN)
            .putExtra("info", info)
            .addFlags(Intent.FLAG_RECEIVER_FOREGROUND)
        if (cover != null) transfer.putExtra("bitmap", cover)
        runCatching { context.sendBroadcast(transfer) }
        runCatching { context.sendBroadcast(Intent(transfer).setPackage(LeapFeedProtocol.PKG_HMI)) }
        // ② 桌面启动器 / 另一套 HMI 认 content
        runCatching {
            context.sendBroadcast(
                Intent(LeapFeedProtocol.A_HMI).putExtra("content", info)
                    .addFlags(Intent.FLAG_RECEIVER_FOREGROUND),
            )
        }
        runCatching {
            context.sendBroadcast(
                Intent(LeapFeedProtocol.A_LAUNCHER).putExtra("content", info)
                    .addFlags(Intent.FLAG_RECEIVER_FOREGROUND),
            )
        }
        // ③ 占槽位
        LeapIo.putGlobal("LAST_PLAY_MEDIA_TYPE", slot)
        if (!LeapFeedProtocol.keepsControl(slot)) {
            main.postDelayed({
                if (Prefs(context).leapFeedOn) LeapIo.putGlobal("LAST_PLAY_MEDIA_TYPE", 0xffff)
            }, RELOCK_DELAY_MS)
        }
        lastPushAt = SystemClock.uptimeMillis()
        lastTitle = track.title
        lastCoverInfo = when {
            cover == null -> "无封面"
            track.artwork != null -> "会话封面 ${cover.size / 1024} KB"
            else -> "无封面"
        }
        lastResult = "已投递 · ${LeapFeedProtocol.slotName(slot)} 槽位 " +
            (if (track.playing) "（播放中）" else "（暂停）")
        Logx.i(
            LogTags.MEDIA, "歌名同步：已投递",
            "pkg" to track.pkg, "title" to track.title, "slot" to slot,
            "cover" to (cover?.size ?: 0), "state" to state,
        )
    }

    /** 封面压成 JPEG（超上限就降质量，再不行降尺寸）。 */
    private fun encodeCover(src: Bitmap?): ByteArray? {
        if (src == null) return null
        var bitmap: Bitmap = src
        val side = minOf(src.width, src.height)
        if (side > COVER_PX) {
            val scale = COVER_PX.toFloat() / side
            bitmap = runCatching {
                Bitmap.createScaledBitmap(
                    src,
                    (src.width * scale).toInt().coerceAtLeast(1),
                    (src.height * scale).toInt().coerceAtLeast(1),
                    true,
                )
            }.getOrDefault(src)
        }
        for (quality in intArrayOf(86, 76, 66, 56)) {
            val out = ByteArrayOutputStream()
            runCatching { bitmap.compress(Bitmap.CompressFormat.JPEG, quality, out) }
            val bytes = out.toByteArray()
            if (bytes.isNotEmpty() && bytes.size <= COVER_MAX_BYTES) return bytes
        }
        return null
    }

    /** 设置页「立即同步一次」。 */
    fun pushNow(context: Context): String {
        val ctx = context.applicationContext ?: context
        val prefs = Prefs(ctx)
        if (!prefs.leapFeedOn) return "开关未开"
        install(ctx)
        val track = MusicController.get().track ?: return "当前没有歌曲"
        lastKey = ""
        onTrack(track)
        return "已请求 · ${track.title}"
    }

    /** 状态一行（系统诊断 / 设置页）。 */
    fun statusLine(context: Context): String {
        val prefs = Prefs(context)
        if (!prefs.leapFeedOn) return "未开启"
        if (lastPushAt == 0L) return "等待播放"
        return lastTitle.ifEmpty { "—" } + " · " + lastResult
    }

    fun reset() {
        lastKey = ""
        lastPushAt = 0L
        lastTitle = ""
        lastResult = "未开始"
        lastCoverInfo = ""
    }
}
