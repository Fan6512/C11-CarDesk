package com.cardesk.launcher.vehicle.leap

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import com.cardesk.launcher.core.log.LogTags
import com.cardesk.launcher.core.log.Logx
import org.json.JSONObject

/**
 * 零跑车控的**三条真实通道**（2.0.23，照车友全功能桌面 `com.car.leaptool` 移植）。
 *
 * ## 为什么之前的写法控不动
 *
 * 我们 2.0.20 / 2.0.21 把「温度 / 风量 / 内循环 / 座椅 / 氛围灯」全塞进了
 * `Settings.Global.putString`。那是一条**要 `WRITE_SECURE_SETTINGS`** 的路，
 * 普通 App 写不进去，所以界面上点了没反应。车友那版一条权限都不多要，
 * 靠的是下面三条**广播/服务**通道：
 *
 * | # | 通道 | 用来做什么 | 权限 |
 * |---|---|---|---|
 * | 1 | `com.leapmotor.speech.tocarcontrol` + `type`/`state` | 灯光、场景、驾驶模式、车窗锁、后视镜折叠、雨刷维护、行人警示、座椅页、空调开关 | 无 |
 * | 2 | `com.iflytek.autofly.handMessage`（点名组件）传 JSON | 语义类：空调开关、主副驾温度、座椅加热/通风、后窗除霜、后视镜加热、儿童锁、后备箱 | 无 |
 * | 3 | `startService` 到 Kanzi 车控服务 | 主驾温度（`type=MainTemp`, `state=℃×2`） | 无 |
 *
 * 三条都发完就**真的发出去了**，但车机不回执，所以「有没有生效」只能靠
 * [LeapStates] 回读状态键来判断 —— 能读到的就回读，读不到的就不假装成功。
 */
object SpeechCtl {

    /** 结果：是否已投递 + 给人看的一句话。 */
    data class Sent(val delivered: Boolean, val reason: String = "",
                    val outcome: WriteOutcome = if (delivered) WriteOutcome.ACCEPTED else WriteOutcome.NOT_DISPATCHED) {
        val canFallback: Boolean get() = outcome.canFallback
    }

    private fun WriteOutcome.sent(): Sent = Sent(accepted, when (this) {
        WriteOutcome.ACCEPTED -> "已投递，效果待确认"
        WriteOutcome.NOT_DISPATCHED -> "未选择可用通道"
        WriteOutcome.DENIED -> "通道授权被拒绝"
        WriteOutcome.UNCONFIRMED -> "投递结果未确认"
    }, this)

    private fun shellReceipt(result: LeapShell.Result, marker: (String) -> Boolean): WriteOutcome =
        if (result.outcome != WriteOutcome.ACCEPTED) result.outcome
        else if (marker(result.out)) WriteOutcome.ACCEPTED else WriteOutcome.UNCONFIRMED

    private fun failed(t: Throwable): Sent =
        (if (t is SecurityException || t.cause is SecurityException) WriteOutcome.DENIED
        else WriteOutcome.UNCONFIRMED).sent()

    private fun app(): Context? = LeapIo.appContext()

    // ---------------------------------------------------------------- ⓪ shell 优先（2.0.25）

    /**
     * 用本地 adb shell（uid=2000）执行 `am broadcast`。
     *
     * ## 为什么必须加这一层
     *
     * 2.0.23 我们照车友的写法直接 `sendBroadcast`，实车反馈「很多车控还是点不动」。
     * 原因在**发送方身份**：车友那份 APK 是厂商授权包（带平台签名 / 特权授权），
     * 能过零跑那些 receiver 的签名级权限校验；我们普通 App 发出去的同一条广播
     * 到了接收端被判权限不足，静默丢弃 —— 而 `sendBroadcast` 永远不抛异常，
     * 所以我们这边看起来「已投递」。
     *
     * 车机上 `shell` 用户（uid=2000）权限比普通 App 高得多，`am broadcast`
     * 用它的身份重发一次，就能过校验。实测这台车 `shell uid=2000` 是通的
     * （设置页 ADB 显示已连接），所以这条路可用。
     *
     * @return true = shell 回执里有 `Broadcast completed`
     */
    private fun amBroadcast(args: String): WriteOutcome {
        // 统一走 [LeapShell]：已连的 ADB 或权限底座命令泵（uid=0），绝不主动连 5555。
        // 第318轮：底座泵一次 6~20 秒，旧代码 6 秒超时把「行人警示音」等命令全判失败了。
        val result = runCatching { LeapShell.runResult("am broadcast $args", 12_000, allowBridge = false) }.getOrElse { return WriteOutcome.UNCONFIRMED }
        val outcome = shellReceipt(result) { it.contains("Broadcast completed") }
        if (outcome.accepted) {
            LeapIo.noteBroadcast(LeapIo.Path.ADB)
            Logx.event(LogTags.VEHICLE, "车控广播(shell)", "args" to args.take(60))
        }
        return outcome
    }

