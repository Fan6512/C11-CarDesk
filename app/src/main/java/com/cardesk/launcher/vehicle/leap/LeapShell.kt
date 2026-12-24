package com.cardesk.launcher.vehicle.leap

import com.cardesk.launcher.core.log.LogTags
import com.cardesk.launcher.core.log.Logx

/**
 * 车机 shell 的统一入口（第318轮）。
 *
 * ## 为什么不再自己拉起 ADB
 *
 * 车机已装「零跑无感adb」+ 车友权限底座 `C11Privilege`（`com.c11.privilege`）：
 * 底座通过 DF hook 的**命令泵**（`/api/exec`，uid=0）执行任意 shell，
 * 不需要任何 App 去连 `127.0.0.1:5555`。CarDesk 之前开机自己 `LeapLink.start()`
 * 连 5555，adbd 每次都要弹「允许 USB 调试」授权框（「始终允许」也留不住），
 * 还和无障碍事件一起拖慢车机。现在：
 *
 * 1. **绝不再主动启动 ADB 连接**；只有别处已经连上（旧流程残留）时才借用；
 * 2. 否则走底座 `/api/exec`（命令泵 1 次约 6~20 秒，调用方必须在后台线程）；
 * 3. 底座不在线时返回空串，由调用方降级到本地直连广播等路径。
 */
object LeapShell {

    /**
     * 底座命令泵的下限超时。
     *
     * 泵内部固定要等 ~10.8 秒（关/开日志服务 + 触发）才开始读输出，再加命令本身
     * 执行时间；给 45 秒余量，绝不能沿用以前 6~8 秒的短超时（那会让 6~10 秒才
     * 出结果的命令全部判失败，行人警示音就是这样失效的）。
     */
    private const val BASE_MIN_TIMEOUT_MS = 45_000

    /** shell 通道当前可不可用（已连的 ADB，或底座在线）。 */
    fun available(): Boolean = LeapLink.connected() || PrivilegeBridge.online()

    /**
     * 执行一条 shell 命令并返回 stdout。
     *
     * @param timeoutMs 直连 ADB 时的超时；走底座时会自动抬到 [BASE_MIN_TIMEOUT_MS]
     */
    fun run(command: String, timeoutMs: Long = 8_000): String {
        // 直连 ADB 活着就直接执行并原样返回（哪怕输出是空串）——
        // 否则 `am force-stop` 这类本来就无输出的命令会再走一遍底座泵（多等 15~25 秒）。
        val direct = LeapLink.link()
        if (direct != null && direct.isAlive) {
            val out = runCatching { direct.shell(command, timeoutMs) }.getOrDefault("")
            if (direct.isAlive) return out
        }
        // 直连掉线时顺手踢一次后台重连（不阻塞当前命令）。
        LeapLink.revive()
        if (!PrivilegeBridge.online()) return ""
        val baseTimeout = maxOf(timeoutMs.toInt(), BASE_MIN_TIMEOUT_MS)
        val started = System.currentTimeMillis()
        val r = PrivilegeBridge.exec(command, baseTimeout) ?: return ""
        val out = r.optString("out")
        Logx.d(
            LogTags.SYS,
            "底座 shell 执行完成",
            "cmd" to command.take(48),
            "ms" to (System.currentTimeMillis() - started),
            "chars" to out.length,
        )
        return out
    }
}
