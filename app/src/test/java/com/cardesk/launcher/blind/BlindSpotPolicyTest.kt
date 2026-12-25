package com.cardesk.launcher.blind

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [BlindSpotPolicy] 纯 JVM 单测：打灯显示/熄灯延时/让位优先级/去重。
 */
class BlindSpotPolicyTest {

    private fun input(
        left: Boolean = false,
        right: Boolean = false,
        gear: Char? = 'D',
        oem360: Boolean? = false,
        authorized: Boolean = true,
        evidenceCurrent: Boolean = true,
        ownershipConfirmed: Boolean = true,
        frameCurrent: Boolean = true,
        always: Boolean = false,
        narrow: Boolean = false,
        pRelease: Boolean = true,
        showDelay: Int = 0,
        offDelay: Int = 0,
        enabled: Boolean = true,
    ) = BlindSpotPolicy.Input(
        masterEnabled = enabled,
        leftTurn = left,
        rightTurn = right,
        gear = gear,
        oem360Visible = oem360,
        userAuthorized = authorized,
        safetyEvidenceCurrent = evidenceCurrent,
        resourceOwnershipConfirmed = ownershipConfirmed,
        frameCurrent = frameCurrent,
        alwaysShow = always,
        narrowMode = narrow,
        pGearRelease = pRelease,
        showDelayMs = showDelay,
        offDelayMs = offDelay,
    )

    @Test
    fun `left turn shows left only and off hides immediately with zero delays`() {
        val engine = BlindSpotPolicy.Engine()
        assertEquals(listOf(BlindSpotPolicy.Command.SHOW_LEFT), engine.update(input(left = true), 1_000))
        assertTrue(engine.isShown(BlindSpotPolicy.SIDE_LEFT))
        assertFalse(engine.isShown(BlindSpotPolicy.SIDE_RIGHT))

        // 状态不变：无命令（幂等）
        assertTrue(engine.update(input(left = true), 1_100).isEmpty())

        assertEquals(listOf(BlindSpotPolicy.Command.HIDE_LEFT), engine.update(input(left = false), 1_200))
        assertFalse(engine.isShown(BlindSpotPolicy.SIDE_LEFT))
        assertTrue(engine.update(input(left = false), 1_300).isEmpty())
    }

    @Test
    fun `hazard shows both sides`() {
        val engine = BlindSpotPolicy.Engine()
        assertEquals(
            listOf(BlindSpotPolicy.Command.SHOW_LEFT, BlindSpotPolicy.Command.SHOW_RIGHT),
            engine.update(input(left = true, right = true), 0),
        )
    }

    @Test
    fun `show delay defers showing and cancels if turn clears before deadline`() {
        val engine = BlindSpotPolicy.Engine()
        assertTrue(engine.update(input(right = true, showDelay = 800), 0).isEmpty())
        assertFalse(engine.isShown(BlindSpotPolicy.SIDE_RIGHT))
        assertTrue(engine.hasPendingShow(BlindSpotPolicy.SIDE_RIGHT))

        assertTrue(engine.update(input(right = true, showDelay = 800), 799).isEmpty())
        assertEquals(listOf(BlindSpotPolicy.Command.SHOW_RIGHT), engine.update(input(right = true, showDelay = 800), 800))
        assertTrue(engine.isShown(BlindSpotPolicy.SIDE_RIGHT))

        // 另一场景：在延时期间熄灯 → 取消，不显示
        val cancel = BlindSpotPolicy.Engine()
        assertTrue(cancel.update(input(right = true, showDelay = 800), 0).isEmpty())
        assertTrue(cancel.update(input(right = false, showDelay = 800), 400).isEmpty())
        assertTrue(cancel.update(input(right = true, showDelay = 800), 900).isEmpty())
        assertTrue(cancel.update(input(right = true, showDelay = 800), 1_700).isNotEmpty())
        assertTrue(cancel.isShown(BlindSpotPolicy.SIDE_RIGHT))
    }

