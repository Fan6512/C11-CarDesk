package com.cardesk.launcher.vehicle.leap

import com.cardesk.launcher.core.Prefs
import com.cardesk.launcher.core.SceneQuickControls
import com.cardesk.launcher.core.log.LogTags
import com.cardesk.launcher.core.log.Logx

/**
 * 「快捷车控」里**纯广播类**动作的统一执行器（2.0.20）。
 *
 * ## 为什么要单独抽出来
 *
 * 这批动作（灯光 / 驾驶模式 / 场景 / 童锁 / 原车氛围灯 / 行人警示 / 回桌面 / 风量步进 /
 * 空调面板）三条入口都要用：
 * 1. 桌面「快捷车控」卡片的按键；
 * 2. **Dock 槽位**里的按键（Dock 是常驻悬浮窗，不能为了按一个车控键把桌面拉到前台）；
 * 3. 设置页那张 32 键面板。
 *
 * 它们同进程、同通道、同一套「车机不回执 → 只能记最后发过的值」的语义，
 * 抄三份必然三处不一致，所以只留这一个实现。
 *
 * ## 调用约定
 *
 * [run] **会阻塞**（`settings put` 兜底时可能占住 shell 几百毫秒），
 * 调用方必须在后台线程调，回调 toast 再自己 post 回主线程。
 *
 * ## 状态语义
 *
 * - `TOGGLE`：先按 [SceneQuickControls.isOn] 取反并**乐观落盘**（界面立刻亮），
 *   下发失败再回滚 —— 不假装成功；
 * - `RADIO`：直接记成选中项（同一 `group` 互斥）；
 * - `MOMENT`：只下发，不记状态。
 */
object CarCtlRunner {

    /** 一次下发的结果。 */
    data class Outcome(val ok: Boolean, val message: String)

    /**
     * 执行一项车控。
     *
     * @param prefs 读写状态用（`car_ctl_*` 键，与设置页面板共用）
     * @param id [SceneQuickControls.ALL] 里的车控 ID
     * @return 是否下发成功 + 给用户的一句话
     */
    fun run(prefs: Prefs, id: String): Outcome {
        val def = SceneQuickControls.defOf(id)
            ?: return Outcome(false, "未知的车控项：$id")
        val isToggle = def.kind == SceneQuickControls.Kind.TOGGLE
        val isRadio = def.kind == SceneQuickControls.Kind.RADIO
        // 第三百二十一轮：算目标值前先清掉 1.5s 状态缓存 ——
        // 连点两下车窗锁 / 空调时，旧缓存会让第二次也按第一次的旧值取反，方向反掉。
        if (isToggle) LeapStates.invalidate()
        val target = if (isToggle) !SceneQuickControls.isOn(prefs, id) else true

        // 乐观落盘：卡片 / Dock 上的按键先亮，用户不用等广播往返。
        if (isToggle) prefs.setCtlBool(id, target)
        if (isRadio) prefs.setCtlString(SceneQuickControls.radioKey(def.group), id)

        var ok = runCatching { send(id, target, prefs) }.getOrDefault(false)

        // 2.0.23：能回读的项下发后**等状态键跟上**再判成败。
        // 车机不回执广播，唯一可信的证据就是 Settings.Global 里的状态位；
        // 回读不到（null）说明这项压根没有可读状态，那就以「已投递」为准。
        // 第三百二十一轮：settings 落地有延迟，单次 500ms 回读会把已生效的项误判失败回滚；
        // 最多读 3 次（间隔 250ms，照作者 setVerified 的口径）。
        if (ok && isToggle) {
            LeapStates.invalidate()
            var real: Boolean? = null
            for (i in 0 until 3) {
                Thread.sleep(if (i == 0) 300L else 250L)
                real = LeapStates.of(id)
                if (real == null || real == target) break
            }
            if (real != null && real != target) {
                Logx.w(
                    LogTags.VEHICLE, "车控下发后回读不一致",
                    "id" to id, "want" to target, "real" to real,
                )
                ok = false
            }
        }

        if (!ok) {
            if (isToggle) prefs.setCtlBool(id, !target)
            if (isRadio) prefs.setCtlString(SceneQuickControls.radioKey(def.group), "")
        }

        Logx.event(
            LogTags.HVAC,
            "快捷车控下发",
            "id" to id,
            "ok" to ok,
            "on" to target,
            "io" to LeapIo.statusLine(),
        )
        val message = if (ok) {
            "「${def.label}」已生效"
        } else {
            "「${def.label}」没有生效（${LeapIo.shortLine()}）"
        }
        return Outcome(ok, message)
    }

