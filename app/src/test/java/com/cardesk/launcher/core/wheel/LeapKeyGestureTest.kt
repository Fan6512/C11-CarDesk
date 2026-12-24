package com.cardesk.launcher.core.wheel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 第三百三十二轮：**零跑方控双击判定**。
 *
 * 这台车对媒体键只发「按了一下」的离散帧（没有按下/抬起），
 * 所以双击只能靠两次按下的间隔判。这个文件把那些边界钉住：
 *
 * - 没配双击动作 ⇒ 单击零延迟（绝不能因为加了双击把日常切歌拖慢）；
 * - 配了双击动作 ⇒ 单击挂起，窗口内来第二下就变成双击，第二下不能再切歌；
 * - 一次按压的重复帧不能算成双击。
 */
class LeapKeyGestureTest {

    private fun machine() = LeapKeyGesture.Machine()

    @Test
    fun `没配双击动作时单击立刻放行`() {
        val m = machine()
        assertEquals(LeapKeyGesture.Step.PASS_SINGLE, m.onPress(1_000L, hasDouble = false))
        assertFalse("没挂起就不该有延迟投递", m.isPending)
    }

    @Test
    fun `配了双击动作时单击先挂起_窗口到期才放`() {
        val m = machine()
        assertEquals(LeapKeyGesture.Step.HOLD_SINGLE, m.onPress(1_000L, hasDouble = true))
        assertTrue(m.isPending)
        assertFalse("窗口没到不能发", m.onTimeout(1_000L + 100L))
        assertTrue("窗口到了要发", m.onTimeout(1_000L + LeapKeyGesture.DOUBLE_WINDOW_MS))
        assertFalse("发过一次就清空", m.onTimeout(1_000L + LeapKeyGesture.DOUBLE_WINDOW_MS + 50L))
    }

    @Test
    fun `窗口内的第二次按下判成双击_并且不再发单击`() {
        val m = machine()
        assertEquals(LeapKeyGesture.Step.HOLD_SINGLE, m.onPress(1_000L, hasDouble = true))
        val second = 1_000L + LeapKeyGesture.MIN_DOUBLE_GAP_MS + 40L
        assertEquals(LeapKeyGesture.Step.FIRE_DOUBLE, m.onPress(second, hasDouble = true))
        assertFalse("双击成立后挂起的单击必须作废", m.isPending)
        assertFalse(m.onTimeout(second + LeapKeyGesture.DOUBLE_WINDOW_MS))
    }

    @Test
    fun `同一按压的重复帧不会被当成双击`() {
        val m = machine()
        assertEquals(LeapKeyGesture.Step.HOLD_SINGLE, m.onPress(1_000L, hasDouble = true))
        // 车机一次按压会连发多帧，间隔是毫秒级
        assertEquals(LeapKeyGesture.Step.SWALLOW, m.onPress(1_008L, hasDouble = true))
        assertEquals(LeapKeyGesture.Step.SWALLOW, m.onPress(1_020L, hasDouble = true))
        assertTrue("重复帧不能吃掉挂起的单击", m.isPending)
    }

    @Test
    fun `双击成立后的连发帧只执行一次`() {
        val m = machine()
        assertEquals(LeapKeyGesture.Step.HOLD_SINGLE, m.onPress(1_000L, hasDouble = true))
        val second = 1_000L + LeapKeyGesture.MIN_DOUBLE_GAP_MS + 40L
        assertEquals(LeapKeyGesture.Step.FIRE_DOUBLE, m.onPress(second, hasDouble = true))
        assertEquals(
            LeapKeyGesture.Step.SWALLOW,
            m.onPress(second + 60L, hasDouble = true),
        )
        assertEquals(
            LeapKeyGesture.Step.SWALLOW,
            m.onPress(second + 200L, hasDouble = true),
        )
    }

    @Test
    fun `关掉双击动作后挂起的单击不再冒出来`() {
        val m = machine()
        assertEquals(LeapKeyGesture.Step.HOLD_SINGLE, m.onPress(1_000L, hasDouble = true))
        assertEquals(LeapKeyGesture.Step.PASS_SINGLE, m.onPress(1_100L, hasDouble = false))
        assertFalse(m.isPending)
    }

    @Test
    fun `超过窗口的第二次按下算新的一次单击`() {
        val m = machine()
        assertEquals(LeapKeyGesture.Step.HOLD_SINGLE, m.onPress(1_000L, hasDouble = true))
        val late = 1_000L + LeapKeyGesture.DOUBLE_WINDOW_MS + 100L
        assertEquals(LeapKeyGesture.Step.HOLD_SINGLE, m.onPress(late, hasDouble = true))
        assertTrue(m.isPending)
    }

    @Test
    fun `reset 之后不再带着上一轮的状态`() {
        val m = machine()
        m.onPress(1_000L, hasDouble = true)
        m.reset()
        assertFalse(m.isPending)
        // 重置后第一下必须重新挂起，而不是直接判双击
        assertEquals(LeapKeyGesture.Step.HOLD_SINGLE, m.onPress(1_050L, hasDouble = true))
    }
}
