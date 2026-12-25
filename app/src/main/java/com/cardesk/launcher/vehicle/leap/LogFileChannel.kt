package com.cardesk.launcher.vehicle.leap

import com.cardesk.launcher.core.log.LogTags
import com.cardesk.launcher.core.log.Logx
import java.io.File
import java.io.RandomAccessFile

/**
 * 零跑车机**日志文件**通道（第三百四十轮新增）。
 *
 * ## 为什么需要它
 *
 * 这台车机上 `logcat` 直读被 SELinux 挡住（普通 App 只能看见自己进程的日志），
 * 而 ADB 那条路每次开机都要用户点「允许 USB 调试」。车友那份 App 的做法证明了
 * 还有第三条路：**车机自带一个日志服务，把 logcat 持续写到 `/sdcard/leap_logcat/`**，
 * 普通 App 用存储权限就能读 —— 不需要 `READ_LOGS`，也不需要 ADB。
 *
 * 他的实现（反编译 `com.car.leaptool.service.f5`）是：
 * `listFiles()` → 按时间排序 → 对每个 `.bz2` 执行
 * `bzcat "$1" | grep -E 'C11SmartContrl: onMessage … eventId: 10103 …'`。
 * 也就是说**归档是 bzip2 压缩的**，`.log.bz2` 命名形如 `2026-12-11_091530.log.bz2`。
 *
 * ## 这里的取舍
 *
 * - **优先读未压缩的实时文件**：目录里如果有一个正在写的 `.log`（或任何非 `.bz2`
 *   的普通文件），就增量读它的尾部 —— 那是唯一能给出「秒级」信号的来源；
 * - 只有归档（`.bz2`）时，不引入第三方解压库，改调系统的 `bzcat`（需要 shell，
 *   没连 ADB 就用不了），并且**降频到 5 分钟一次** —— 归档本来也不是实时的；
 * - 目录不存在 / 没有存储权限 → 静默返回 null，让上层继续走别的通道。
 */
object LogFileChannel {

    /** 车机日志目录（与车友实现一致）。 */
    const val DIR = "/sdcard/leap_logcat"

    /** 每次增量读最多读多少字节（够覆盖几百行的车辆事件，又不至于把 IO 拖慢）。 */
    private const val READ_CHUNK = 512 * 1024

    /** 首轮从头读时最多回看多少字节（冷启动要尽快拿到状态，不用把 100MB 读完）。 */
    private const val FIRST_READ = 2 * 1024 * 1024

    /** 目录列表缓存多久（毫秒）。 */
    private const val SCAN_TTL_MS = 30_000L

    /** 归档（bz2）多久读一次（毫秒）。 */
    private const val ARCHIVE_INTERVAL_MS = 300_000L

    private var scannedAt = 0L
    private var liveFile: File? = null
    private var archiveFile: File? = null
    private var liveOffset = 0L
    private var archiveReadAt = 0L
    private var loggedDir = false

    /** 上一次读到内容的时间，给诊断用。 */
    @Volatile
    var lastDataAt = 0L
        private set

    /** 目录里到底有什么（诊断用一行字）。 */
    fun statusLine(): String {
        val dir = File(DIR)
        if (!runCatching { dir.isDirectory }.getOrDefault(false)) return "日志目录不可读"
        val live = liveFile?.name ?: "无"
        val arc = archiveFile?.name ?: "无"
        return "实时 $live（偏移 $liveOffset）· 归档 $arc"
    }

    /**
     * 读一次。
     *
     * @param allowArchive 是否允许走 `bzcat` 读归档（只有连上 shell 才有意义）
     * @return 新增的日志文本；没有任何可读来源时返回 null
     */
    fun readRecent(allowArchive: Boolean): String? = readBatch(allowArchive)?.text

    /** Cold/backlogged/archive data can be used as evidence only, not as a live control edge. */
    internal data class ReadBatch(val text: String, val liveContinuation: Boolean)

