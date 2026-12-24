package com.cardesk.launcher.core

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import com.cardesk.launcher.core.log.LogTags
import com.cardesk.launcher.core.log.Logx
import java.io.File
import java.io.FileOutputStream
import java.util.Locale
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * 自定义壁纸 —— **日间 12 张 + 夜间 12 张，两套独立图集**（2.0.22）。
 *
 * ## 为什么又改一次
 *
 * 2.0.19 做成了「12 组、每组一个日图槽 + 一个夜图槽」，双指切的是**组号**。
 * 用户实测后的原话是：
 *
 * > 白天允许 12 张，夜间允许 12 张，不要分组放一起，和最初一样，
 * > 白天是一张、晚上是另一张，只不过现在放开到 12 张。
 *
 * 也就是说两套图集**各管各的**：白天翻白天那 12 张，夜里翻夜里那 12 张，
 * 两者之间没有「第 3 组」这种绑定关系。
 *
 * ## 落盘结构
 *
 * ```
 * files/custom_wallpaper/
 *   wallpaper_00.jpg … wallpaper_11.jpg     ← 日间图集（各自独立编号）
 *   wallpaper_00_n.jpg … wallpaper_11_n.jpg ← 夜间图集（各自独立编号）
 * ```
 *
 * 两套都**连续编号**：`dayCount()` / `nightCount()` 从 0 数到第一个空洞为止，
 * 删除中间一张时后面的依次前移，所以永远不会有洞。
 *
 * ## 夜间图集为空时
 *
 * 夜间仍然显示**日间**对应位置那张 + 一层压暗 scrim（老行为，见
 * [usesDedicatedNight]）。这样只配了白天照片的用户，晚上也不至于看到默认壁纸。
 *
 * ## 内存
 *
 * 运行时只缓存**当前这一张**（24 张全解约 200 MB），缓存键是**文件路径**，
 * 所以日/夜、索引怎么切都不会拿到错的那张。
 *
 * ## 老数据
 *
 * - 更早的 `wallpaper.jpg` / `wallpaper_night.jpg` → 并入两套图集的第 0 张；
 * - 2.0.19 的「分组」文件命名与新结构**完全兼容**：
 *   `wallpaper_00.jpg` 本来就是日间第 0 张，`wallpaper_00_n.jpg` 本来就是夜间第 0 张，
 *   不需要搬文件；只有「日间缺号、夜间有孤图」这种极端情况会被 [ensureMigrated] 压缩补齐。
 */
object CustomWallpaper {

    const val TARGET_W = 1920
    const val TARGET_H = 1080

    /** **每套**图集的上限：日间 12 张、夜间 12 张。 */
    const val MAX = 12

    private const val DIR = "custom_wallpaper"
    private const val PREFIX = "wallpaper_"
    private const val SUFFIX = ".jpg"
    private const val NIGHT_SUFFIX = "_n.jpg"
    private const val LEGACY_DAY = "wallpaper.jpg"
    private const val LEGACY_NIGHT = "wallpaper_night.jpg"
    private const val QUALITY = 88

    /** 日间图集当前显示第几张。 */
    private const val KEY_DAY_INDEX = "custom_wallpaper_index"

    /** 夜间图集当前显示第几张（2.0.22 新增，与日间互不影响）。 */
    private const val KEY_NIGHT_INDEX = "custom_wallpaper_index_night"

    private const val SP_NAME = "cardesk"

    /** 缓存键：解出来的这张位图对应的**文件绝对路径**（null = 没有缓存）。 */
    @Volatile
    private var cachedPath: String? = null

    /** 缓存对应的是不是夜间图（只用于诊断）。 */
    @Volatile
    private var cachedNight = false

    @Volatile
    private var cached: Bitmap? = null

    /** 旧文件压缩是否做过（进程内一次就够）。 */
    @Volatile
    private var migrated = false

    /** 最近一次导入落在第几号（-1 = 没导入 / 已满）；给 UI 切过去用。 */
    @Volatile
    var lastImportedIndex: Int = -1
        private set

    /** 最近一次导入的是不是夜间图集。 */
    @Volatile
    var lastImportedNight: Boolean = false
        private set

    // ------------------------------------------------------------------ 文件

    fun dir(context: Context): File = File(context.filesDir, DIR)

