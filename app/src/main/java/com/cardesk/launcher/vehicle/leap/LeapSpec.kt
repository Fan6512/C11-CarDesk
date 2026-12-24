package com.cardesk.launcher.vehicle.leap

/**
 * 零跑 C11 车控接口清单。
 *
 * 全部照抄开源项目 `Mariobolo/c11assistant`（《C11车机控制接口文档》 +
 * `C11CarControlManager` 的常量表），eventId 再用同车实测过的 `c11cartool`
 * 信号表校正过一遍。
 *
 * 这里**只放常量**，不放逻辑：
 * - 通道怎么走（直连 / ADB 兜底）见 [LeapIo]；
 * - 日志怎么变成状态见 [LeapSignals]；
 * - 命令怎么下发给车机见 [LeapActuator]。
 */
object LeapSpec {

    // ------------------------------------------------------------------ Settings.Global

    /** 主驾 / 副驾空调温度（℃ 的**两倍**编码：52 = 26℃，见 [LeapSignals.tempC]）。 */
    const val TEMP_DRIVER = "strCar1409"
    const val TEMP_PASSENGER = "strCar1410"

    /** 空调界面开关（边缘触发：先 0 再 1 才会把面板顶出来）。 */
    const val HVAC_PANEL = "strCar100006"

    /** 空调开关 / 风量 / 内循环 / 前后除霜（c11cartool 实车键名）。 */
    const val AC_SWITCH = "strCarAirSwitch"
    const val AC_FAN = "strCarAirWind"
    const val AC_INNER = "strCarAirInner"
    /** 空调运行模式（`strCarAirStatus`：0=自动 1=制冷 2=制热 3=强冷/除湿，车友实车映射）。 */
    const val AC_STATUS = "strCarAirStatus"
    const val FRONT_DEFROST = "strCarFrontDefrost"
    const val REAR_DEFROST = "strCarRearDefrost"

    /** 氛围灯总开关 / 颜色（0-16）。 */
    const val AMBIENT_ON = "strCar1800"
    const val AMBIENT_COLOR = "strCar8867"

    /**
     * 座椅档位键（2.0.58 抽成常量，读和写共用同一份键名）。
     *
     * 车机上「每组相邻两个编号 = 同一张座椅的两种功能」：
     * `1505 / 1506` 主驾 加热 / 通风，`1517 / 1518` 副驾 加热 / 通风
     * （前缀只加在奇数号上）。写进去能回读到同值才算通，所以回读也用同一批键。
     */
    const val SEAT_HEAT_DRIVER = "strCarSeat1505"
    const val SEAT_VENT_DRIVER = "strCar1506"
    const val SEAT_HEAT_PASSENGER = "strCarSeat1517"
    const val SEAT_VENT_PASSENGER = "strCar1518"

    /** 音量三档，以及语音播报总开关、副屏状态。 */
    const val VOL_CALL = "C11_CALL"
    const val VOL_NAVI = "C11_NAVI"
    const val VOL_MUSIC = "C11_MUSIC"
    const val SPEECH_SPEAK = "SPEECH_SPEAK"
    const val SECONDARY_DISPLAY = "display_1_state"

    /** 其它常用只读键（诊断 / 以后接卡片用）。 */
    const val VEHICLE_LOCK = "strCarVehicleLock"
    const val SCREEN_STATE = "leap_screen_state"

    // ------------------------------------------------------------------ 广播

    const val ACT_AIR = "com.leapmotor.speech.toairconditioner"
    const val ACT_CAR = "com.leapmotor.speech.tocarcontrol"
    const val ACT_SETTINGS = "com.leapmotor.speech.tosettings"
    const val ACT_JOURNEY = "com.leapmotor.speech.tojourney"
    const val ACT_MEDIA = "com.leapmotor.speech.tomedia"
    const val ACT_AUTONAVI = "com.leapmotor.speech.toautonavi"
    const val ACT_BACK_HOME = "com.leapmotor.speech.backtohome"
    const val ACT_HAND = "com.iflytek.autofly.handMessage"

    /** 讯飞语音服务的包名：handMessage 必须点名给它，否则没人收。 */
    const val PKG_SPEECH = "com.leapmotor.leapmotoriflyspeechservice"

    /**
     * 讯飞语义服务的**接收组件**（2.0.23）。
     *
     * 车友全功能桌面（`com.car.leaptool`）是 `setComponent()` 点名的，不是
     * `setPackage()` —— 包内广播只按 action 找接收者，遇到「动态注册 + 有权限」
     * 的接收者会投不进去；点名组件走的是显式投递，最稳。
     */
    const val CLS_HAND_RECEIVER =
        "com.leapmotor.leapmotoriflyspeechservice.receiver.HandPlatformMessageReceiver"

