package com.cardesk.launcher.vehicle.leap

import com.cardesk.launcher.core.log.LogTags
import com.cardesk.launcher.core.log.Logx
import android.os.SystemClock

/**
 * 驾驶模式的**第三条读取通道**：从车机自己的 `Settings.Global` 里找。
 *
 * ## 为什么要另开一条
 *
 * 这台增程 C11 上，AdaptAPI 的功能号 `570491136` 读回来恒为 **253**
 * （`ICarFunction.COMMON_VALUE_ERROR`，厂商的「读失败」哨兵），
 * 所以状态栏 / 快捷面板一直显示「待命」—— 用户说的「驾驶模式也不读」。
 *
 * 而零跑把车辆状态大量写在 `Settings.Global` 的 `strCar*` 键里
 * （能量模式 `strCar1609`、强制保电 `strCar1621`、童锁、后视镜加热……），
 * 读这些键**不需要任何权限**。驾驶模式很可能也在这一族里，只是键名没有公开文档。
 *
 * ## 做法：枚举 + 白名单式筛选，而不是猜键名
 *
 * 车机上 `settings list global | grep strCar` 一次能拿到**全部**键值
 * （这条命令要 shell，已经是我们自己的通道）。把结果按规则筛：
 *
 * - 键名里带 `drive` / `drivemode` 的**优先**；
 * - 其余带 `mode` 的候选，排除已知不是驾驶模式的键（能量模式 / 强制保电 /
 *   哨兵 / 童锁 / 车窗锁 / 空调 / 座椅 / 氛围灯……）；
 * - 值必须落在 `0..5`（车机的驾驶模式档位就这几个）。
 *
 * 命中就把「键名 + 原始值」记进日志，诊断包里能直接看到是哪一把键 ——
 * 下一轮如果标签不对，按这条日志改映射即可，不用再猜。
 *
 * 候选结果缓存 30 秒；shell 不在线或一个都不像时返回 null，
 * 调用方回落到「上次确认过的模式」（[com.cardesk.launcher.core.Prefs.driveModeLastLabel]）。
 */
object DriveModeProbe {

    /** 一次枚举最多多久（shell 往返，别卡住采样线程）。 */
    private const val SHELL_TIMEOUT_MS = 6_000L

    /** 结果缓存时长。 */
    private const val TTL_MS = 30_000L

    /** 明确不是驾驶模式的键片段（小写匹配）。 */
    private val EXCLUDE = listOf(
        "1609", "1621", "1800", "100006", "8867",
        "sentinel", "windowforbit", "childlock", "mirrorheart", "rear", "defrost",
        "airswitch", "airwind", "airinner", "seat", "ambient", "lock", "volume",
    )

    @Volatile
    private var cachedAt = 0L

    @Volatile
    private var cachedRaw: Int? = null

    @Volatile
    private var cachedKey: String? = null

    /** 命中过的键名（诊断用）。 */
    @Volatile
    var hitKey: String? = null
        private set

    /**
     * 当前驾驶模式原始值（0..5）；读不到返回 null。
     *
     * @param force 跳过缓存（刚切完模式、需要立刻看结果时用）
     */
    fun current(force: Boolean = false): Int? {
        val now = SystemClock.elapsedRealtime()
        if (!force && now - cachedAt < TTL_MS) return cachedRaw
        cachedAt = now
        val shell = runCatching { LeapLink }.getOrNull() ?: return cachedRaw
        if (!shell.connected()) return cachedRaw
        val out = runCatching {
            shell.shell("settings list global | grep -i strCar", SHELL_TIMEOUT_MS)
        }.getOrDefault("")
        if (out.isBlank()) return cachedRaw

        var best: Pair<String, Int>? = null
        var bestScore = 0
        val candidates = ArrayList<String>(4)
        for (line in out.lineSequence()) {
            val eq = line.indexOf('=')
            if (eq <= 0) continue
            val key = line.substring(0, eq).trim()
            val value = line.substring(eq + 1).trim().toIntOrNull() ?: continue
            if (value !in 0..5) continue
            val lower = key.lowercase()
            if (EXCLUDE.any { lower.contains(it) }) continue
            val hasDrive = lower.contains("drive")
            val hasMode = lower.contains("mode")
            if (!hasDrive && !hasMode) continue
            candidates += "$key=$value"
            val score = when {
                hasDrive -> 3
                lower.contains("drivemode") -> 4
                else -> 1
            }
            if (score > bestScore) {
                bestScore = score
                best = key to value
            }
        }
        val hit = best
        cachedRaw = hit?.second
        cachedKey = hit?.first
        hitKey = hit?.first
        if (candidates.isNotEmpty()) {
            Logx.event(
                LogTags.SIGNAL, "驾驶模式候选键",
                "hit" to (hit?.first ?: "-"),
                "raw" to (hit?.second ?: -1),
                "all" to candidates.joinToString(";").take(300),
            )
        }
        return cachedRaw
    }

    /** 主要给诊断页用：一句话说明这条通道到底有没有命中。 */
    fun statusLine(): String {
        val raw = current()
        val key = cachedKey ?: "-"
        return if (raw != null) "驾驶模式 $key=$raw" else "驾驶模式键未命中（AdaptAPI 253 / Settings 无候选）"
    }

    /** 手动失效缓存。 */
    fun invalidate() {
        cachedAt = 0L
    }
}