    /** 真下发（后台线程）。清单里凡是「走广播」的项都在这里。 */
    private fun send(id: String, on: Boolean, prefs: Prefs): Boolean {
        val q = SceneQuickControls
        return when (id) {
            q.LIGHT_LOW -> LeapActuator.light(LeapSpec.EXTRA_LOW_BEAM, on)
            q.LIGHT_HIGH -> LeapActuator.light(LeapSpec.EXTRA_HIGH_BEAM, on)
            q.LIGHT_FOG_FRONT -> LeapActuator.light(LeapSpec.EXTRA_FRONT_FOG, on)
            q.LIGHT_FOG_REAR -> LeapActuator.light(LeapSpec.EXTRA_REAR_FOG, on)
            q.LIGHT_POSITION -> LeapActuator.light(LeapSpec.EXTRA_POSITION_LIGHT, on)
            q.LIGHT_AUTO -> LeapActuator.light(LeapSpec.EXTRA_AUTO_LIGHT, true)
            q.LIGHT_OFF -> LeapActuator.light(LeapSpec.EXTRA_ALL_LIGHT_OFF, true)

            q.MODE_COMFORT -> LeapActuator.driverMode(LeapSpec.MODE_COMFORT)
            q.MODE_SPORT -> LeapActuator.driverMode(LeapSpec.MODE_SPORT)
            q.MODE_CUSTOM -> LeapActuator.driverMode(LeapSpec.MODE_CUSTOM)
            q.MODE_EXTREME -> LeapActuator.driverMode(LeapSpec.MODE_EXTREME)
            q.MODE_ECO -> LeapActuator.driverMode(LeapSpec.MODE_ECO)

            q.SCENE_GUARD -> LeapActuator.scene(LeapSpec.EXTRA_GUARD, on)
            q.SCENE_REST -> LeapActuator.scene(LeapSpec.EXTRA_REST, on)
            q.SCENE_EXPERIENCE -> LeapActuator.scene(LeapSpec.EXTRA_EXPERIENCE, on)
            q.SCENE_CAMPING -> LeapActuator.scene(LeapSpec.EXTRA_CAMPING, on)
            q.SCENE_POWER_SAVE -> LeapActuator.scene(LeapSpec.EXTRA_POWER_SAVE, on)
            q.SCENE_SENTINEL -> LeapActuator.scene(LeapSpec.EXTRA_SENTINEL, on)

            q.CHILD_LOCK -> LeapActuator.childLock(on)
            q.AMBIENT_LIGHT -> LeapActuator.setAmbient(on)
            q.PEDESTRIAN -> LeapActuator.pedestrian(on)
            q.BACK_HOME -> LeapIo.broadcastRaw(LeapSpec.ACT_BACK_HOME)
            q.AC_PANEL -> LeapActuator.openAcPage()

            // 2.0.23：车窗锁 / 后备箱改走广播与语义通道（免权限），
            // 原来那条属性 / BCM 写入通道留着当兜底（见 LeapActuator）。
            q.WINDOW_LOCK -> LeapActuator.windowLock(on)
            q.TRUNK -> LeapActuator.trunk(on)
            q.STEER_HEAT -> LeapActuator.steerHeat(on)

            // 2.0.23：后视镜 / 雨刷 / 座椅页，都是车友验证过的免权限通道
            q.MIRROR_FOLD -> LeapActuator.mirrorFold(on)
            q.MIRROR_HEAT -> LeapActuator.mirrorHeat(on)
            q.WIPER_MAINT -> LeapActuator.wiperMaintenance(on)
            q.SEAT_PAGE -> LeapActuator.openSeatPage()

            q.FAN_UP, q.FAN_DOWN -> {
                val delta = if (id == q.FAN_UP) 1 else -1
                val next = (prefs.ctlInt("fan", 3) + delta).coerceIn(0, 7)
                val ok = LeapActuator.setFan(next)
                if (ok) prefs.setCtlInt("fan", next)
                ok
            }

            else -> false
        }
    }

    /** 该 ID 是否由本执行器负责（其余走 `VehicleController` 的那套真实状态通道）。 */
    fun handles(id: String): Boolean = SceneQuickControls.defOf(id)?.let {
        it.glyph != null && it.kind != SceneQuickControls.Kind.LEVEL
    } ?: false

}