    /** 原车空调面板（Kanzi 引擎里的车控服务）：温度直接 startService 给它。 */
    const val PKG_KANZI = "com.rightware.kanzi.c11carcontrol202008"
    const val CLS_KANZI = "com.rightware.kanzi.c11carcontrol202008.C11CarControl202008"

    /**
     * **把原车面板顶出来**的 type（2026-12-14，从车机自身日志反推）。
     *
     * `LPSysUI.Utils getCarControlIntent type=AirTemp state=1` → 1ms 后
     * `E/C11CarControl recv systemUIControl : AirTemp 1` → 紧接着
     * `C11CarControl202008.startAirConditioner` 里 `startForegroundService` ——
     * 也就是说空调面板的**真正拉起动作在 Kanzi 那个 Service 的 handler 里**，
     * `strCar100006` 只是 LPSysUI 自己那份 dock 空调页的显示状态位。
     *
     * 同理座椅面板是 `AirSeat`：`recv systemUIControl : AirSeat 1`。
     */
    const val TYPE_AIR_PAGE = "AirTemp"
    const val TYPE_SEAT_PAGE = "AirSeat"

    const val EXTRA_AC_MAX = "HVACACMAXREQ"

    /** 空调开关的另一个通道：`tocarcontrol` + `type=air`。 */
    const val EXTRA_AC_POWER = "air"

    const val EXTRA_LOW_BEAM = "CARLIGHT_JINGUANG"
    const val EXTRA_HIGH_BEAM = "CARLIGHT_HIGHTCTRL" // 原车拼写就是 HIGHT
    const val EXTRA_FRONT_FOG = "CARLIGHT_FRONTFOGCTL"
    const val EXTRA_REAR_FOG = "CARLIGHT_REARFOGCTL"
    const val EXTRA_POSITION_LIGHT = "CARLIGHT_SHEKUODENG"
    const val EXTRA_AUTO_LIGHT = "CARLIGHT_AURO"
    const val EXTRA_ALL_LIGHT_OFF = "CARLIGHT_CLOSE"
    const val EXTRA_PEDESTRIAN = "PEDESTRIANS_ALERT"

    const val EXTRA_DRIVER_MODE = "MMI_DRIVER_MODE_SET"

    /**
     * 能量模式（增程专属）：`POWER_MODE`，state 取值见 [POWER_MODE_EV_EXTREME] /
     * [POWER_MODE_FUEL] / [POWER_MODE_EV]。
     *
     * 出处：车友全功能桌面（`com.car.leaptool`）的
     * `EnergyModeFunctions` —— 发的是同一条 `tocarcontrol` 广播，
     * `type=POWER_MODE`，`state` 是枚举的 **界面序号**（不是模式号）。
     */
    const val EXTRA_POWER_MODE = "POWER_MODE"

    /** 极限纯电（`EXTREME_PURE_ELECTRIC`）。 */
    const val POWER_MODE_EV_EXTREME = 1

    /** 燃油优先（`FUEL_PRIORITY`）。**强制保电只能在这个模式下开**。 */
    const val POWER_MODE_FUEL = 2

    /** 纯电优先（`PURE_ELECTRIC_PRIORITY`）。 */
    const val POWER_MODE_EV = 3

    /**
     * 强制保电开关：`MANDATORY_POWER_PROTECTION`（state 1 开 / 0 关）。
     *
     * 前置条件（车机的硬性校验，见车友 `j1.b()`）：
     * `强制保电仅能在燃油优先模式下开启` —— 所以要开它，必须**先切 [POWER_MODE_FUEL]**。
     * 状态键是 [ST_FORCE_CHARGE]。
     */
    const val EXTRA_FORCE_CHARGE = "MANDATORY_POWER_PROTECTION"

    const val EXTRA_GUARD = "GUARD_MODE"
    const val EXTRA_REST = "REST_MODE"
    const val EXTRA_EXPERIENCE = "EXPERIENCE_MODE"
    const val EXTRA_CAMPING = "CAMPING_MODE"
    const val EXTRA_POWER_SAVE = "POWER_SAVE_MODE"
    const val EXTRA_SENTINEL = "SENTINEL_MODE"
    const val EXTRA_SENTINEL_MMI = "MMI_SENTINEL_MODE"