    @Test
    fun `off delay defers hiding and re-trigger keeps window without rebuild`() {
        val engine = BlindSpotPolicy.Engine()
        assertEquals(listOf(BlindSpotPolicy.Command.SHOW_LEFT), engine.update(input(left = true, offDelay = 1_000), 0))
        assertTrue(engine.update(input(left = false, offDelay = 1_000), 500).isEmpty())
        assertTrue(engine.hasPendingHide(BlindSpotPolicy.SIDE_LEFT))
        assertTrue(engine.update(input(left = false, offDelay = 1_000), 1_499).isEmpty())
        assertTrue(engine.isShown(BlindSpotPolicy.SIDE_LEFT))

        // 到期前重新打灯：取消收起，不产生任何命令
        assertTrue(engine.update(input(left = true, offDelay = 1_000), 1_400).isEmpty())
        assertFalse(engine.hasPendingHide(BlindSpotPolicy.SIDE_LEFT))
        assertTrue(engine.update(input(left = true, offDelay = 1_000), 5_000).isEmpty())
        assertTrue(engine.isShown(BlindSpotPolicy.SIDE_LEFT))

        // 再次熄灯并等到期 → 隐藏
        assertTrue(engine.update(input(left = false, offDelay = 1_000), 6_000).isEmpty())
        assertEquals(listOf(BlindSpotPolicy.Command.HIDE_LEFT), engine.update(input(left = false, offDelay = 1_000), 7_000))
        assertFalse(engine.isShown(BlindSpotPolicy.SIDE_LEFT))
    }

    @Test
    fun `always show and narrow mode request both sides`() {
        val always = BlindSpotPolicy.Engine()
        assertEquals(
            listOf(BlindSpotPolicy.Command.SHOW_LEFT, BlindSpotPolicy.Command.SHOW_RIGHT),
            always.update(input(always = true), 0),
        )
        assertEquals(
            listOf(BlindSpotPolicy.Command.HIDE_LEFT, BlindSpotPolicy.Command.HIDE_RIGHT),
            always.update(input(always = false), 100),
        )

        val narrow = BlindSpotPolicy.Engine()
        assertEquals(
            listOf(BlindSpotPolicy.Command.SHOW_LEFT, BlindSpotPolicy.Command.SHOW_RIGHT),
            narrow.update(input(narrow = true), 0),
        )
    }

    @Test
    fun `reverse gear and oem 360 suppress immediately without off delay`() {
        val engine = BlindSpotPolicy.Engine()
        engine.update(input(left = true, right = true, offDelay = 3_000), 0)
        assertTrue(engine.isShown(BlindSpotPolicy.SIDE_LEFT))
        assertTrue(engine.isShown(BlindSpotPolicy.SIDE_RIGHT))

        // 进 R 挡：立刻收起，不等熄灯延时
        assertEquals(
            listOf(BlindSpotPolicy.Command.HIDE_LEFT, BlindSpotPolicy.Command.HIDE_RIGHT),
            engine.update(input(left = true, right = true, gear = 'R', offDelay = 3_000), 100),
        )
        // 回到 D 挡且仍打灯：按显示延时重新出现（0 延时立即）
        assertEquals(
            listOf(BlindSpotPolicy.Command.SHOW_LEFT, BlindSpotPolicy.Command.SHOW_RIGHT),
            engine.update(input(left = true, right = true, gear = 'D', offDelay = 3_000), 200),
        )
        // 原厂 360 出现：同样立刻收起
        assertEquals(
            listOf(BlindSpotPolicy.Command.HIDE_LEFT, BlindSpotPolicy.Command.HIDE_RIGHT),
            engine.update(input(left = true, right = true, oem360 = true, offDelay = 3_000), 300),
        )
    }

    @Test
    fun `p gear release hides on P but keeps window when release option is off`() {
        val withRelease = BlindSpotPolicy.Engine()
        withRelease.update(input(left = true), 0)
        assertEquals(
            listOf(BlindSpotPolicy.Command.HIDE_LEFT),
            withRelease.update(input(left = true, gear = 'P', pRelease = true), 100),
        )

        val withoutRelease = BlindSpotPolicy.Engine()
        withoutRelease.update(input(left = true), 0)
        assertTrue(withoutRelease.update(input(left = true, gear = 'P', pRelease = false), 100).isEmpty())
        assertTrue(withoutRelease.isShown(BlindSpotPolicy.SIDE_LEFT))
    }