    /**
     * 第320轮：`state` 走 **int** 的广播（`--ei state N`）。
     *
     * `tocarcontrol` / `toairconditioner` / `tosettings` 的接收方按 `getIntExtra("state", 0)`
     * 取状态（作者仓库 `VehicleController.sendLegacy` 与 `BootAutomationService` 的实测命令都是
     * `--ei state`）。之前这里一律走 `--es state`（字符串），「开 = 1」到接收方变成默认值 0，
     * 表现就是行人警示 / 灯光「只能关不能开」或干脆没反应。
     */
    private fun amBroadcastInt(action: String, type: String, state: Int): WriteOutcome {
        val result = runCatching {
            LeapShell.runResult("am broadcast -a $action --es type ${q(type)} --ei state $state", 12_000, allowBridge = false)
        }.getOrElse { return WriteOutcome.UNCONFIRMED }
        val outcome = shellReceipt(result) { it.contains("Broadcast completed") }
        if (outcome.accepted) {
            LeapIo.noteBroadcast(LeapIo.Path.ADB)
            Logx.event(LogTags.VEHICLE, "车控广播(shell, int)", "action" to action, "type" to type, "state" to state)
        }
        return outcome
    }

    /** shell 不可用/未回执时给人看的原因（面板与自动任务日志共用）。 */
    private fun notDelivered(detail: String = ""): String {
        val base = when {
            LeapShell.available() -> "shell 未回执（am broadcast 未完成）"
            else -> "静默 ADB 未连接（设置→ADB 调试→点「连接并授权」）"
        }
        return if (detail.isEmpty()) base else "$base：$detail"
    }

    /** `am startservice`（Kanzi 温度服务）。 */
    private fun amStartService(args: String): WriteOutcome {
        val result = runCatching { LeapShell.runResult("am startservice $args", 12_000, allowBridge = false) }.getOrElse { return WriteOutcome.UNCONFIRMED }
        return shellReceipt(result) { it.contains("Starting service") || it.contains("Service started") }
    }

    /** shell 里拼 `--es` 参数时把值包成单引号（JSON 里有双引号，不能再用双引号包）。 */
    private fun q(value: String): String = "'" + value.replace("'", "") + "'"


    // ---------------------------------------------------------------- ① type/state 广播

    /**
     * `tocarcontrol` / `toairconditioner` / `tosettings` 这一族：
     * `Intent(action).putExtra("type", 类型).putExtra("state", 值)`。
     *
     * 三个 action 的接收者是系统语音服务（显式注册、有系统权限），
     * 普通 App 直接 `sendBroadcast` 就能投进去 —— 车友那版就是这么写的。
     *
     * 第320轮：`state` 用 **int**（`--ei` / `putExtra(Int)`）。接收方按 `getIntExtra` 取，
     * 传字符串时非 0 状态读不出来（「行人警示开」失效的直接原因）。
     */
    fun send(action: String, type: String, state: Int): Sent {
        // ① shell 身份优先（过车机 receiver 的权限校验，有回执可确认）
        val shell = amBroadcastInt(action, type, state)
        if (shell.accepted) {
            Logx.event(LogTags.VEHICLE, "车控广播(shell)", "action" to action, "type" to type, "state" to state)
            return shell.sent()
        }
        if (!shell.canFallback) return shell.sent()
        val ctx = app() ?: return Sent(false, "未初始化")
        return try {
            ctx.sendBroadcast(
                Intent(action)
                    .putExtra("type", type)
                    .putExtra("state", state),
            )
            LeapIo.noteBroadcast(LeapIo.Path.DIRECT)
            Logx.event(LogTags.VEHICLE, "车控广播(直发)", "action" to action, "type" to type, "state" to state)
            WriteOutcome.ACCEPTED.sent()
        } catch (t: Throwable) {
            Logx.w(LogTags.VEHICLE, "车控广播失败", "action" to action, "type" to type, "err" to t.message)
            failed(t)
        }
    }