    /** 日间图集第 [index] 张（不保证存在）。 */
    fun dayFileAt(context: Context, index: Int): File =
        File(dir(context), String.format(Locale.US, "%s%02d%s", PREFIX, index, SUFFIX))

    /** 夜间图集第 [index] 张（不保证存在）。 */
    fun nightFileAt(context: Context, index: Int): File =
        File(dir(context), String.format(Locale.US, "%s%02d%s", PREFIX, index, NIGHT_SUFFIX))

    /** 按模式取第 [index] 张文件。 */
    fun fileAt(context: Context, index: Int, night: Boolean): File =
        if (night) nightFileAt(context, index) else dayFileAt(context, index)

    private fun alive(f: File): Boolean = f.isFile && f.length() > 0L

    fun hasDayAt(context: Context, index: Int): Boolean = alive(dayFileAt(context, index))

    fun hasNightAt(context: Context, index: Int): Boolean = alive(nightFileAt(context, index))

    /**
     * 把老文件并进两套图集，并把断号压缩成连续（幂等，进程内一次）。
     *
     * 1. `wallpaper.jpg` → 日间第 0 张；`wallpaper_night.jpg` → 夜间第 0 张；
     * 2. 日间 / 夜间各自按编号升序**前移补洞**（删除过的洞、2.0.19 分组留下的孤图）。
     */
    @Synchronized
    fun ensureMigrated(context: Context) {
        if (migrated) return
        migrated = true
        runCatching {
            val d = dir(context)
            d.mkdirs()
            val legacyDay = File(d, LEGACY_DAY)
            val legacyNight = File(d, LEGACY_NIGHT)
            if (alive(legacyDay) && !alive(dayFileAt(context, 0))) {
                legacyDay.renameTo(dayFileAt(context, 0))
            }
            if (legacyDay.exists()) legacyDay.delete()
            if (alive(legacyNight) && !alive(nightFileAt(context, 0))) {
                nightFileAt(context, 0).parentFile?.mkdirs()
                legacyNight.renameTo(nightFileAt(context, 0))
            }
            if (legacyNight.exists()) legacyNight.delete()

            compact(d, night = false)
            compact(d, night = true)
        }.onFailure { Logx.w(LogTags.SETTING, "自定义壁纸迁移失败", it) }
    }

    /** 把某一套图集按编号升序压到 0..n-1（target 总比 source 小，不会覆盖未处理的文件）。 */
    private fun compact(d: File, night: Boolean) {
        val files = d.listFiles()?.filter { f ->
            f.isFile && f.name.startsWith(PREFIX) && f.name.endsWith(SUFFIX) &&
                (f.name.endsWith(NIGHT_SUFFIX) == night)
        } ?: return
        val ordered = files.sortedBy { indexFromName(it.name) }
        var target = 0
        for (f in ordered) {
            val current = indexFromName(f.name)
            if (current < 0 || current >= MAX) {
                f.delete() // 超出新上限的旧文件（理论上不会有）
                continue
            }
            if (current != target) {
                val dest = if (night) File(d, fileName(target, true)) else File(d, fileName(target, false))
                if (dest.exists()) dest.delete()
                if (!f.renameTo(dest)) {
                    runCatching {
                        f.copyTo(dest, overwrite = true)
                        f.delete()
                    }
                }
            }
            target++
        }
    }

    private fun fileName(index: Int, night: Boolean): String =
        String.format(Locale.US, "%s%02d%s", PREFIX, index, if (night) NIGHT_SUFFIX else SUFFIX)

    private fun indexFromName(name: String): Int {
        val body = name.removePrefix(PREFIX)
        val digits = body.takeWhile { it.isDigit() }
        return digits.toIntOrNull() ?: -1
    }

    // ------------------------------------------------------------------ 计数

    /** 日间图集有几张（0..[MAX]，连续）。 */
    fun dayCount(context: Context): Int {
        ensureMigrated(context)
        var n = 0
        while (n < MAX && hasDayAt(context, n)) n++
        return n
    }

    /** 夜间图集有几张（0..[MAX]，连续）。 */
    fun nightCount(context: Context): Int {
        ensureMigrated(context)
        var n = 0
        while (n < MAX && hasNightAt(context, n)) n++
        return n
    }

    /** 指定模式那套图集有几张。 */
    fun countOf(context: Context, night: Boolean): Int =
        if (night) nightCount(context) else dayCount(context)

