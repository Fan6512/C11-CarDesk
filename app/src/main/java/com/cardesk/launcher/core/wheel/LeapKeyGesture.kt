package com.cardesk.launcher.core.wheel

/**
 * 第三百三十二轮：**零跑方控的双击判定**（纯逻辑，不碰 Android ⇒ 可 JVM 单测）。
 *
 * ## 为什么不能用 `KeyGesture` / `OemKeyGesture`
 *
 * 那两个都是「按下—抬起」事件流：它们知道一次按压**什么时候开始、什么时候结束**，
 * 所以能判长按（按住超时）和双击（两次抬起间隔）。
 *
 * 零跑的方控广播**没有按下/抬起**，只有离散的一帧「按了一下」
 * （`com.leapmotor.action.METER.CTRL` + `value=1/2/3`）。⇒
 *
 * - **长按判不出来**：没有抬起，也没有按住期间的重复帧语义，
 *   我们不能把「等不到抬起」当成长按 —— 那每次单击都会在 500ms 后误触发长按动作；
 * - **双击只能靠间隔**：两次「按了一下」相隔在 [DOUBLE_WINDOW_MS] 内就算双击。
 *
 * ## 为什么要「挂起单击」
 *
 * 用户把「双击上一曲」配成某个动作后，如果第一下就立刻切歌，双击成立时
 * 歌已经切了两首 —— 用户看到的是「双重响应」。
 * 所以只要该槽位配了双击动作，单击就**等满双击窗口**再投递
 * （和 `KeyGesture` 里「单击必须延迟到双击窗口结束」同一个理由）。
 *
 * 代价：那一档槽位配了双击时，单击会慢 [DOUBLE_WINDOW_MS]。没配就零延迟 ——
 * 这是拿「要不要慢」换「双击能不能用」，由用户自己选。
 *
 * ## 帧去重与「真双击」的区分
 *
 * 一次按压车机会连发几帧（两个 action 拼写各发一遍）。
 * 相隔不到 [MIN_DOUBLE_GAP_MS] 的两次同值帧一律当**同一次按压**的重复帧丢掉；
 * 人手双击的间隔通常 120~300ms，落在 [MIN_DOUBLE_GAP_MS] 与窗口之间。
 *
 * > ⚠️ 这个下限是**估的**，不是实车量出来的：手上没有这台车的真实帧间隔。
 * > 实车如果出现「按一下就被判成双击」，把这个值往上抬；
 * > 如果双击很难成立，往下压。设置页的「最近按键」会带上两次按键的间隔。
 */
object LeapKeyGesture {

    /**
     * 双击判定窗口（毫秒）。
     *
     * 与 `KeyGesture.DOUBLE_WINDOW_MS` / `OemKeyGesture.DOUBLE_WINDOW_MS` 对齐：
     * 同一个用户、同一只手，手势窗口不该因为走哪条通路而变。
     */
    const val DOUBLE_WINDOW_MS = 380L

    /** 小于这个间隔的两次同值帧 = 同一次按压的重复帧。 */
    const val MIN_DOUBLE_GAP_MS = 130L

    /**
     * 双击成立后的**短路锁**（毫秒）。
     *
     * 挡住「一次按压连发多帧、被当成连续双击」的情况：
     * 没有它，一次按压的 3 帧会判出 2 次双击，动作执行两遍。
     */
    const val DOUBLE_LOCKOUT_MS = 600L

    /** 一次按下之后的判定结果。 */
    enum class Step {
        /** 这个槽位没配双击动作 ⇒ 立刻投递单击，零延迟。 */
        PASS_SINGLE,

        /** 配了双击动作 ⇒ 单击先挂起，等窗口到期再投递。 */
        HOLD_SINGLE,

        /** 双击成立 ⇒ 取消挂起的单击，执行双击动作。 */
        FIRE_DOUBLE,

        /** 重复帧 / 双击后的连发 ⇒ 什么都不做。 */
        SWALLOW,
    }

    /**
     * 一个按键的手势机（**一个实例管一个键**）。
     *
     * 纯状态机，时间由调用方传进来 ⇒ 单测可以随便喂时间，不用 sleep。
     */
    class Machine(
        private val windowMs: Long = DOUBLE_WINDOW_MS,
        private val minGapMs: Long = MIN_DOUBLE_GAP_MS,
        private val lockoutMs: Long = DOUBLE_LOCKOUT_MS,
    ) {
        /** 挂起中的单击时刻（0 = 没有挂起的单击）。 */
        private var pendingAt = 0L

        /** 最近一次双击成立的时刻（0 = 还没成立过）。 */
        private var lastDoubleAt = 0L

        /** 是否有挂起待发的单击。 */
        val isPending: Boolean get() = pendingAt != 0L

        /**
         * 收到一帧「按了一下」。
         *
         * @param hasDouble 该槽位是否配了双击动作（false ⇒ 立刻放行单击）
         */
        fun onPress(now: Long, hasDouble: Boolean): Step {
            if (!hasDouble) {
                // 关掉双击动作后，挂起的那次单击不能再冒出来。
                pendingAt = 0L
                return Step.PASS_SINGLE
            }
            if (lastDoubleAt != 0L && now - lastDoubleAt < lockoutMs) return Step.SWALLOW
            if (pendingAt != 0L) {
                val gap = now - pendingAt
                if (gap < minGapMs) return Step.SWALLOW
                if (gap <= windowMs) {
                    pendingAt = 0L
                    lastDoubleAt = now
                    return Step.FIRE_DOUBLE
                }
                // 超过窗口：上一帧的单击早该发了（调用方漏了超时），这里补发由调用方处理。
            }
            pendingAt = now
            return Step.HOLD_SINGLE
        }

        /**
         * 窗口到期时调用。
         *
         * @return true = 现在该发单击了
         */
        fun onTimeout(now: Long): Boolean {
            if (pendingAt == 0L) return false
            if (now - pendingAt < windowMs) return false
            pendingAt = 0L
            return true
        }

        /** 收掉挂起状态（开关变化 / 执行端销毁时用）。 */
        fun reset() {
            pendingAt = 0L
            lastDoubleAt = 0L
        }
    }
}