    /** 车窗锁 / 后视镜折叠 / 雨刷维护 / 行人警示（`tocarcontrol` 系列）。 */
    const val EXTRA_WINDOW_LOCK = "WINDOW_LOCK"
    const val EXTRA_MIRROR_FOLD = "REARVIEW_MIRROR"
    const val EXTRA_WIPER_MAINTENANCE = "WIPER_MAINTENANCE"
    const val EXTRA_SEAT_PAGE = "SEAT_SETTINGS_PAGE"

    /**
     * 驾驶模式取值（**2026-12-14 按语音助手 2.48 的广播表校正**）。
     *
     * 出处：`commands.json` 里 `MMI_DRIVER_MODE_SET` 的五条广播指令
     * （全部 `verified: true`）：
     *
     * ```
     * 0 = 舒适   1 = 运动   2 = 自定义   3 = 极致   4 = 经济
     * ```
     *
     * 2.0.23 ~ 2.0.59 用的是「0/1/2/4/5，极致=5」——那是车友工具里另一套口子，
     * 发到 `MMI_DRIVER_MODE_SET` 上会让「极致」和「经济」互换、`5` 直接没人收，
     * 所以用户一直觉得「驾驶模式切不对」。这一版按全表钉死。
     */
    const val MODE_COMFORT = 0
    const val MODE_SPORT = 1
    const val MODE_CUSTOM = 2
    const val MODE_EXTREME = 3
    const val MODE_ECO = 4

    /**
     * 合法的驾驶模式取值（顺序即切换顺序）。
     *
     * 用来挡掉 3 —— 车机里它是个空号，发过去等于不发。
     */
    val MODES = intArrayOf(MODE_COMFORT, MODE_SPORT, MODE_CUSTOM, MODE_ECO, MODE_EXTREME)

    /** 这个值是不是车机认的驾驶模式。 */
    fun isDriveMode(v: Int): Boolean = MODES.contains(v)

    // ------------------------------------------------------------ 语义通道（handMessage）

    /** 语义通道的 `focus`：空调类 / 车控类。 */
    const val FOCUS_AIR = "airControl"
    const val FOCUS_CAR = "carControl"

    /** 语义通道里 `semantic.service` 的取值。 */
    const val SVC_AIR = "AIR_CONTROL"
    const val SVC_CAR = "CAR_CONTROL"

    /** 语义通道操作词。 */
    const val OP_OPEN = "OPEN"
    const val OP_CLOSE = "CLOSE"
    const val OP_SET = "SET"

    /**
     * 语音助手认的**功能中文名**（2.0.23）。
     *
     * 语义通道不是「发一个 type 就完事」，它按 `name` 去匹配车机的功能表：
     * 名字差一个字都不认（例如「后除霜」和「后窗除霜」是两个不同条目）。
     * 这份表来自车友实现里的映射表，逐条对过。
     */
    const val NAME_AC = "空调"
    const val NAME_TEMP_DRIVER = "主驾空调温度"
    const val NAME_TEMP_PASSENGER = "副驾空调温度"
    const val NAME_SEAT_HEAT_DRIVER = "主驾座椅加热"
    const val NAME_SEAT_HEAT_PASSENGER = "副驾座椅加热"
    const val NAME_SEAT_VENT_DRIVER = "主驾座椅通风"
    const val NAME_SEAT_VENT_PASSENGER = "副驾座椅通风"
    const val NAME_REAR_DEFROST = "后窗除霜"
    const val NAME_MIRROR_HEAT = "后视镜加热"
    /**
     * 方向盘加热（2026-12-14）。
     *
     * 语音助手 2.48 的全表给出它**两条**通道，两条都能用：
     * - SOME/IP `1214 MMI_STEERINGWHEELHEATCTRL`（1 开 / 0 关，在 addEvent 白名单里）；
     * - 语义 `name=方向盘加热` + OPEN / CLOSE（官方语音指令原话）。
     *
     * 车机没有对应 `strCar*` 状态键 —— 开没开只能以最后发过的值为准。
     */
    const val NAME_STEER_HEAT = "方向盘加热"

    const val NAME_CHILD_LOCK = "儿童锁"
    const val NAME_TRUNK = "后备箱"
    const val NAME_WINDOW_ALL = "所有车窗"

    // ------------------------------------------------------------ 状态键（只读，不需要权限）