    /** 任意一套有图。 */
    fun hasAny(context: Context): Boolean = dayCount(context) > 0 || nightCount(context) > 0

    /** 兼容旧名：任意一套有图。 */
    fun has(context: Context): Boolean = hasAny(context)

    /** 日间图集非空。 */
    fun hasDay(context: Context): Boolean = dayCount(context) > 0

    /** 夜间图集非空。 */
    fun hasNight(context: Context): Boolean = nightCount(context) > 0

    /**
     * 当前模式是否用的是**独立夜间图**（而不是日图压暗）。
     *
     * [com.cardesk.launcher.ui.widget.BackgroundView] 拿它决定要不要再叠 scrim。
     */
    fun usesDedicatedNight(context: Context, night: Boolean): Boolean =
        night && nightCount(context) > 0

    /** 兼容旧调用：等同 [usesDedicatedNight]。 */
    fun activeSlotIsNight(context: Context, night: Boolean): Boolean = usesDedicatedNight(context, night)

    // ------------------------------------------------------------------ 索引

    private fun sp(context: Context) =
        (context.applicationContext ?: context).getSharedPreferences(SP_NAME, Context.MODE_PRIVATE)

    /** 指定模式那套的当前索引（自动 clamp 到合法范围）。 */
    fun indexOf(context: Context, night: Boolean): Int {
        val n = countOf(context, night)
        if (n <= 0) return 0
        val key = if (night) KEY_NIGHT_INDEX else KEY_DAY_INDEX
        val raw = runCatching { sp(context).getInt(key, 0) }.getOrDefault(0)
        return raw.coerceIn(0, n - 1)
    }

    /** 设置指定模式那套的当前索引（clamp；只写偏好，不解码）。 */
    fun setIndexOf(context: Context, night: Boolean, index: Int) {
        val n = countOf(context, night)
        if (n <= 0) return
        val v = index.coerceIn(0, n - 1)
        val key = if (night) KEY_NIGHT_INDEX else KEY_DAY_INDEX
        runCatching { sp(context).edit().putInt(key, v).apply() }
    }

    /**
     * 指定模式**实际要画**的文件。
     *
     * 夜间图集为空时回落到日间图（同位置，越界取最后一张），此时绘制方要叠 scrim。
     */
    fun fileFor(context: Context, night: Boolean): File {
        if (night && nightCount(context) > 0) {
            return nightFileAt(context, indexOf(context, true))
        }
        val dayCount = dayCount(context)
        if (dayCount <= 0) {
            // 只有夜间图（少见）：白天也拿夜间图，别显示空白
            val n = nightCount(context)
            return nightFileAt(context, indexOf(context, true).coerceIn(0, max(0, n - 1)))
        }
        val i = if (night) indexOf(context, false).coerceIn(0, dayCount - 1) else indexOf(context, false)
        return dayFileAt(context, i)
    }

    /** 兼容旧名：当前模式生效的文件。 */
    fun file(context: Context, night: Boolean = false): File = fileFor(context, night)

    // ------------------------------------------------------------------ 缓存

    /** 缓存里的位图；传 `night` 只做模式校验（真正比对的是文件路径）。 */
    fun cachedBitmap(night: Boolean = false): Bitmap? {
        val b = cached ?: return null
        if (b.isRecycled) return null
        return if (cachedNight == night) b else null
    }

    /** 缓存对应的文件路径（null = 没有缓存）；给诊断/测试看。 */
    fun cachedAt(): String? = if (cached == null) null else cachedPath

    /** 按模式取缓存（文件路径对得上才给）。 */
    fun cachedForMode(context: Context, night: Boolean): Bitmap? {
        if (!hasAny(context)) return null
        val b = cached ?: return null
        if (b.isRecycled) return null
        if (cachedPath != fileFor(context, night).absolutePath) return null
        if (cachedNight != night) return null
        return b
    }

    /**
     * 丢掉缓存。
     *
     * **刻意不 `recycle()`**：BackgroundView 可能正持有这张位图在绘制，
     * 回收后下一次 draw 会抛「trying to use a recycled bitmap」。
     * 只清引用，让 GC 收 —— 峰值多占一张 1920×1080 的 8 MB，换的是不崩。
     */
    fun invalidate() {
        cached = null
        cachedPath = null
        cachedNight = false
    }