    /**
     * 同族广播但 `state` 传**字符串**（`--es`）。
     *
     * 原车有几处接收者是按 `getStringExtra("state")` 取的（Kanzi 的 `MainTemp`、
     * 面板类 `AirTemp` / `AirSeat` 的入口就是），传 int 会被当 0，所以这类动作必须走这里。
     */
    fun sendText(action: String, type: String, state: String): Sent {
        // ① 先用 shell 身份重发（这条才过得了车机 receiver 的权限校验）
        val shell = amBroadcast("-a $action --es type ${q(type)} --es state ${q(state)}")
        if (shell.accepted) {
            Logx.event(LogTags.VEHICLE, "车控广播(shell)", "action" to action, "type" to type, "state" to state)
            return shell.sent()
        }
        if (!shell.canFallback) return shell.sent()
        val ctx = app() ?: return Sent(false, "未初始化")
        return try {
            ctx.sendBroadcast(
                Intent(action)
                    .putExtra("type", type)
                    .putExtra("state", state),
            )
            LeapIo.noteBroadcast(LeapIo.Path.DIRECT)
            Logx.event(LogTags.VEHICLE, "车控广播(直发 str)", "action" to action, "type" to type, "state" to state)
            WriteOutcome.ACCEPTED.sent()
        } catch (t: Throwable) {
            Logx.w(LogTags.VEHICLE, "车控广播失败", "action" to action, "type" to type, "err" to t.message)
            failed(t)
        }
    }

    /** `tocarcontrol` 快捷入口。 */
    fun car(type: String, state: Int): Sent = send(LeapSpec.ACT_CAR, type, state)

    /** `tocarcontrol`，`state` 传字符串（面板类动作）。 */
    fun carText(type: String, state: String): Sent = sendText(LeapSpec.ACT_CAR, type, state)

    /** `tosettings`（WiFi / 蓝牙 / 深浅色）。 */
    fun settings(type: String, state: Int): Sent = send(LeapSpec.ACT_SETTINGS, type, state)

    // ---------------------------------------------------------------- ② 讯飞语义 JSON

    /**
     * 语义通道：投给讯飞语音服务的 `HandPlatformMessageReceiver`。
     *
     * JSON 结构（缺一个字段车机就不理）：
     * ```
     * { "semantic": { "name": 功能中文名, "mode": 子模式, "operation": OPEN/CLOSE/SET,
     *                 "service": "AIR_CONTROL" | "CAR_CONTROL" },
     *   "focus": "airControl" | "carControl",
     *   "messageType": "REQUEST", "needResponse": "YES", "operationApp": "speech",
     *   "protocolId": 0, "requestCode": "10039", "statusCode": 0, "version": "v1.0" }
     * ```
     *
     * 第三百二十一轮修（对齐作者 `VehicleController.sendVoice` / `buildPayload`）：
     * 1. **`semantic.service` 必须带**（`airControl → AIR_CONTROL`、`carControl → CAR_CONTROL`）——
     *    之前 2026-12-11 重写时被误删，`LeapSpec.SVC_AIR/SVC_CAR` 常量一直没被用上；
     * 2. 广播必须带 **action** `com.iflytek.autofly.handMessage` + **`-p` 包名**
     *    （旧 shell 命令只写了 `-n` 组件、没有 action，`am broadcast` 构造出的 Intent action 为空）；
     * 3. `requestCode` 与作者一致固定用 `"10039"`（避免有些固件按整数解析 UUID 失败）。
     *
     * @param name 功能中文名（[LeapSpec.NAME_*]），车机按这个匹配功能，差一个字都不认
     * @param operation [LeapSpec.OP_OPEN] / [LeapSpec.OP_CLOSE] / [LeapSpec.OP_SET]
     * @param focus [LeapSpec.FOCUS_AIR] / [LeapSpec.FOCUS_CAR]
     * @param semanticExtra 额外字段：温度 `temperature`、座位方向 `direction`、模式 `mode`
     */
    fun semantic(
        name: String,
        operation: String,
        focus: String,
        semanticExtra: Map<String, String> = emptyMap(),
    ): Sent {
        val ctx = app() ?: return Sent(false, "未初始化")
        val service = if (focus == LeapSpec.FOCUS_AIR) LeapSpec.SVC_AIR else LeapSpec.SVC_CAR
        val json = JSONObject().apply {
            put(
                "semantic",
                JSONObject().apply {
                    // 空调类语义在官方 commands.json 里**本来就没有 `name`**
                    // （只有 operation + mode / fan_speed / temperature）；
                    // 调用方传空串表示按原样不带 name，避免多一个字段匹配不上。
                    if (name.isNotEmpty()) put("name", name)
                    // `mode` 只在**调用方明确给了**的时候才带。
                    // 2026-12-11 修：以前这里缺省填 name，等于给每条命令都加了个
                    // 原文里没有的字段 —— 车机按 (name, mode) 匹配功能，
                    // 多出来一个 mode 反而可能匹配不上（座椅就是这么被写坏的）。
                    semanticExtra["mode"]?.let { put("mode", it) }
                    put("operation", operation)
                    // service 是语音服务路由功能域（空调 / 车身）的必填字段。
                    put("service", service)
                    semanticExtra.forEach { (k, v) -> if (k != "mode") put(k, v) }
                },
            )
            put("focus", focus)
            put("messageType", "REQUEST")
            put("needResponse", "YES")
            put("operationApp", "speech")
            put("protocolId", 0)
            put("requestCode", "10039")
            put("statusCode", 0)
            put("version", "v1.0")
        }.toString()
        return try {
            // ① shell 身份优先（与作者 sendVoice 完全一致：-a action + -p 包名）
            val shell = amBroadcast("-a ${LeapSpec.ACT_HAND} -p ${LeapSpec.PKG_SPEECH} --es value ${q(json)}")
            if (shell.accepted) {
                Logx.event(
                    LogTags.VEHICLE, "车控语义(shell)",
                    "name" to name, "op" to operation, "focus" to focus, "service" to service,
                    "payload" to json,
                )
                return shell.sent()
            }
            if (!shell.canFallback) return shell.sent()
            // ② 直发兜底：同样要带 action + 包名（旧版 setComponent 只在点名组件时有效）
            ctx.sendBroadcast(
                Intent(LeapSpec.ACT_HAND)
                    .setPackage(LeapSpec.PKG_SPEECH)
                    .putExtra("value", json),
            )
            LeapIo.noteBroadcast(LeapIo.Path.DIRECT)
            Logx.event(
                LogTags.VEHICLE, "车控语义(直发)",
                "name" to name, "op" to operation, "focus" to focus, "service" to service,
                "payload" to json,
            )
            Sent(true)
        } catch (t: Throwable) {
            Logx.w(LogTags.VEHICLE, "车控语义失败", "name" to name, "err" to t.message)
            failed(t)
        }
    }

