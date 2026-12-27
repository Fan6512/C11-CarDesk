package com.cardesk.launcher.blind

/**
 * 打灯补盲的**窗口显隐状态机**（纯逻辑，无 Android 依赖，可 JVM 单测）。
 *
 * 规则来自对《乐盯补盲助手》界面文案与行为的整理（`docs/06` §5）：
 *
 * 1. 总开关关闭 → 两侧立即隐藏并清空所有待执行延时；
 * 2. **让位优先级最高**（立即隐藏、不延时）：倒挡 `R`（倒车画面优先）、原厂 360 正在显示
 *    （`oem360Visible`）、开启「P 挡释放」且当前 `P` 挡、总开关关闭；
 *    未知/陈旧安全信号、未获本次授权、资源归属无法确认、无新鲜帧时也立即隐藏。
 * 3. 否则按需求决定每侧是否该显示：
 *    - 左转向灯 → 左侧；右转向灯 → 右侧；双闪 → 两侧；
 *    - 「常显」（`alwaysShow`）或「窄路辅助」（`narrowMode`）→ 两侧都要；
 * 4. 从「不需要」变为「需要」：等 `showDelayMs`（0~3000ms，可调「延时显示」）后显示，
 *    期间若又不想要了则取消（不会闪一下）；
 * 5. 从「需要」变为「不需要」：等 `offDelayMs`（「熄灯收起」延时）后隐藏，
 *    期间若又需要了则取消隐藏（保持显示，不重建窗口）；
 * 6. 重复喂入同一状态不会产生任何命令（天然去重，调用方可按帧/按信号回调反复调用）。
 *
 * 所有时间都是调用方传入的单调毫秒（`SystemClock.elapsedRealtime()`），本类不读时钟。
 */
object BlindSpotPolicy {

    const val SIDE_LEFT = 0
    const val SIDE_RIGHT = 1
    const val SIDE_COUNT = 2

    /** 打灯后延时显示上限（界面 0~3 秒）。 */
    const val MAX_SHOW_DELAY_MS = 3_000

    /** 熄灯收起延时上限（留 5 秒余量，界面默认通常 0~2 秒）。 */
    const val MAX_OFF_DELAY_MS = 5_000

    /**
     * 一次决策输入。
     *
     * @param masterEnabled 「打灯补盲」总开关
     * @param leftTurn 左转向灯亮
     * @param rightTurn 右转向灯亮
     * @param gear 当前挡位 `D`/`R`/`N`/`P`；未知或非枚举值立即让位
     * @param oem360Visible 原厂 360 当前正在显示；null = 未核实，立即让位
     * @param userAuthorized 本次会话已获用户显式授权；不得依据历史持久化设置或安装状态推断
     * @param safetyEvidenceCurrent 调用方已核实本次转向、挡位及原厂相机/录像优先信号仍新鲜且可用
     * @param resourceOwnershipConfirmed 调用方已核实本次会话的视频资源归属，未占用原厂资源
     * @param frameCurrent 当前会话的视频帧新鲜、可显示；旧帧、断流、未知均为 false
     *
     * 本类只计算逻辑命令，不获权、取流、开窗或释放实际资源。目前没有真实运行时调用方。
     * @param alwaysShow 「左右常显」
     * @param narrowMode 「窄路辅助」：左右前轮附近同时预览
     * @param pGearRelease 「P 挡释放补盲视频」
     * @param showDelayMs 打灯后延时显示（0~[MAX_SHOW_DELAY_MS]）
     * @param offDelayMs 熄灯后延时收起（0~[MAX_OFF_DELAY_MS]）
     */
    data class Input(
        val masterEnabled: Boolean,
        val leftTurn: Boolean,
        val rightTurn: Boolean,
        val gear: Char?,
        val oem360Visible: Boolean?,
        val userAuthorized: Boolean = false,
        val safetyEvidenceCurrent: Boolean = false,
        val resourceOwnershipConfirmed: Boolean = false,
        val frameCurrent: Boolean = false,
        val alwaysShow: Boolean = false,
        val narrowMode: Boolean = false,
        val pGearRelease: Boolean = true,
        val showDelayMs: Int = 0,
        val offDelayMs: Int = 0,
    )