    /**
     * 解码当前模式、当前索引的落盘副本（后台线程调用）。
     *
     * @return 解码失败（文件损坏/被删）时返回 null。
     */
    fun loadScaled(context: Context, night: Boolean = false): Bitmap? {
        val f = fileFor(context, night)
        val path = f.absolutePath
        cached?.let { b ->
            if (!b.isRecycled && cachedPath == path) return b
        }
        if (!alive(f)) return null
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(path, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            val opts = BitmapFactory.Options().apply {
                inSampleSize = computeSampleSize(bounds.outWidth, bounds.outHeight, TARGET_W, TARGET_H)
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            val decoded = BitmapFactory.decodeFile(path, opts) ?: return null
            val fitted = fitTo(decoded, TARGET_W, TARGET_H)
            if (fitted !== decoded) decoded.recycle()
            cached = fitted
            cachedPath = path
            cachedNight = night && nightCount(context) > 0
            fitted
        } catch (e: Exception) {
            Logx.w(LogTags.SETTING, "自定义壁纸解码失败", e, "file" to f.name)
            null
        }
    }

    /** 按模式加载生效的自定义壁纸。 */
    fun loadForMode(context: Context, night: Boolean): Bitmap? {
        if (!hasAny(context)) return null
        return loadScaled(context, night)
    }

    // ------------------------------------------------------------------ 导入 / 删除

    /**
     * 从本地文件导入（后台线程调用，供在线壁纸下载后复用同一套缩放裁切链路）。
     *
     * @param night true = 进夜间图集，false = 进日间图集
     */
    fun importFromFile(context: Context, source: File, night: Boolean = false): Boolean {
        return try {
            if (!alive(source)) {
                Logx.w(LogTags.SETTING, "自定义壁纸导入失败：文件不存在或为空", "path" to source.absolutePath)
                return false
            }
            val bytes = source.inputStream().use { readAllBounded(it) }
            importBytes(context, bytes, night)
        } catch (e: Exception) {
            Logx.w(LogTags.SETTING, "自定义壁纸从文件导入失败", e, "path" to source.absolutePath)
            false
        }
    }

    /** 从相册 Uri 导入（后台线程调用）：追加到对应图集末尾。 */
    fun importFromUri(context: Context, uri: Uri, night: Boolean = false): Boolean {
        return try {
            val resolver = context.contentResolver
            // content:// 的流可能只能读一次（相册 provider 常见）：整个读进内存再解两遍。
            val bytes = resolver.openInputStream(uri)?.use { readAllBounded(it) }
                ?: run {
                    Logx.w(LogTags.SETTING, "自定义壁纸导入失败：打不开图片")
                    return false
                }
            importBytes(context, bytes, night)
        } catch (e: Exception) {
            Logx.w(LogTags.SETTING, "自定义壁纸导入失败", e)
            false
        }
    }

    private fun importBytes(context: Context, bytes: ByteArray, night: Boolean): Boolean {
        if (bytes.isEmpty()) {
            Logx.w(LogTags.SETTING, "自定义壁纸导入失败：图片为空")
            return false
        }
        ensureMigrated(context)
        val total = countOf(context, night)
        if (total >= MAX) {
            Logx.w(
                LogTags.SETTING,
                "自定义壁纸导入失败：这一套图集已满",
                "night" to night,
                "max" to MAX,
            )
            return false
        }
        val slot = total
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            Logx.w(LogTags.SETTING, "自定义壁纸导入失败：读不到图片尺寸")
            return false
        }
        val opts = BitmapFactory.Options().apply {
            inSampleSize = computeSampleSize(bounds.outWidth, bounds.outHeight, TARGET_W, TARGET_H)
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
            ?: run {
                Logx.w(LogTags.SETTING, "自定义壁纸导入失败：解码为空")
                return false
            }
        val orientation = parseJpegOrientation(bytes)
        val rotated = if (orientation != 0) rotate(decoded, orientation) else decoded
        val fitted = fitTo(rotated, TARGET_W, TARGET_H)
        if (rotated !== decoded) decoded.recycle()
        if (fitted !== rotated) rotated.recycle()
        val out = fileAt(context, slot, night)
        out.parentFile?.mkdirs()
        FileOutputStream(out).use { fitted.compress(Bitmap.CompressFormat.JPEG, QUALITY, it) }
        fitted.recycle()
        invalidate()
        lastImportedIndex = slot
        lastImportedNight = night
        // 导入完成 → 直接把这一套的索引指到新图（只动自己那套，不碰另一套）
        setIndexOf(context, night, slot)
        Logx.i(
            LogTags.SETTING,
            if (night) "夜间壁纸已导入" else "日间壁纸已导入",
            "slot" to slot,
            "total" to countOf(context, night),
            "srcW" to bounds.outWidth,
            "srcH" to bounds.outHeight,
            "sample" to opts.inSampleSize,
            "bytes" to out.length(),
        )
        return true
    }

    /**
     * 删除指定图集的第 [index] 张，后面的依次前移补上空洞。
     *
     * @return 真的删掉了才返回 true。
     */
    fun removeAt(context: Context, index: Int, night: Boolean): Boolean {
        ensureMigrated(context)
        val n = countOf(context, night)
        if (index < 0 || index >= n) return false
        runCatching {
            for (i in index until n - 1) {
                moveFile(fileAt(context, i + 1, night), fileAt(context, i, night))
            }
            fileAt(context, n - 1, night).delete()
        }.onFailure {
            Logx.w(LogTags.SETTING, "删除自定义壁纸失败", it, "index" to index, "night" to night)
        }
        invalidate()
        // 索引越界就退一格（只调自己那套）
        val left = countOf(context, night)
        if (left > 0) {
            val key = if (night) KEY_NIGHT_INDEX else KEY_DAY_INDEX
            val cur = runCatching { sp(context).getInt(key, 0) }.getOrDefault(0)
            if (cur >= left) runCatching { sp(context).edit().putInt(key, left - 1).apply() }
        } else {
            val key = if (night) KEY_NIGHT_INDEX else KEY_DAY_INDEX
            runCatching { sp(context).edit().putInt(key, 0).apply() }
        }
        Logx.i(
            LogTags.SETTING,
            "已删除一张自定义壁纸",
            "index" to index,
            "night" to night,
            "left" to left,
        )
        return true
    }

    private fun moveFile(from: File, to: File) {
        if (!alive(from)) {
            if (to.exists()) to.delete()
            return
        }
        if (to.exists()) to.delete()
        if (!from.renameTo(to)) {
            from.copyTo(to, overwrite = true)
            from.delete()
        }
    }

    /** 清空日间图集。 */
    fun resetDay(context: Context) {
        ensureMigrated(context)
        runCatching {
            for (i in 0 until MAX) dayFileAt(context, i).delete()
        }
        invalidate()
        runCatching { sp(context).edit().putInt(KEY_DAY_INDEX, 0).apply() }
    }

    /** 清空夜间图集。 */
    fun resetNight(context: Context) {
        ensureMigrated(context)
        runCatching {
            for (i in 0 until MAX) nightFileAt(context, i).delete()
        }
        invalidate()
        runCatching { sp(context).edit().putInt(KEY_NIGHT_INDEX, 0).apply() }
    }

    /** 删除全部自定义壁纸（两套 + 缓存 + 索引）。 */
    fun reset(context: Context) {
        invalidate()
        runCatching {
            val d = dir(context)
            d.listFiles()?.forEach { if (it.isFile) it.delete() }
        }
        lastImportedIndex = -1
        lastImportedNight = false
        runCatching {
            sp(context).edit()
                .putInt(KEY_DAY_INDEX, 0)
                .putInt(KEY_NIGHT_INDEX, 0)
                .apply()
        }
    }

    // ------------------------------------------------------------------ 纯函数（可单测）

    /**
     * 按 2 的幂算 inSampleSize：解码后的宽高都不小于目标（避免先解 4K 再缩）。
     */
    fun computeSampleSize(srcW: Int, srcH: Int, targetW: Int, targetH: Int): Int {
        if (srcW <= 0 || srcH <= 0 || targetW <= 0 || targetH <= 0) return 1
        var sample = 1
        while (srcW / (sample * 2) >= targetW && srcH / (sample * 2) >= targetH) {
            sample *= 2
        }
        return sample
    }

    /** 等比缩放 + 居中裁切到目标尺寸（宽高比不同就以填满为准）。 */
    fun fitTo(src: Bitmap, targetW: Int, targetH: Int): Bitmap {
        if (src.width == targetW && src.height == targetH) return src
        val scale = max(targetW / src.width.toFloat(), targetH / src.height.toFloat())
        val nw = max(1, (src.width * scale).roundToInt())
        val nh = max(1, (src.height * scale).roundToInt())
        val scaled = Bitmap.createScaledBitmap(src, nw, nh, true)
        val x = ((nw - targetW) / 2).coerceAtLeast(0)
        val y = ((nh - targetH) / 2).coerceAtLeast(0)
        val out = Bitmap.createBitmap(scaled, x, y, targetW, targetH)
        if (out !== scaled) scaled.recycle()
        return out
    }

    // ------------------------------------------------------------------ EXIF 方向

    private fun rotate(src: Bitmap, degrees: Int): Bitmap {
        val m = Matrix().apply { postRotate(degrees.toFloat()) }
        return Bitmap.createBitmap(src, 0, 0, src.width, src.height, m, true)
    }

    /** 最多读 64 MB（一张照片足够；防止坏文件把内存吃光）。 */
    private fun readAllBounded(input: java.io.InputStream): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(64 * 1024)
        var total = 0
        while (true) {
            val n = input.read(buf)
            if (n <= 0) break
            total += n
            if (total > 64 * 1024 * 1024) throw IllegalArgumentException("图片超过 64MB")
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    /**
     * 读 JPEG 的 EXIF Orientation，返回需要顺时针旋转的角度（0/90/180/270）。
     *
     * 只处理最常见的 1/3/6/8；PNG 等非 JPEG 直接返回 0。
     */
    private fun parseJpegOrientation(bytes: ByteArray): Int {
        return try {
            var i = 2 // 跳过 SOI
            while (i + 4 <= bytes.size) {
                if ((bytes[i].toInt() and 0xFF) != 0xFF) {
                    i++
                    continue
                }
                val marker = bytes[i + 1].toInt() and 0xFF
                if (marker == 0xD8 || marker == 0x01 || (marker >= 0xD0 && marker <= 0xD7)) {
                    i += 2
                    continue
                }
                if (marker == 0xDA) return 0 // SOS 之后没有元数据
                val len = ((bytes[i + 2].toInt() and 0xFF) shl 8) or (bytes[i + 3].toInt() and 0xFF)
                if (len < 2) return 0
                if (marker == 0xE1 && i + 10 <= bytes.size) {
                    val tag = String(bytes, i + 4, 6, Charsets.US_ASCII)
                    if (tag == "Exif\u0000\u0000") return parseTiffOrientation(bytes, i + 10)
                }
                i += 2 + len
            }
            0
        } catch (e: Exception) {
            0
        }
    }

    private fun parseTiffOrientation(bytes: ByteArray, tiffStart: Int): Int {
        if (tiffStart + 8 > bytes.size) return 0
        val little = bytes[tiffStart] == 'I'.code.toByte() && bytes[tiffStart + 1] == 'I'.code.toByte()
        fun u16(off: Int): Int {
            val a = bytes[off].toInt() and 0xFF
            val b = bytes[off + 1].toInt() and 0xFF
            return if (little) a or (b shl 8) else (a shl 8) or b
        }
        fun u32(off: Int): Int {
            var v = 0
            for (k in 0 until 4) {
                val b = bytes[off + if (little) 3 - k else k].toInt() and 0xFF
                v = (v shl 8) or b
            }
            return v
        }
        if (u16(tiffStart + 2) != 42) return 0
        val ifd0 = tiffStart + u32(tiffStart + 4)
        if (ifd0 + 2 > bytes.size) return 0
        val count = u16(ifd0)
        var p = ifd0 + 2
        repeat(count) {
            if (p + 12 > bytes.size) return 0
            val tag = u16(p)
            if (tag == 0x0112) {
                val value = u16(p + 8)
                return when (value) {
                    3 -> 180
                    6 -> 90
                    8 -> 270
                    else -> 0
                }
            }
            p += 12
        }
        return 0
    }

    /** 供「资源占用」口径的自检：当前缓存位图的字节数（只算当前这一张）。 */
    fun cachedBytes(): Long = cached?.takeIf { !it.isRecycled }?.byteCount?.toLong() ?: 0L
}