    // ---------------------------------------------------------------- ③ Kanzi 温度服务

    /**
     * 主驾温度：原车 Kanzi 车控服务的 `startService`。
     *
     * 车机温度是 **0.5℃ 编码**（26℃ → 52），且 `state` 要传**字符串**，
     * 传 int 会被它当 0 处理（点了没反应）。返回 null 说明这个服务不存在，
     * 那就退到语义通道。
     */
    fun mainTemp(celsius: Int): Sent {
        val raw = (celsius * 2).toString()
        val sent = kanziService("MainTemp", raw)
        if (sent.delivered) Logx.event(LogTags.VEHICLE, "车控温度服务", "celsius" to celsius)
        return sent
    }

    /**
     * 向原车 Kanzi 车控服务投一条 `type` / `state`（**这是原车面板的真正入口**）。
     *
     * ## 为什么面板必须走它（2026-12-14）
     *
     * 车机自己的日志把链路写得明明白白：
     *
     * ```
     * LPSysUI.Utils      getCarControlIntent type=AirTemp state=1
     * E/C11CarControl    recv systemUIControl : AirTemp 1
     * C11CarControl202008.startAirConditioner:4432  →  startForegroundService
     * ```
     *
     * 也就是说：**空调面板是 Kanzi 那个 Service 在它的 handler（`$2.handleMessage`）
     * 里自己 `startForegroundService` 拉起来的**；而 `Settings.Global.strCar100006`
     * 只是 LPSysUI 自己那份 dock 空调页的显示状态位。
     *
     * 2.0.60 之前我们只写 `strCar100006`，面板当然「反复点都不出来」——
     * 偶尔出来一下，是 LPSysUI 那个 observer 顺手碰上了。座椅面板同理（`AirSeat`）。
     *
     * `state` 必须是**字符串**：Kanzi 那边按 `getStringExtra` 取，传 int 会被当 0
     * （2.0.23 调温失效就是这么踩的）。
     */
    fun kanziService(type: String, state: String): Sent {
        val ctx = app()
        // ① shell 身份优先（system uid 的 service 会校验调用方）
        val shell = amStartService(
                "-n ${LeapSpec.PKG_KANZI}/${LeapSpec.CLS_KANZI} --es type ${q(type)} --es state ${q(state)}",
            )
        if (shell.accepted) {
            Logx.event(LogTags.VEHICLE, "车控服务(shell)", "type" to type, "state" to state)
            return shell.sent()
        }
        if (!shell.canFallback) return shell.sent()
        if (ctx == null) return Sent(false, "未初始化")
        return try {
            val started = ctx.startService(
                Intent().apply {
                    component = ComponentName(LeapSpec.PKG_KANZI, LeapSpec.CLS_KANZI)
                    putExtra("type", type)
                    putExtra("state", state)
                },
            )
            if (started == null) {
                Sent(false, "原车车控服务不可用")
            } else {
                Logx.event(LogTags.VEHICLE, "车控服务", "type" to type, "state" to state)
                Sent(true)
            }
        } catch (t: Throwable) {
            Logx.w(LogTags.VEHICLE, "车控服务失败", "type" to type, "err" to t.message)
            failed(t)
        }
    }
}