    /** 车辆状态在 `Settings.Global` 里的键：**读**不需要权限，写才要。 */
    const val ST_CHILD_LOCK = "strCarChildLock"
    const val ST_WINDOW_LOCK = "strCarWindowForbit"
    const val ST_MIRROR_HEAT = "strCarMirrorHeart"
    const val ST_REAR_DEFROST = "strCarRearDefrost"
    const val ST_SENTINEL = "strCarSentinelMode"

    /**
     * 强制保电开关状态（`strCar1621`）。
     *
     * 出处：车友 `f4/f.n()` 把 `leap.energy.force_charge` 这个功能 id
     * 绑到 `strCar1621` 上做状态同步 —— 和童锁那一族一样，**读不需要权限**。
     */
    const val ST_FORCE_CHARGE = "strCar1621"

    /**
     * 能量模式状态（增程专属）：`strCar1609`。
     *
     * 出处：车友全功能桌面 `j1.k(Context)` —— 直接
     * `Settings.Global.getString("strCar1609")`，再按 `i1` 枚举的 `f` 字段
     * 匹配出「纯电优先 / 燃油优先 / 极限纯电」；`f4/b.n()` 还给它挂了设置监听。
     *
     * ⚠️ **它的值域和 [EXTRA_POWER_MODE] 广播的 `state` 不是一套**：
     *
     * | `strCar1609` | 模式 | 广播 `state`（[POWER_MODE_*]） |
     * |---|---|---|
     * | 0 | 纯电优先 | 3 |
     * | 1 | 燃油优先 | 2 |
     * | 2 | 极限纯电 | 1 |
     *
     * 读不到（纯电车型 / 固件不写这个键）就是 null —— **不要拿 0 冒充「纯电优先」**。
     */
    const val ST_POWER_MODE = "strCar1609"

    /** `strCar1609` 的值域（**不是**广播 state，别混用）。 */
    const val POWER_SET_EV = 0
    const val POWER_SET_FUEL = 1
    const val POWER_SET_EV_EXTREME = 2

    const val ST_AMBIENT_ON = "strCar1800"
    const val ST_AMBIENT_COLOR = "strCar8867"
    const val ST_AC_PANEL = "strCar100006"
    const val ST_DAY_MODE = "C11_SREENMODE"

    /**
     * 车控状态键全集（`strCar*` 键族）。
     *
     * 两个用途：一是 [LeapStates] 的回读清单，二是 `LeapmotorGateway.probe` 判断
     * 「这台车是不是零跑」—— 只要这些键里**任意一个**在 `Settings.Global` 里有值，
     * 就说明是零跑车机（与车型、装了什么包都无关）。
     */
    val STATUS_KEYS = arrayOf(
        ST_CHILD_LOCK, ST_WINDOW_LOCK, ST_MIRROR_HEAT, ST_REAR_DEFROST,
        ST_SENTINEL, ST_AMBIENT_ON, ST_AMBIENT_COLOR, ST_AC_PANEL, ST_DAY_MODE,
        ST_FORCE_CHARGE, ST_POWER_MODE,
    )

    // ------------------------------------------------------------ SOME/IP 事件号
    //
    // 全部来自 `C11全量语音指令表-commands.json`（语音助手 2.48 逆向，标 verified 的
    // 为实车验证）。只有 addEvent 白名单里的事件才有人收 —— 下面这些都**在**白名单里。
    //
    // 发送方式见 [SomeIpCtl]：反射 `VSomeipPubNative.notify(eventId, payload)`，
    // 每帧后面跟一帧 `"#"` 哨兵。**普通应用不需要平台签名**。

    /** 空调总开关：`2` 开 / `1` 关。 */
    const val EV_AC_POWER = 1402

    /** AC 制冷（压缩机）：`2` 开 / `1` 关。 */
    const val EV_AC = 1400

    /** 最大制冷：`2` 开；退出走广播 `HVACACMAXREQ`。 */
    const val EV_AC_MAX = 1401

    /** 空调自动模式：`MMI_HVACMODE`，`1` 自动（全表 ❓ 未验证，带语义/设置键兜底）。 */
    const val EV_AC_AUTO = 1404

    /** 风量：`1..7` 档。 */
    const val EV_FAN = 1407

    /** 主驾温度：`℃ × 2`（16℃ → 32）。 */
    const val EV_TEMP_DRIVER = 1409

    /** 副驾温度：`℃ × 2`。 */
    const val EV_TEMP_PASSENGER = 1410

    /** 内外循环：`1` 内 / `2` 外。 */
    const val EV_CIRCULATION = 1403

    /** 前除霜：`2` 开 / `1` 关。 */
    const val EV_DEFROST_FRONT = 1412