    @Test
    fun `master switch off hides both and clears pending show`() {
        val engine = BlindSpotPolicy.Engine()
        engine.update(input(left = true, right = true), 0)
        assertEquals(
            listOf(BlindSpotPolicy.Command.HIDE_LEFT, BlindSpotPolicy.Command.HIDE_RIGHT),
            engine.update(input(left = true, right = true, enabled = false), 100),
        )
        // 关闭期间打灯不排延时
        assertTrue(engine.update(input(left = true, right = true, enabled = false), 200).isEmpty())
        assertFalse(engine.hasPendingShow(BlindSpotPolicy.SIDE_LEFT))

        // 重新打开且仍打灯：立即出现
        assertEquals(
            listOf(BlindSpotPolicy.Command.SHOW_LEFT, BlindSpotPolicy.Command.SHOW_RIGHT),
            engine.update(input(left = true, right = true), 300),
        )
    }

    @Test
    fun `delays are clamped to supported range`() {
        val engine = BlindSpotPolicy.Engine()
        // 超过上限的显示延时按 3000ms 处理
        assertTrue(engine.update(input(left = true, showDelay = 99_999), 0).isEmpty())
        assertTrue(engine.update(input(left = true, showDelay = 99_999), 2_999).isEmpty())
        assertEquals(listOf(BlindSpotPolicy.Command.SHOW_LEFT), engine.update(input(left = true, showDelay = 99_999), 3_000))

        // 超过上限的收起延时按 5000ms 处理
        assertTrue(engine.update(input(left = false, offDelay = 99_999), 4_000).isEmpty())
        assertTrue(engine.update(input(left = false, offDelay = 99_999), 8_999).isEmpty())
        assertEquals(listOf(BlindSpotPolicy.Command.HIDE_LEFT), engine.update(input(left = false, offDelay = 99_999), 9_000))
    }

    @Test
    fun `unknown or unsafe evidence immediately hides and cancels delays`() {
        val unsafeInputs = listOf(
            input(left = true, gear = null),
            input(left = true, gear = '?'),
            input(left = true, oem360 = null),
            input(left = true, authorized = false),
            input(left = true, evidenceCurrent = false),
            input(left = true, ownershipConfirmed = false),
            input(left = true, frameCurrent = false),
        )
        for (unsafe in unsafeInputs) {
            val engine = BlindSpotPolicy.Engine()
            assertEquals(listOf(BlindSpotPolicy.Command.SHOW_LEFT), engine.update(input(left = true), 0))
            assertEquals(
                listOf(BlindSpotPolicy.Command.HIDE_LEFT),
                engine.update(unsafe.copy(offDelayMs = 5_000), 100),
            )
            assertTrue(engine.update(unsafe, 200).isEmpty())
            assertFalse(engine.hasPendingShow(BlindSpotPolicy.SIDE_LEFT))
            // New evidence must start a new full dwell interval.
            assertTrue(engine.update(input(left = true, showDelay = 500), 300).isEmpty())
            assertTrue(engine.hasPendingShow(BlindSpotPolicy.SIDE_LEFT))
            assertTrue(engine.update(unsafe, 400).isEmpty())
            assertFalse(engine.hasPendingShow(BlindSpotPolicy.SIDE_LEFT))
        }
    }

    @Test
    fun `missing runtime proofs default to no display even with user switch on`() {
        val draft = BlindSpotPolicy.Input(
            masterEnabled = true,
            leftTurn = true,
            rightTurn = true,
            gear = 'D',
            oem360Visible = false,
        )
        assertTrue(BlindSpotPolicy.Engine().update(draft, 0).isEmpty())
    }

    @Test
    fun `reset requests hiding and clears state`() {
        val engine = BlindSpotPolicy.Engine()
        engine.update(input(left = true, right = true), 0)
        assertEquals(
            listOf(BlindSpotPolicy.Command.HIDE_LEFT, BlindSpotPolicy.Command.HIDE_RIGHT),
            engine.reset(),
        )
        assertTrue(engine.reset().isEmpty())
        assertFalse(engine.isShown(BlindSpotPolicy.SIDE_LEFT))
        assertFalse(engine.isShown(BlindSpotPolicy.SIDE_RIGHT))
        assertFalse(engine.hasPendingShow(BlindSpotPolicy.SIDE_LEFT))
        assertFalse(engine.hasPendingHide(BlindSpotPolicy.SIDE_LEFT))
        assertEquals(listOf(BlindSpotPolicy.Command.SHOW_LEFT), engine.update(input(left = true), 10))
    }
}
