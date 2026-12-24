package com.cardesk.launcher.core.perm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [AdbProvisionPolicy] 纯 JVM 单测：覆盖启动等待、原生开启门控/熔断与一次性 USB 授权框防重复边界。
 */
class AdbProvisionPolicyTest {

    @Test
    fun `manual native run never waits while auto waits until 25s uptime`() {
        assertEquals(0L, AdbProvisionPolicy.nativeRunDelayMs(elapsedSinceBootMs = 1_000L, manual = true))
        assertEquals(25_000L, AdbProvisionPolicy.nativeRunDelayMs(elapsedSinceBootMs = 0L, manual = false))
        assertEquals(10_000L, AdbProvisionPolicy.nativeRunDelayMs(elapsedSinceBootMs = 15_000L, manual = false))
        assertEquals(0L, AdbProvisionPolicy.nativeRunDelayMs(elapsedSinceBootMs = 25_000L, manual = false))
        assertEquals(0L, AdbProvisionPolicy.nativeRunDelayMs(elapsedSinceBootMs = 60_000L, manual = false))
    }

    @Test
    fun `native enabler is skipped when already running or wifiadb already on`() {
        // 已在运行：互斥拦截
        assertFalse(
            AdbProvisionPolicy.shouldRunNativeEnabler(
                wifiAdbOn = false, port5555Open = false, running = true, manual = true, failCount = 0,
            ),
        )
        // wifiadb=1 且 5555 已开：直接连接，不打页缓存补丁
        assertFalse(
            AdbProvisionPolicy.shouldRunNativeEnabler(
                wifiAdbOn = true, port5555Open = true, running = false, manual = false, failCount = 0,
            ),
        )
        // wifiadb=1 但端口尚未监听（即使手动）：不重复打补丁，由调用方等端口
        assertFalse(
            AdbProvisionPolicy.shouldRunNativeEnabler(
                wifiAdbOn = true, port5555Open = false, running = false, manual = true, failCount = 5,
            ),
        )
        // wifiadb=0 但 5555 端口已被其他方式开启：允许进入后续静默连接流程（此处仍允许按配置处理）
        assertTrue(
            AdbProvisionPolicy.shouldRunNativeEnabler(
                wifiAdbOn = false, port5555Open = true, running = false, manual = false, failCount = 0,
            ),
        )
    }

    @Test
    fun `auto failure circuit breaker stops after max failures but manual can retry`() {
        val max = AdbProvisionPolicy.MAX_AUTO_FAILURES
        assertTrue(
            AdbProvisionPolicy.shouldRunNativeEnabler(
                wifiAdbOn = false, port5555Open = false, running = false,
                manual = false, failCount = max - 1,
            ),
        )
        assertFalse(
            AdbProvisionPolicy.shouldRunNativeEnabler(
                wifiAdbOn = false, port5555Open = false, running = false,
                manual = false, failCount = max,
            ),
        )
        assertFalse(
            AdbProvisionPolicy.shouldRunNativeEnabler(
                wifiAdbOn = false, port5555Open = false, running = false,
                manual = false, failCount = max + 3,
            ),
        )
        // 用户明确手动重试不受自动熔断限制
        assertTrue(
            AdbProvisionPolicy.shouldRunNativeEnabler(
                wifiAdbOn = false, port5555Open = false, running = false,
                manual = true, failCount = max + 3,
            ),
        )
    }

    @Test
    fun `fail count increments on failure and resets on success`() {
        assertEquals(1, AdbProvisionPolicy.updatedFailCount(current = 0, success = false))
        assertEquals(3, AdbProvisionPolicy.updatedFailCount(current = 2, success = false))
        assertEquals(0, AdbProvisionPolicy.updatedFailCount(current = 2, success = true))
        assertEquals(1, AdbProvisionPolicy.updatedFailCount(current = -5, success = false))
    }

    @Test
    fun `auto usb dialog prompts at most once per boot and once per session`() {
        val bootWall = 1_700_000_000_000L
        // 上次从未弹过（0）→ 允许自动弹
        assertTrue(
            AdbProvisionPolicy.shouldAutoPromptAdbDialog(
                lastPromptWallMs = 0L, bootWallMs = bootWall, promptedInSession = false,
            ),
        )
        // 上次在上一轮开机（早于本次 boot 5s 以上）→ 允许弹新一次
        assertTrue(
            AdbProvisionPolicy.shouldAutoPromptAdbDialog(
                lastPromptWallMs = bootWall - 60_000L, bootWallMs = bootWall, promptedInSession = false,
            ),
        )
        // 上次弹框发生在本次开机之后 → 不允许自动再弹
        assertFalse(
            AdbProvisionPolicy.shouldAutoPromptAdbDialog(
                lastPromptWallMs = bootWall + 60_000L, bootWallMs = bootWall, promptedInSession = false,
            ),
        )
        // 容差边界：落在开机时间前 4s 内（时钟舍入）视为本次开机已弹
        assertFalse(
            AdbProvisionPolicy.shouldAutoPromptAdbDialog(
                lastPromptWallMs = bootWall - 4_000L, bootWallMs = bootWall, promptedInSession = false,
            ),
        )
        // 本进程会话已弹过一次 → 即使跨了估算 bootWall 也不再自动弹
        assertFalse(
            AdbProvisionPolicy.shouldAutoPromptAdbDialog(
                lastPromptWallMs = 0L, bootWallMs = bootWall, promptedInSession = true,
            ),
        )
    }

    @Test
    fun `boot id check is immune to wall clock jumps`() {
        // 同一 boot_id：无论墙上时钟如何跳变都不再自动弹
        assertFalse(
            AdbProvisionPolicy.shouldAutoPromptAdbDialog(
                lastPromptBootId = "boot-aaa",
                currentBootId = "boot-aaa",
                lastPromptWallMs = 1_000L,
                bootWallMs = 1_700_000_000_000L,
                promptedInSession = false,
            ),
        )
        // 换了 boot_id（重启）→ 允许本次开机自动弹一次，即使墙上时钟几乎没变
        assertTrue(
            AdbProvisionPolicy.shouldAutoPromptAdbDialog(
                lastPromptBootId = "boot-aaa",
                currentBootId = "boot-bbb",
                lastPromptWallMs = 1_700_000_000_000L,
                bootWallMs = 1_700_000_000_000L,
                promptedInSession = false,
            ),
        )
        // 首次安装/升级（上次没有 boot_id）→ 允许弹
        assertTrue(
            AdbProvisionPolicy.shouldAutoPromptAdbDialog(
                lastPromptBootId = "",
                currentBootId = "boot-bbb",
                lastPromptWallMs = 0L,
                bootWallMs = 0L,
                promptedInSession = false,
            ),
        )
        // 即使 boot_id 不同，本会话已弹过仍禁止
        assertFalse(
            AdbProvisionPolicy.shouldAutoPromptAdbDialog(
                lastPromptBootId = "boot-aaa",
                currentBootId = "boot-bbb",
                lastPromptWallMs = 0L,
                bootWallMs = 0L,
                promptedInSession = true,
            ),
        )
    }
}