    /** 后除霜：`2` 开 / `1` 关。 */
    const val EV_DEFROST_REAR = 1413

    /** 座椅加热（主驾）：`1` 开 / `0` 关。 */
    const val EV_SEAT_HEAT_DRIVER = 1505

    /** 座椅通风（主驾）：`1` / `0`。 */
    const val EV_SEAT_VENT_DRIVER = 1506

    /** 座椅加热（副驾）：`1` / `0`。 */
    const val EV_SEAT_HEAT_PASSENGER = 1517

    /** 座椅通风（副驾）：`1` / `0`。 */
    const val EV_SEAT_VENT_PASSENGER = 1518

    /** 方向盘加热：`1` 开 / `0` 关。 */
    const val EV_STEER_HEAT = 1214

    /** 主驾按摩模式：`1..6`。 */
    const val EV_MASSAGE_MODE = 1614

    /** 主驾按摩强度：`1..3`。 */
    const val EV_MASSAGE_LEVEL = 1616

    /** 主驾按摩开关：`1` / `0`。 */
    const val EV_MASSAGE_ENABLE = 1618

    /** 车窗位置（左前 / 右前 / 左后 / 右后）：**0..10**，10 = 全开。 */
    val EV_WINDOWS = intArrayOf(1100, 1101, 1102, 1103)

    /** 全部车窗：`0..10`（四窗同控）。 */
    const val EV_WINDOW_ALL = 1120

    /** 天窗位置：`0..10`。 */
    const val EV_SUNROOF = 1104

    /** 遮阳帘位置：`0..10`。 */
    const val EV_ROLLO = 1105

    /** 后备箱：`2` 解锁（开）/ `1` 锁止（关）。 */
    const val EV_TRUNK = 1209

    /** 驾驶模式：`0..4`（与 [MODE_*] 同一套值；注意广播 type 同名）。 */
    const val EV_DRIVE_MODE = 1902

    /** 音量：`0..30`。 */
    const val EV_VOLUME = 7001

    /** 音量上限（车机音量条 0~30）。 */
    const val VOLUME_MAX = 30

    /** 车窗 / 天窗 / 遮阳帘的位置上限（0..10，不是百分比）。 */
    const val POSITION_MAX = 10

    // ------------------------------------------------------------------ 日志

    /** 车辆事件只从这几个 TAG 出来（设备端 `-s` 过滤，传输量小）。 */
    const val LOG_TAGS = "C11CarSomeIp:D C11CarXml:D C11SmartXml:D C11SmartContrl:D C11AirConditioner:D " +
        "BleControlService:D zza:D TripService:I AroundService:I LPSysUI.LeapMotorTopTaskHelper:D " +
        // 第三百五十六轮：车友 `C11CarTool` 的 `CORE_TAGS` 里这四个我们一直没加，
        // 而「电量 / 续航 / 油量」这几项恰恰可能只从它们里出：
        //   UnifiedVehicleDataSvc —— 整车数据服务的汇总推送
        //   EnergyDataBinder      —— 行程 / 能耗 / CHARGE_REMAIN_DISTANCE
        //   C11CarConf / CarControl —— 车机自己的参数与车控日志
        "UnifiedVehicleDataSvc:D EnergyDataBinder:D C11CarConf:D CarControl:D"

    /**
     * 深度抓取用的 TAG 集：比 [LOG_TAGS] 少掉高频噪声（TPMS / 空调），
     * 只留**会出低频状态**（电量 figure、续航 rangeStandard、油量）的那几个。
     */
    const val LOG_TAGS_DEEP = "C11CarXml:D C11SmartXml:D C11SmartContrl:D C11CarSomeIp:D " +
        "UnifiedVehicleDataSvc:D EnergyDataBinder:D C11CarConf:D"

    /** 单轮抓多少行：够覆盖 ~1 秒的高频事件，又不至于把 shell 拖慢。 */
    const val LOG_TAIL = 400

    /**
     * 深度抓取的行数上限（`-t`）。
     *
     * 「电量 / 续航 / 油量」是**变化时才推**的低频事件：车停着不动时，
     * 它们上一次出现可能在几分钟之前，400 行的窗口早就把它们挤掉了 ——
     * 这就是 2.0.32 上「续航与电量百分比一直 `--`」的根因。
     * 一次抓 8000 行足够覆盖几十分钟的低频事件，深度抓取只在启动与缺值时跑。
     */
    const val LOG_TAIL_DEEP = 8000
}