    @Synchronized
    internal fun readBatch(allowArchive: Boolean): ReadBatch? {
        refreshListing()
        val live = liveFile
        if (live != null) {
            val text = readIncremental(live)
            if (text != null) {
                lastDataAt = System.currentTimeMillis()
                return text
            }
        }
        if (!allowArchive) return null
        val arc = archiveFile ?: return null
        val now = System.currentTimeMillis()
        if (now - archiveReadAt < ARCHIVE_INTERVAL_MS) return null
        archiveReadAt = now
        // 归档是 bz2：交给系统的 bzcat 解，避免为了一个格式塞进一个解压库。
        val out = runCatching {
            LeapShell.run("bzcat \"${arc.absolutePath}\" | tail -n 2000", 20_000)
        }.getOrNull()
        if (out.isNullOrBlank()) return null
        lastDataAt = now
        Logx.i(LogTags.VEHICLE, "零跑日志归档已读", "file" to arc.name, "chars" to out.length)
        // Yearless archive rows cannot prove the year. Preserve legacy parsing
        // but prevent an archive from acquiring a current-year observation.
        return ReadBatch(out.lineSequence().joinToString("\n") {
            if (it.trimStart().getOrNull(2) == '-') "[archive] $it" else it
        }, liveContinuation = false)
    }

    /** 扫目录：选最新的实时文件与最新的归档。 */
    private fun refreshListing() {
        val now = System.currentTimeMillis()
        if (now - scannedAt < SCAN_TTL_MS && (liveFile != null || archiveFile != null)) return
        scannedAt = now
        val dir = File(DIR)
        val files = runCatching { dir.listFiles() }.getOrNull()
        if (files == null) {
            if (!loggedDir) {
                loggedDir = true
                Logx.w(
                    LogTags.VEHICLE, "零跑日志目录不可读（可能需要存储权限）",
                    "dir" to DIR,
                )
            }
            liveFile = null
            archiveFile = null
            return
        }
        loggedDir = false
        val sorted = files.filter { it.isFile && it.length() > 0 }
            .sortedByDescending { it.lastModified() }
        val newLive = sorted.firstOrNull { !it.name.endsWith(".bz2", true) }
        val newArchive = sorted.firstOrNull { it.name.endsWith(".bz2", true) }
        if (newLive?.absolutePath != liveFile?.absolutePath) {
            liveFile = newLive
            liveOffset = 0L
        }
        archiveFile = newArchive
        Logx.i(
            LogTags.VEHICLE, "零跑日志目录",
            "count" to sorted.size,
            "live" to (newLive?.name ?: "无"),
            "archive" to (newArchive?.name ?: "无"),
        )
    }

    /** 从上次偏移往后读；首次读只取尾部一段。返回新增文本（空串表示没有新内容）。 */
    private fun readIncremental(file: File): ReadBatch? {
        return try {
            RandomAccessFile(file, "r").use { raf ->
                val len = raf.length()
                val continuation = liveOffset > 0L && len >= liveOffset
                if (liveOffset <= 0L) {
                    liveOffset = (len - FIRST_READ).coerceAtLeast(0L)
                }
                // 文件被轮转/截断：重置到尾部
                if (len < liveOffset) {
                    liveOffset = 0L
                }
                if (len <= liveOffset) return ReadBatch("", continuation)
                val start = liveOffset
                val toRead = (len - start).coerceAtMost(READ_CHUNK.toLong()).toInt()
                raf.seek(start)
                val partial = start > 0 && run {
                    raf.seek(start - 1)
                    raf.read() != 10
                }
                val buf = ByteArray(toRead)
                val n = raf.read(buf)
                if (n <= 0) return ReadBatch("", continuation)
                val end = (n - 1 downTo 0).firstOrNull { buf[it].toInt() == 10 }?.plus(1)
                if (end == null) {
                    if (n == READ_CHUNK.toInt()) liveOffset = start + n
                    return ReadBatch("", false)
                }
                liveOffset = start + end
                // 丢掉第一行（可能从半行开始），避免正则被截断的行误导
                val text = String(buf, 0, end, Charsets.UTF_8)
                val cut = if (partial) text.indexOf('\n').let { if (it >= 0) it + 1 else 0 } else 0
                ReadBatch(text.substring(cut), continuation && start + n >= len)
            }
        } catch (t: Throwable) {
            Logx.w(LogTags.VEHICLE, "读零跑日志文件异常", t, "file" to file.name)
            null
        }
    }

    /** 重置（诊断/切数据源时用）。 */
    @Synchronized
    fun reset() {
        scannedAt = 0L
        liveFile = null
        archiveFile = null
        liveOffset = 0L
        archiveReadAt = 0L
    }
}
