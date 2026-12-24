package com.cardesk.launcher.core.perm

/**
 * 无线 ADB 开通与一次性调试授权框的**纯 Kotlin 门控策略**（无 Android 依赖，直接跑 JVM 单测）。
 *
 * 设计目标（对应项目红线：不影响行车安全、车机上不做多余 root 操作、用户操作最少）：
 * 1. 车机已有 ADB 时优先走 `connectQuiet` 静默连接（不发公钥、零弹窗），连上后直接批量授权。
 * 2. 车机无 ADB（`persist.sys.leap.wifiadb != 1`）时，借用已获授权的「零跑无感adb」原生补丁开启系统无线 ADB：
 *    - 只改内存页缓存、不停任何原车服务、不跑常驻 root 脚本，载荷只执行一次 `setprop persist.sys.leap.wifiadb 1`；
 *    - 自动模式必须等内核启动至少 [MIN_BOOT_ELAPSED_MS] 毫秒（避开开机高峰风暴），同一时刻只允许单飞执行；
 *    - 自动模式累计失败达到 [MAX_AUTO_FAILURES] 次即熔断，不再反复触发内核利用（用户手动点击仍可重试）；
 *    - `wifiadb` 已为 1 时不再重复跑原生程序（其载荷自带 `/dev/c11lk` 锁也不会重复执行，白跑只是多一次页缓存写入）。
 * 3. 「允许 USB 调试」RSA 框是 Android 正规授权机制：允许弹出，但自动模式**每次开机最多一次、每个进程会话最多一次**，
 *    用户勾选「一律允许」后公钥写入 `adb_keys`，之后每次开机都走静默连接。
 */
object AdbProvisionPolicy {

    /** 自动执行页缓存补丁前，要求系统启动至少经过的时间（对齐原无感 adb 的 20s 延迟并留余量）。 */
    const val MIN_BOOT_ELAPSED_MS = 25_000L

    /** 自动模式累计原生提权失败熔断阈值。 */
    const val MAX_AUTO_FAILURES = 2

    /** 自动授权框在同一 boot 时间戳比较的容差（毫秒），避免刚写入的提示时间被开机时间舍入误判。 */
    private const val PROMPT_BOOT_SKEW_MS = 5_000L

    /** 计算自动模式在跑原生补丁前还需等待多少毫秒；手动点击立即执行不等待。 */
    fun nativeRunDelayMs(elapsedSinceBootMs: Long, manual: Boolean): Long {
        if (manual) return 0L
        return (MIN_BOOT_ELAPSED_MS - elapsedSinceBootMs).coerceAtLeast(0L)
    }

    /**
     * 是否应该调用原生 `libdfroot.so` 开启无线 ADB。
     *
     * 返回 false 不代表后续停止：调用方应继续轮询 5555 端口或静默连接已有 ADB。
     */
    fun shouldRunNativeEnabler(
        wifiAdbOn: Boolean,
        port5555Open: Boolean,
        running: Boolean,
        manual: Boolean,
        failCount: Int,
    ): Boolean {
        if (running) return false
        // wifiadb 已是 1：属性载荷不会再重复 setprop，只等 adbd 监听即可，不重复打页缓存补丁。
        if (wifiAdbOn) return false
        if (!manual && failCount >= MAX_AUTO_FAILURES) return false
        return true
    }

    /** 原生执行结果对应的累计失败计数更新（成功清零，失败 +1；手动运行失败同样记录但不被熔断拦截）。 */
    fun updatedFailCount(current: Int, success: Boolean): Int =
        if (success) 0 else (current.coerceAtLeast(0)) + 1

    /**
     * 自动模式下是否允许弹一次「允许 USB 调试」授权框。
     *
     * 优先用内核 `boot_id`（每次开机唯一、不受 NTP 校时跳变影响）判断是否已在本轮开机弹过；
     * 读不到 `boot_id` 时退回墙上时钟估算兜底。
     *
     * @param lastPromptBootId 上次自动弹框时的内核 boot_id（未弹过为空串）
     * @param currentBootId 本次内核 boot_id（读不到为空串）
     * @param lastPromptWallMs 上次自动弹框时的 `System.currentTimeMillis()`（未弹过为 0）
     * @param bootWallMs 本次内核开机的估算墙上时间 `currentTimeMillis() - elapsedRealtime()`
     * @param promptedInSession 本进程会话内是否已自动弹过一次
     */
    fun shouldAutoPromptAdbDialog(
        lastPromptBootId: String = "",
        currentBootId: String = "",
        lastPromptWallMs: Long = 0L,
        bootWallMs: Long = 0L,
        promptedInSession: Boolean = false,
    ): Boolean {
        if (promptedInSession) return false
        if (currentBootId.isNotEmpty()) {
            // boot_id 每次内核启动都不同；同一 boot 内恒等，重启后必然变化。
            return lastPromptBootId != currentBootId
        }
        // 兜底：上次自动弹框时间晚于本次开机时间（留 5s 容差）→ 本次开机已经弹过了，不再自动弹。
        return lastPromptWallMs < bootWallMs - PROMPT_BOOT_SKEW_MS
    }
}