    /** 需要执行的动作（每侧同一时刻最多一条）。 */
    enum class Command {
        SHOW_LEFT,
        SHOW_RIGHT,
        HIDE_LEFT,
        HIDE_RIGHT,
    }

    /**
     * 状态机。**非线程安全**：调用方保证在同一线程（如主线程 / 信号回调线程）串行调用 [update]。
     */
    class Engine {

        private val shown = BooleanArray(SIDE_COUNT)
        private val showAt = LongArray(SIDE_COUNT) { PENDING_NONE }
        private val hideAt = LongArray(SIDE_COUNT) { PENDING_NONE }

        /** 当前某侧窗口是否处于显示状态。 */
        fun isShown(side: Int): Boolean = side in 0 until SIDE_COUNT && shown[side]

        /** 是否有一个待执行的延时显示（排障/界面提示用）。 */
        fun hasPendingShow(side: Int): Boolean = side in 0 until SIDE_COUNT && showAt[side] != PENDING_NONE

        /** 是否有一个待执行的延时收起。 */
        fun hasPendingHide(side: Int): Boolean = side in 0 until SIDE_COUNT && hideAt[side] != PENDING_NONE

        /** 清空状态并返回隐藏命令。调用方仍须独立关闭实际窗口和资源，不能仅依赖逻辑状态。 */
        fun reset(): List<Command> {
            val commands = ArrayList<Command>(SIDE_COUNT)
            for (i in 0 until SIDE_COUNT) {
                if (shown[i]) commands.add(hideCommand(i))
                shown[i] = false
                showAt[i] = PENDING_NONE
                hideAt[i] = PENDING_NONE
            }
            return commands
        }

        /**
         * 喂入当前状态与时间，返回本次应执行的命令（可能为空）。
         *
         * 幂等：相同输入、相同时间重复调用，第二次返回空列表。
         */
        fun update(input: Input, nowMs: Long): List<Command> {
            val commands = ArrayList<Command>(2)
            val showDelay = input.showDelayMs.coerceIn(0, MAX_SHOW_DELAY_MS).toLong()
            val offDelay = input.offDelayMs.coerceIn(0, MAX_OFF_DELAY_MS).toLong()

            val knownGear = when (input.gear) {
                'P', 'R', 'N', 'D' -> true
                else -> false
            }
            val suppress = !input.masterEnabled ||
                !input.userAuthorized ||
                !input.safetyEvidenceCurrent ||
                !input.resourceOwnershipConfirmed ||
                !input.frameCurrent ||
                !knownGear ||
                input.gear == 'R' ||
                input.oem360Visible != false ||
                (input.pGearRelease && input.gear == 'P')

            for (side in 0 until SIDE_COUNT) {
                if (suppress) {
                    showAt[side] = PENDING_NONE
                    hideAt[side] = PENDING_NONE
                    if (shown[side]) {
                        shown[side] = false
                        commands.add(hideCommand(side))
                    }
                    continue
                }

                val wanted = when (side) {
                    SIDE_LEFT -> input.leftTurn || input.alwaysShow || input.narrowMode
                    else -> input.rightTurn || input.alwaysShow || input.narrowMode
                }

                if (wanted) {
                    hideAt[side] = PENDING_NONE
                    if (shown[side]) {
                        showAt[side] = PENDING_NONE
                        continue
                    }
                    if (showAt[side] == PENDING_NONE) {
                        showAt[side] = nowMs + showDelay
                    }
                    if (nowMs >= showAt[side]) {
                        shown[side] = true
                        showAt[side] = PENDING_NONE
                        commands.add(showCommand(side))
                    }
                } else {
                    showAt[side] = PENDING_NONE
                    if (!shown[side]) continue
                    if (hideAt[side] == PENDING_NONE) {
                        hideAt[side] = nowMs + offDelay
                    }
                    if (nowMs >= hideAt[side]) {
                        shown[side] = false
                        hideAt[side] = PENDING_NONE
                        commands.add(hideCommand(side))
                    }
                }
            }
            return commands
        }

        private fun showCommand(side: Int): Command =
            if (side == SIDE_LEFT) Command.SHOW_LEFT else Command.SHOW_RIGHT

        private fun hideCommand(side: Int): Command =
            if (side == SIDE_LEFT) Command.HIDE_LEFT else Command.HIDE_RIGHT

        private companion object {
            const val PENDING_NONE = -1L
        }
    }
}
