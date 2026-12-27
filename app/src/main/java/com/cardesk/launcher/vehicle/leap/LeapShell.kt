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
    fun available(): Boolean = LeapLink.authorizedConnection() != null || PrivilegeBridge.online()

    internal data class Result(val outcome: WriteOutcome, val out: String = "")

    /** A selected channel owns the attempt. Disconnect/empty output never re-dispatches it. */
    internal fun runResult(command: String, timeoutMs: Long = 8_000, allowBridge: Boolean = true): Result {
        val direct = LeapLink.authorizedConnection()
        if (direct != null) {
            return try {
                // The captured authorization generation and bounded complete response
                // are both validated by AuthorizedConnection. Null is ambiguous once selected.
                val receipt = direct.shell(command, timeoutMs)
                Result(completedShellOutcome(receipt), receipt.orEmpty())
            } catch (_: Exception) {
                Result(WriteOutcome.UNCONFIRMED)
            }
        }
        // No automatic ADB connection/reconnection. Only the already existing optional service
        // may be selected before a dispatch; it independently checks current authorization.
        if (!allowBridge) return Result(WriteOutcome.NOT_DISPATCHED)
        val baseTimeout = maxOf(timeoutMs.coerceIn(1L, 60_000L).toInt(), BASE_MIN_TIMEOUT_MS)
        val result = PrivilegeBridge.exec(command, baseTimeout)
        Logx.d(LogTags.SYS, "底座调用结果", "outcome" to result.outcome.name, "chars" to result.out.length)
        return Result(result.outcome, result.out)
    }

    /** Existing read callers retain stdout; writes must inspect runResult and an explicit receipt. */
    fun run(command: String, timeoutMs: Long = 8_000): String = runResult(command, timeoutMs).out

}
