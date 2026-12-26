package com.cardesk.launcher.ui.shell

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.view.MotionEvent
import android.view.View
import com.cardesk.launcher.R
import com.cardesk.launcher.core.Design
import com.cardesk.launcher.core.Glass
import com.cardesk.launcher.core.Skin
import com.cardesk.launcher.core.StatusIconLayout
import com.cardesk.launcher.core.SystemStatusPolicy
import com.cardesk.launcher.core.WallpaperContrast
import com.cardesk.launcher.core.log.LogTags
import com.cardesk.launcher.core.log.Logx
import com.cardesk.launcher.ui.WeatherGlyphs
import com.cardesk.launcher.ui.anim.Motion
import com.cardesk.launcher.ui.anim.MotionSpec
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 顶部状态栏（布局 view_design_status：1920×1080 覆盖层）。
 *
 * **第五十二轮：整行元素统一缩到 2/3**（用户反馈「状态栏占的空间还是太大了」）。
 * 缩放口径 = 乘 2/3 后取整，行内所有间距 / 字号 / 图标尺寸同步缩，
 * 因此左右两段仍然对齐、内容基线整体上移。
 *
 * 左：36px 头像 + 29px 高"玻璃胶囊"（8px 状态点 + 13px 文案）。
 * 右：蓝牙/热点/WiFi/信号 17×17 图标，燃油图标 16px + 13px 百分比，25px 时间，
 *     **以及位置 + 天气两个胶囊**（第八十二轮从中置挪过来）。
 * 全部自绘，图标用 Path/圆角矩形近似（内部按 17×17 画，用 [drawIcon] 统一缩放）。
 *
 * **第八十二轮：状态栏正中空出来** —— 原先摆在中间的「位置 + 天气」挪到了右侧图标行，
 * 正中改放**翻页指示圆点**（见 `PageDotsView`）。
 * **第三百五十三轮再清空一次**：圆点与那条玻璃胶囊都被去掉，正中不留任何元素。
 *
 * 第四十三轮曾整体缩小一档、第四十四轮按用户要求**恢复成原值**
 * 第五十二轮按用户要求**再缩到 2/3**（车机屏幕小，状态栏原来吃掉太多竖向空间）。
 * 顶部渐变遮罩在第四十九轮「浮屿」版式里已去掉。
 *
 * **第六十三轮：行内元素放大一档，上下空隙收窄**（用户反馈「字和图标放大一点，
 * 状态栏上下都有一段空间」）。口径 = **状态栏这一行的整体大小不动**
 * （[ROW_TOP] / [ROW_H] / [EDGE] 一律不改），只把行内的字与图标放大，
 * 让元素在原行高里占得更满 —— 行内元素是垂直居中的，字号图标一大，
 * 元素上下的空隙自然就小了。
 * 放大幅度取「第五十二轮 2/3」与「原值」之间（约为原值的 0.8~0.85）。
 *
 * **第223轮：胶囊跟着壁纸明暗走** ——
 * 用户反馈「状态栏白色的胶囊在黑色的壁纸上有点丑」：
 * 胶囊**有底板**，好不好看取决于底板跟壁纸上合不合，不取决于文字对比度。
 * 所以这一行的**三个胶囊**（驾驶模式 / 位置 / 天气）的底板 + 描边 + 内部文字
 * 一起按壁纸明暗成套切换（暗 ⇒ 夜间那套 `#171A22`/`#333947`，亮 ⇒ 日间那套）。
 * 详见 [Skin.overlayTop] 与 [com.cardesk.launcher.core.WallpaperContrast]。
 *
 * **第三百轮：按 `cardesk-ui/design/redesign/Main.png` 重排，去掉一切深色实心块**
 *
 * 设计稿这一行是**极简**的（实测，1:1）：
 * - 左：34×34 的**玻璃**圆角方块（x28..61、y5..38、圆角 12）+ 深色齿轮；
 *   紧随其后一个 34 高的**玻璃胶囊**（x74..220）—— 不再是强调色实心方块；
 * - 中：一组翻页点（accent 长条 22×6 + 弱色圆点 6，组中心 x≈888）
 *   ——**第三百五十三轮已去掉，正中不再有任何元素**；
 * - 右：**全部裸文字 / 裸图标**（位置 · 天气 · 蓝牙 · WiFi · 信号 · 油量% · 时间），
 *   没有任何胶囊底板。
 *
 * 所以：位置 / 天气两个胶囊被拆掉，改成裸元素；
 * 左边两件从「实心强调色 / 实心浅色」换成 `GlassDrawable` 那套玻璃
 * （`Glass.card`，带内高光与 1px rim），底板与文字仍成套跟着壁纸明暗走。
 *
 * 行高常量 [ROW_TOP] / [ROW_H] 也按实测改了（5 / 33 → 行中心 21.5）：
 * `PageDotsView` 直接引用这两个常量来纵向居中，行一改它自动跟着对齐，
 * 这正是第八十二轮把几何集中到这里的用意。
 *
 * **第三百零二轮：整行文字与图标放大 1.3~1.5 倍**（用户反馈「状态栏留白多，
 * 但图标和文字较小」）。
 * 口径 = **字号 / 图标 / 胶囊等内容元素统一放大 1.3~1.5 倍**（时钟这种最重的
 * 元素放最多 ×1.41，小图标 ×1.39，正文文字 ×1.36），左右边距 [EDGE] /
 * [EDGE_RIGHT] 不动（设计稿的左右对齐框架保持），行中心随 [ROW_TOP] /
 * [ROW_H] 从 21.5 下移到 27.5 —— 放大后的元素（最高 46）既不顶出屏幕上沿，
 * 也不压到下方内容区（内容从 y73 开始，行底 50.5，还留 22 的空隙）。
 * 间距只随字号微调（[ICON_GAP] 14→16 等），**不按倍数放大** ——
 * 留白要收窄正是本轮的目的。
 *
 * **第三百零三轮：实车「屏幕右侧闪」诊断日志**（用户反馈：装了 UI 重设计版后
 * 实车屏幕右侧有闪烁，用的是静态壁纸）。
 * 只加观测、不改行为：
 * - [invalidateCount] 观测口 —— `refresh()` 每秒会把 [assistText] /
 *   [fuelPercent] / [clockText] / [rangeText] 各赋值一次，而第三百零三轮之前
 *   这几个 setter 是**无条件 invalidate**（实测 AVD/实车都是每秒 4 次重绘）；
 *   心跳里打这个计数就能确认「每分钟重绘多少次」；
 * - [fuelPercent] / [clockText] / [rangeText] **值真的变化**时各打一条 INFO
 *   （[assistText] 本来就有）—— 车端数据在「有值↔null」间抖动会让右段
 *   `--%`↔`62%` 跳变，诊断包里直接能看到抖动节奏。
 *
 * **第三百零五轮：改为「值不变就不重绘」**。实车日志量出来的比例是
 * `statusInvalidate / refresh = 4.02`（每 30s +120 次重绘、只有 +30 次刷新），
 * 也就是右下角那块**玻璃条每秒被重画 4 遍** —— 慢 GPU 上就是右段闪烁的来源之一。
 * 现在四个 setter 只在 `changed` 时才 invalidate，稳态下每秒只剩时钟那一次。
 *
 * **第三百五十轮：左段按「三分屏顶栏」重排 + 加瞬时功率**（用户指名移植
 * `lingdong-c11-desktop` 那一页的状态栏，并补一个实时功率）。
 *
 * 第三百五十轮引入的版式（**续航块已在 2026-12-12 删除**，见下一条）：
 * ```
 * (◯)  468km CLTC   ⚡   ▲ 12.4 kW   P R N D   ● 舒适
 *      ▬▬▬▬▬░░░░
 * ```
 * 头像从**圆角方块改成圆形**；续航第一次真正被画出来（大数字 + `CLTC` +
 * 电量条）；新增充电口、`PRND`、瞬时功率；原来的玻璃胶囊换成**裸元素**
 * （圆点 + 模式名），整行不再有任何色块底板 —— 参考图就是全裸元素。
 * **行高 / 左右边距一个字没动**（翻页点第三百五十三轮整体移除），
 * 所以页面内容与左右两段的位置不受影响。
 *
 * **2026-12-12：油量从右侧迁到左侧，左段改「电量 / 油量」两组读数。**
 * 右侧原来占一格「油量% + 油箱图标」，现在整段删除，右侧只剩信息类元素；
 * 左段放两组 [drawEnergyGroup]，图标用同包的 `ic_energy_soc` / `ic_energy_fuel`。
 * 油量组显隐**沿用设置页同一个开关**（[showFuel] / `prefs.statusShowFuel`）：
 * 纯电车型没有油箱，关掉后整组消失、后面的元素自动往左补位。
 *
 * **2026-12-12（第二轮）：两组读数改成截图版式** ——
 * `[图标] 693km 62%` + 下方一条整组宽的细条，去掉了「电量 / 油量」两个标签。
 *
 * **2026-12-12（第三轮）：三处对齐修正** ——
 * 续航数字与百分比同字号、图标高度等于「文字 + 条」的整块高度、
 * 进度条颜色各跟各的图标（电量绿 / 油量蓝）。版式与尺寸见常量区注释与 [drawEnergyGroup]。
 */
class ShellStatusBar(context: Context) : View(context) {

    /**
     * 驾驶模式文案（左段最后一项「● 舒适」里的那个名字）。
     *
     * 第三百五十轮起**只放模式名**，不再拼「驾驶模式 · 」前缀 ——
     * 前缀由圆点和位置表达，裸元素里写全称会挤掉右边的留白。
     */
    var assistText: String = "待命"
        set(v) {
            val changed = field != v
            field = v
            // 排障场景：「驾驶模式胶囊不更新」——胶囊文案变化落盘。
            if (changed) {
                Logx.i(LogTags.DOCK, "状态栏驾驶模式胶囊变化", "assist" to v)
                // 第三百零五轮：值没变就不要 invalidate —— 状态栏整行是 Canvas 自绘，
                // 每秒被 refresh() 赋值一次，无条件重绘等于每秒给玻璃条重画 4 遍，
                // 慢 GPU（车机 820A）上就是右段闪烁的来源之一。
                invalidate()
            }
        }

    /**
     * 燃油百分比（数据来自 `VehicleInfo.fuelPercent`）。
     *
     * **-1 = 没读到**（纯电车型恒为该值）。左侧油量块只在
     * `showFuel && fuelPercent >= 0` 时才画，无数据不留占位。
     */
    var fuelPercent: Int = FUEL_UNKNOWN_VALUE
        set(v) {
            val changed = field != v
            field = v
            // 排障场景（第三百零三轮）：实车「屏幕右侧闪」——
            // 车端油量数据在「有值↔null」间抖动会让这段文字每秒跳变。
            // 值变了才打，抖动节奏在诊断包里一目了然。
            if (changed) {
                Logx.i(LogTags.SYS, "状态栏油量变化", "fuel" to v)
                invalidate()
            }
        }

    /**
     * 连接类图标（蜂窝 / WiFi / 热点 / 蓝牙）的**真实状态**（第138轮）。
     *
     * 之前这四个图标是「画上去就一直亮着」的 —— 不管连没连 WiFi、热点开没开，
     * 四个图标永远同时显示，这就是用户说的「图标显示不太准确」。
     *
     * 现在改成：采样器（`SystemStatusSampler`）读真机状态，
     * 按 [SystemStatusPolicy] 的规则算出**要画哪几个、几格、什么颜色**，
     * 这里只负责画。
     */
    var systemStatus: com.cardesk.launcher.core.SystemStatusPolicy.Snapshot =
        com.cardesk.launcher.core.SystemStatusPolicy.Snapshot()
        set(v) {
            if (field == v) return
            field = v
            statusSlots = com.cardesk.launcher.core.SystemStatusPolicy.slots(v)
            invalidate()
        }

    /**
     * 由 [systemStatus] 算出的图标槽（**从右往左**排）。
     *
     * 单独存一份是为了不在每帧 `onDraw` 里重算（这一行每秒要重绘很多次）。
     */
    private var statusSlots: List<com.cardesk.launcher.core.SystemStatusPolicy.Slot> =
        com.cardesk.launcher.core.SystemStatusPolicy.slots(systemStatus)

    /** 时钟文案（外部直接给字符串时用这个）。 */
    var clockText: String = "12月13日 星期日"
        set(v) {
            val changed = field != v
            field = v
            // 排障场景（第三百零三轮）：时钟每秒被赋值一次，但文案一分钟才变一次；
            // 变了才落一条，用于确认「时钟刷新节奏正常」。
            if (changed) {
                Logx.d(LogTags.DOCK, "状态栏时钟变化", "clock" to v)
                invalidate()
            }
        }

    // -------------------------------------------------- 三分屏顶栏的三项读数（第三百五十轮）

    /** 电量百分比 `0..100`；**-1 = 读不到**（进度条不填，数值画 `--`）。 */
    var socPercent: Int = -1
        set(v) {
            if (field == v) return
            field = v
            invalidate()
        }

    /**
     * 电量那一组的**续航公里数**（纯电续航）；-1 = 读不到。
     *
     * 来源：登录零跑账号后取云端 `Snap.rangeEv`（3257 / 3260），
     * 未登录回落到车机本地 `VehicleInfo.rangeKm`。
     */
    var rangeKm: Int = RANGE_UNKNOWN_VALUE
        set(v) {
            if (field == v) return
            field = v
            invalidate()
        }

    /**
     * 油量那一组的**续航公里数**（燃油续航）；-1 = 读不到。
     *
     * 只有云端有（`Snap.fuelKm`，3259 优先、其次 3256），车机本地通道没有这个信号。
     */
    var fuelRangeKm: Int = RANGE_UNKNOWN_VALUE
        set(v) {
            if (field == v) return
            field = v
            invalidate()
        }

    /** 挡位（`P/R/N/D`）；左段 `PRND` 里高亮的那一个。 */
    var gear: String = "--"
        set(v) {
            val up = v.trim().uppercase(Locale.CHINA)
            if (field == up) return
            field = up
            invalidate()
        }

    /**
     * **瞬时功率**（kW）。null = 没读到 → 画 `-- kW`（不拿 0 冒充）。
     *
     * 正 = 驱动放电，负 = 回收 / 充电 —— 与车况页「瞬时功率」同一口径
     * （`VehicleInfo.powerKw`，由车机日志的 `TCVolt × TCCurrent / 1000` 派生）。
     * 取值按 0.1 kW 量化后再比较，避免浮点抖动把整行每秒重画两次。
     */
    var powerKw: Float? = null
        set(v) {
            val rounded = v?.let { kotlin.math.round(it * 10f) / 10f }
            if (field == rounded) return
            field = rounded
            invalidate()
        }

    // -------------------------------------------------- 位置 + 天气（第四轮新增）

    /**
     * 状态栏右侧的**位置**文案（城市名，来自天气/定位链路）。
     *
     * 空串 = 还没拿到位置（画「位置获取中」）。
     */
    var locationText: String = ""

    /** 状态栏的**天气**描述（决定天气图标，取值同 `WeatherDesk.KEY_SKY`）。 */
    var weatherSky: String = ""

    /** 状态栏的**天气**温度（整数）；null = 没有天气数据（画 `--°`）。 */
    var weatherTemp: Int? = null

    // -------------------------------------------------- 状态栏显示项自定义（REQ-20261203-02）

    var showClock: Boolean = true
    var showWeather: Boolean = true
    var showLocation: Boolean = true

    /**
     * 是否显示**油量组**（2026-12-12 起作用点在左段的 [drawEnergyGroup]）。
     *
     * 设置页文案：「顶部状态栏显示项 → 状态栏显示油量」。
     * 纯电车型没有油箱，用户关掉它 → 左侧只留电量组。
     */
    var showFuel: Boolean = true
    var showBluetooth: Boolean = true
    var showWifi: Boolean = true
    var showCellular: Boolean = true

    /** 从持久化偏好同步状态栏各项显隐；有变化时重绘。 */
    fun applyVisibility(prefs: com.cardesk.launcher.core.Prefs) {
        val changed = showClock != prefs.statusShowClock ||
            showWeather != prefs.statusShowWeather ||
            showLocation != prefs.statusShowLocation ||
            showFuel != prefs.statusShowFuel ||
            showBluetooth != prefs.statusShowBluetooth ||
            showWifi != prefs.statusShowWifi ||
            showCellular != prefs.statusShowCellular
        showClock = prefs.statusShowClock
        showWeather = prefs.statusShowWeather
        showLocation = prefs.statusShowLocation
        showFuel = prefs.statusShowFuel
        showBluetooth = prefs.statusShowBluetooth
        showWifi = prefs.statusShowWifi
        showCellular = prefs.statusShowCellular
        if (changed) invalidate()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        runCatching { applyVisibility(com.cardesk.launcher.core.Prefs(context)) }
        live.add(java.lang.ref.WeakReference(this))
    }

    override fun onDetachedFromWindow() {
        live.removeAll { it.get() == null || it.get() === this }
        super.onDetachedFromWindow()
    }

    /**
     * 一次性刷新「位置 + 天气」。
     *
     * 三个字段合成一个入口，是为了**只在数据真的变了时打一条日志**：
     * 天气链路一次刷新会带回城市 / 天气 / 温度三个字段，
     * 分开打会变成三条噪音日志，而且看不出是不是同一次刷新。
     *
     * @param location 城市名（空 = 还没定位到）
     * @param sky 天气描述
     * @param temp 温度（null = 无数据）
     */
    fun setLocationWeather(location: String, sky: String, temp: Int?) {
        val loc = location.trim()
        if (loc == locationText && sky == weatherSky && temp == weatherTemp) return
        locationText = loc
        weatherSky = sky
        weatherTemp = temp
        // 排障场景：「状态栏上的位置/天气不显示或一直不更新」——
        // 城市、天气、温度一起落盘，能看出到底是哪一环没数据。
        Logx.i(
            LogTags.SYS,
            "状态栏位置天气刷新",
            "location" to loc,
            "sky" to sky,
            "temp" to (temp ?: TEMP_UNKNOWN_VALUE),
        )
        invalidate()
    }

    /**
     * 刷新日期时钟，显示成「12月13日 星期日」（对齐车友版 2026-12-13）。
     *
     * 车友版把 `H:mm` 换成日期：车机上「几点」在仪表和右上角各有一处，
     * 而**日期 + 星期**只有这一行有；年份去掉（信息量最低还占最宽一格），
     * 星期走 [WEEKDAYS] 查表，不用 `SimpleDateFormat` 的 `E` / `EEEE`
     * （中文环境 `E` 是「周日」、`EEEE` 随 CLDR 版本浮动）。
     */
    fun setClock(date: Date) {
        clockText = formatClock(date)
        // 排障场景：「状态栏时钟不刷新」——时钟每秒刷新一次，必须用 DEBUG（不落盘）。
        Logx.d(LogTags.DOCK, "状态栏时钟刷新", "clock" to clockText)
    }

    /** 点左段最后一个元素（能量模式 / 驾驶模式）。 */
    var onAssist: (() -> Unit)? = null

    /**
     * `invalidate()` 被调用的次数（**观测口，第三百零三轮实车闪屏诊断**）。
     *
     * `refresh()` 每秒把 [assistText] / [fuelPercent] / [clockText] /
     * [rangeText] 各赋值一次而这几个 setter 是无条件 invalidate ⇒
     * 正常节奏就是**每秒至少 1 次**整行重绘；
     * 若车端数据抖动，这个数字会涨得更快（比如每秒 2 次）。
     * 诊断心跳每 30 秒读一次这个计数，涨速异常就是右段闪烁的直接证据。
     *
     * 覆写 `invalidate()` 计数（而不是问 View 的 dirty 状态）——
     * dirty 标志会被 layout / draw / 换肤等各路径置位，数不清来源；
     * 这里数的是「这一行的重绘请求来了多少次」。
     * 同一个模式在 `BackgroundView.invalidateCountForTest` 已有先例。
     */
    var invalidateCount: Long = 0L
        private set

    override fun invalidate() {
        super.invalidate()
        invalidateCount++
    }

    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Skin.TEXT
        textSize = 17f
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.NORMAL)
    }
    private val clockPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Skin.TEXT
        textSize = 32f
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.NORMAL)
    }
    /** 能量组：百分比数字（`62`）—— 这一组的主笔，与续航数字同字号。 */
    private val energyValuePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Skin.TEXT
        textSize = ENERGY_VALUE_SIZE
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }

    /** 能量组：续航数字（`693`）—— 字号与百分比一致（[ENERGY_RANGE_SIZE]），粗体。 */
    private val energyRangePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Skin.TEXT
        textSize = ENERGY_RANGE_SIZE
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }

    /** 能量组：`km` / `%` 两个小单位（常规字重，跟数字同一基线）。 */
    private val energyUnitPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Skin.TEXT_DIM
        textSize = ENERGY_UNIT_SIZE
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.NORMAL)
    }

    /** 能量组：进度条的底槽 / 渐变填充。 */
    private val energyBarPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    /**
     * 电量 / 油量图标（`drawable-nodpi/ic_energy_*.png`，源自「车机工具箱」那套资源）。
     *
     * 原图 143×156、无色无主题，只在第一次绘制时解码一次；
     * 解码失败（资源被裁掉）时返回 null，[drawEnergyGroup] 会跳过图标、只画文字与条。
     */
    private val socIcon: Bitmap? by lazy { decodeIcon(R.drawable.ic_energy_soc) }
    private val fuelIcon: Bitmap? by lazy { decodeIcon(R.drawable.ic_energy_fuel) }

    private fun decodeIcon(resId: Int): Bitmap? = runCatching {
        BitmapFactory.decodeResource(context.resources, resId)
    }.getOrNull()

    // —— 左段「三分屏顶栏」这一组（第三百五十轮）——
    // 每个元素单独一支画笔：字号 / 字重 / 对齐方式各不相同，
    // 共用一支就得在每次 draw 前重设一遍，反而更容易漏。

    private val powerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Skin.TEXT
        textSize = 27f
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }
    private val powerUnitPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Skin.TEXT_DIM
        textSize = 15f
    }
    /**
     * 驾驶模式胶囊的底板 / 描边（对齐车友版「卡片胶囊样式」）。
     *
     * 两者颜色每帧按壁纸明暗现取（[WallpaperContrast.Ink.surface] / [.stroke]），
     * 底板换成深色时描边 / 文字跟着换，不会出现「深底深字」。
     */
    private val chipFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val chipStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = DRIVE_CHIP_STROKE
    }

    /** 胶囊本体的绘制矩形（复用以免每帧 new）：上下 = [DRIVE_CHIP_H]，左右 = 命中区。 */
    private val chipRect = RectF()

    private val arrowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Skin.TEXT
    }
    private val iconPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Skin.TEXT
        style = Paint.Style.STROKE
        strokeWidth = 2.6f
        strokeCap = Paint.Cap.ROUND
    }
    private val iconFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Skin.TEXT
        style = Paint.Style.FILL
    }

    /** 热点设备数角标（右上角，右对齐）。 */
    private val badgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Skin.TEXT
        textSize = StatusIconLayout.BADGE_TEXT_SIZE
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        textAlign = Paint.Align.RIGHT
    }
    private val locationPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Skin.TEXT_SOFT
        textSize = 17f
    }
    private val tempPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Skin.TEXT
        textSize = 22f
    }
    private val pinPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.3f
        strokeCap = Paint.Cap.ROUND
    }
    private val pinDotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Skin.ACCENT_LIGHT }
    private val sepPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Skin.TEXT_DIM }

    /**
     * 驾驶模式胶囊的矩形。
     *
     * **第八十二轮：必须独立出来。**
     * 以前位置/天气胶囊画在屏幕正中，和左侧的驾驶模式胶囊隔得很远，
     * 所以「用同一个 RectF 复用」没暴露问题；后来天气胶囊挪到**右侧图标行**，
     * 两者虽然还是分开的，但复用的那个 RectF 会被**最后画的那个胶囊覆盖**
     * —— 点驾驶模式胶囊时 `contains` 判的是天气胶囊的位置，就再也点不开了。
     * 命中判定和绘制用的矩形必须一一对应，所以拆成独立的两个。
     *
     * 第三百轮：位置 / 天气改成裸元素，不再需要各自的 RectF，已删掉。
     */
    private val assistRect = RectF()

    private val tmp = RectF()

    // —— 按压反馈 ——
    //
    // 状态栏是**整块自绘**的，没有一个 View 能单独缩放，
    // 所以按压反馈只能自己画：记住按下了哪一块，动画一个缩放值，
    // 画那一块时围绕它自己的中心缩放（和 Dock 的做法一致）。
    //
    // 只给**能点的那一块**加：左段最后一个元素（能量 / 驾驶模式）。
    // 位置 / 天气胶囊目前不可点（没有命中区），不给它们加 —— 加了也没有入口。
    // 第三百五十四轮：左上角的设置齿轮去掉后，"avatar" 这个按压区域也一并没了。
    private var pressedRegion: String? = null
    private var pressScale = 1f
    private var pressAnimator: ValueAnimator? = null

    init {
        isClickable = true
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)

        // 第四十九轮「浮屿」：**去掉顶部渐变遮罩**。
        //
        // 第四十三轮那版是「沉浸式」：状态栏透明浮在任意背景上，所以要在顶部铺一条
        // 深色 → 透明的渐变把白字压住。现在背景已经换成**纯色底 + 极淡渐变**
        // （`BackgroundView` 不再有拟物山峦），内容也不会顶到屏幕最上沿，
        // 渐变遮罩反而会在顶部压出一条脏边 —— 直接去掉。
        //
        // 可读性改由**扁平分段胶囊**保证：每一段信息各自一个圆角底板，互不干扰。

        // 这一行元素的**垂直中心**（第三百轮按设计稿实测：元素 y5..38、高 34 ⇒ 中心 21.5）
        val cy = ROW_TOP + ROW_H / 2f

        // 第222轮：**裸元素**（时钟 / 连接类图标 / 天气位置）直接压在**壁纸**上，
        // 颜色按壁纸明暗走 —— 见 [com.cardesk.launcher.core.WallpaperContrast]。
        // 2026-12-12：左段的电量/油量两组各用自己的画笔（[energyRangePaint] /
        // [energyValuePaint] / [energyUnitPaint]），颜色在 [drawEnergyGroup] 里按 `ink` 现取。
        //
        // 这里必须**每帧重设**画笔颜色：
        // 换壁纸不会重建这个 View（只有换日夜才会），画笔颜色不刷就停在旧值上。
        val ink = Skin.overlayTop
        clockPaint.color = ink.text
        iconPaint.color = ink.text
        // 定位针的中心点（设计稿是强调色小圆）也跟强调色成套走。
        pinDotPaint.color = ink.accentLight

        // 左段（第三百五十轮按三分屏顶栏重排；第三百五十四轮去掉设置头像；
        // 2026-12-12 改「图标 + 标签 + 条 + 百分比」两组；同日续航块删除）：
        //   电量组 → 油量组 → 瞬时功率 → PRND → 能量/驾驶模式
        // 驾驶模式的命中区（assistRect）跟着它自己的位置走，仍是「画在哪就点在哪」。
        drawLeftCluster(canvas, ink, cy)

        // 第三百五十三轮：**正中间不放任何元素**（用户要求去掉翻页点和那条玻璃胶囊）。
        // 这里原先在「宿主没有 PageDotsView」时按设计稿补一组兜底圆点；
        // 现在 `LauncherView` 不再挂载 PageDotsView，兜底也一并删掉 ——
        // 否则正中又会冒出一组长条 + 圆点。切页入口仍在（Dock 的「切换」键 / 左右滑动）。

        // 右侧：全部裸元素（从右往左：时间 → 连接图标 → 天气 → 位置）。
        // 2026-12-12 起这一行**不再画油量**（已迁到左段）。
        drawRightRow(canvas, ink, cy)
    }

    /**
     * 左段整行：**三分屏顶栏的版式**（第三百五十轮；2026-12-12 电量/油量改两组读数）。
     *
     * 起点是照抄 `lingdong-c11-desktop` 的 `Bars.kt#TopBar`，再按用户要求改造：
     *
     * ```
     * [🔋] 电量 ▬▬▬▬ 59%  [⛽] 油量 ▬▬▬ 35%   ▲ 12.4 kW   P R N D   ● 舒适
     * ```
     *
     * 与参考图逐项对应：
     * - 参考图最前面的**圆形头像**（账号入口）**已整格去掉**（第三百五十四轮，
     *   用户要求）：桌面设置改走「长按壁纸空白」，状态栏不再放任何可点的设置入口，
     *   左侧从设置边距 [EDGE] 起就是电量组；
     * - 参考图的 `468km` **续航块已整块删除**（2026-12-12，用户要求）——
     *   连同 `rangeKm` 字段、`drawRange`、`RANGE_*` 常量与本行最重的那笔字号一起清掉，
     *   左段从电量组开头。续航仍可在「首页 / 车况卡」里看，状态栏不再重复；
     * - **电量 / 油量两组**（2026-12-12 第二轮）：`[图标] 续航km 百分比` + 下方整组宽的绿条，
     *   见 [drawEnergyGroup]。电量组常显；油量组受设置开关 + 有无数据双重门槛
     *   （纯电车型没有油箱）；
     * - 参考图的**插头图标** → 2026-12-12 去掉：它表达的是「这一行有没有能量数据」，
     *   而电量组的绿色进度条已经把这层信息说清楚了，留着只占 50px 且与两组重复；
     * - `PRND` → 原样，当前挡点亮、其余压到弱色；
     * - **瞬时功率** → 参考图没有（用户点名要加），用「箭头 + 数字 + kW」表达驱动 / 回收；
     * - 参考图的**近光灯**图标 → 去掉（我们读不到灯光信号，画上去就是假数据），
     *   这一格让给**驾驶模式**（我们自己的入口：裸元素 + 强调色点，仍可点）。
     *
     * 全段共用一条基线（数字 / 挡位 / 文案的大写高度都对齐它）；
     * 图标 / 进度条 / 驾驶模式圆点则按**各自那组文字的大写高度中心**垂直居中
     * （不是按行中心 [cy]：行里字号有三档，共基线之后小字号天然偏下，
     * 图标若仍按行中心放，看起来就会「浮在文字上面」）。
     */
    private fun drawLeftCluster(canvas: Canvas, ink: WallpaperContrast.Ink, cy: Float) {
        // 基线：这一行**最重的那笔**（瞬时功率数字，27px 粗体）的大写高度中心对齐行中心。
        // 2026-12-12 续航块删除后，最重的笔从 `468km` 换成了功率数字，字号同为 27，值不变。
        val capH = POWER_TEXT_SIZE * CAP_RATIO
        val base = cy + capH / 2f
        // 2026-12-14（对齐车友版）：用户要求「瞬时功率 + 驾驶模式」整体上移 5px。
        // 只偏移这两项，电量/油量两组仍按行中心 cy 画，其余元素不动。
        val tailBase = base - LEFT_TAIL_LIFT_Y
        val tailCy = cy - LEFT_TAIL_LIFT_Y

        var x = EDGE

        // ① 电量组：图标 + 续航 km + 百分比 + 进度条（2026-12-12 第三轮版式，见 [drawEnergyGroup]）。
        //    条的颜色跟着电量图标走（绿）。
        x += drawEnergyGroup(
            canvas, ink, x, cy,
            icon = socIcon, rangeKm = rangeKm, pct = socPercent,
            from = ENERGY_SOC_A, to = ENERGY_SOC_B,
        )
        x += ENERGY_GROUP_GAP

        // ② 油量组：同一个样式，整组受设置开关控制 ——
        //    纯电车型没有油箱，关掉即整组消失；没读到油量也不画（不留 `-- km --%`）。
        //    条的颜色跟着油量图标走（蓝）。
        if (showFuel && fuelPercent >= 0) {
            x += drawEnergyGroup(
                canvas, ink, x, cy,
                icon = fuelIcon, rangeKm = fuelRangeKm, pct = fuelPercent,
                from = ENERGY_FUEL_A, to = ENERGY_FUEL_B,
            )
            x += ENERGY_GROUP_GAP
        }

        // ③ 瞬时功率（与驾驶模式一起上移 [LEFT_TAIL_LIFT_Y]，对齐车友版）
        x += drawPower(canvas, ink, x, tailBase)
        x += LEFT_GAP

        // ④ 能量 / 驾驶模式（**胶囊**，可点；命中中心与绘制一起上移）
        drawDriveMode(canvas, ink, x, tailBase, tailCy)
    }

    /**
     * **一个能量读数组**（2026-12-12 第三轮版式）：
     *
     * ```
     * ┌ 图标高度 = 文字顶 → 条底 ┐
     * [图标]  693km   62%
     *         ▓▓▓▓▓▓▓▓▓░░░░      ← 细圆角条，宽度 = 上面整行文字宽
     * ```
     *
     * 相对第二轮的修正（用户指出的三处不一致）：
     * 1. 续航数字与百分比**同字号**（[ENERGY_RANGE_SIZE] 就是 [ENERGY_VALUE_SIZE]）；
     * 2. 图标**高度 = 整块高度**（数字大写高 + [ENERGY_BAR_GAP] + [ENERGY_BAR_H]），
     *    宽度按原图宽高比推出，上下沿与「文字顶 / 条底」齐平；
     * 3. 进度条填充色由调用方按组传 [from] / [to] —— 电量绿、油量蓝，各跟各的图标。
     *
     * **垂直口径**：这一组是两行，不跟左段其他元素共基线。
     * 整块以行中心 [cy] 垂直居中 —— 条的下沿不会顶出玻璃条，
     * 数字的视觉中心正好落在行中心上。图标与**整块**同高同心，
     * 续航数字、`km`、百分比、`%` 全部踩同一条基线 [base]。
     *
     * 数值口径：`pct < 0` / `rangeKm < 0` 各自画 `--`（弱色），条只留底槽，**不拿 0 冒充**。
     *
     * @return 这一组占用的宽度（调用方据此往右排）
     */
    private fun drawEnergyGroup(
        canvas: Canvas,
        ink: WallpaperContrast.Ink,
        x: Float,
        cy: Float,
        icon: Bitmap?,
        rangeKm: Int,
        pct: Int,
        from: Int,
        to: Int,
    ): Float {
        val knownPct = pct in 0..100
        val knownRange = rangeKm >= 0

        // ① 垂直：整块以行中心居中；百分比的大写底边就是本组基线。
        val pctCap = ENERGY_VALUE_SIZE * CAP_RATIO
        val blockH = pctCap + ENERGY_BAR_GAP + ENERGY_BAR_H
        val top = cy - blockH / 2f
        val base = top + pctCap

        var gx = x

        // ② 图标：**高度 = 整块高度**（文字大写顶 → 条底），宽度按原图宽高比推出，
        //    这样图标上下沿与「文字顶 / 条底」齐平，而不是缩在文字那一行里偏小。
        //    解码失败时按同一比例留出空位，后面元素不左右跳。
        val iconAspect = icon?.let { it.width.toFloat() / it.height } ?: ENERGY_ICON_ASPECT
        val iconW = blockH * iconAspect
        if (icon != null) {
            energyBarPaint.isFilterBitmap = true
            canvas.drawBitmap(icon, null, RectF(gx, top, gx + iconW, top + blockH), energyBarPaint)
        }
        gx += iconW + ENERGY_ICON_GAP
        val barLeft = gx

        // ③ 续航：数字（粗体，与百分比同字号）+ `km`（单位档），同基线。
        val rangeStart = gx
        energyRangePaint.textSize = ENERGY_RANGE_SIZE
        energyRangePaint.textAlign = Paint.Align.LEFT
        energyRangePaint.color = if (knownRange) ink.text else ink.faint
        val rangeText = if (knownRange) rangeKm.toString() else ENERGY_UNKNOWN
        canvas.drawText(rangeText, gx, base, energyRangePaint)
        if (knownRange) {
            val nw = energyRangePaint.measureText(rangeText)
            energyUnitPaint.textSize = ENERGY_UNIT_SIZE
            energyUnitPaint.textAlign = Paint.Align.LEFT
            energyUnitPaint.color = ink.soft
            canvas.drawText(ENERGY_UNIT_KM, rangeStart + nw + ENERGY_UNIT_GAP, base, energyUnitPaint)
        }
        gx = rangeStart + ENERGY_RANGE_W + ENERGY_RANGE_GAP

        // ④ 百分比：数字（粗体，整组的主笔）+ `%`（单位档），同基线。
        //    **整串右对齐**：`%` 的右沿顶到进度条右端（= 本组右边界，2026-12-12 第四轮）。
        //    起点由「格宽 - 整串宽」算出来，所以 `9%` / `62%` / `100%` 的百分号
        //    永远贴在同一条竖线上，右侧不会留一段参差的空白。
        val pctStart = gx
        val pctRight = pctStart + ENERGY_VALUE_W
        val pctText = if (knownPct) pct.toString() else ENERGY_UNKNOWN
        energyValuePaint.textSize = ENERGY_VALUE_SIZE
        energyValuePaint.textAlign = Paint.Align.LEFT
        energyValuePaint.color = if (knownPct) ink.text else ink.faint
        energyUnitPaint.textSize = ENERGY_UNIT_SIZE
        energyUnitPaint.textAlign = Paint.Align.LEFT
        energyUnitPaint.color = ink.text
        val pctDigitsW = energyValuePaint.measureText(pctText)
        val pctUnitW = if (knownPct) energyUnitPaint.measureText(ENERGY_UNIT_PCT) else 0f
        val pctTextW = pctDigitsW + if (knownPct) ENERGY_UNIT_GAP + pctUnitW else 0f
        val pctTextStart = pctRight - pctTextW
        canvas.drawText(pctText, pctTextStart, base, energyValuePaint)
        if (knownPct) {
            canvas.drawText(
                ENERGY_UNIT_PCT, pctTextStart + pctDigitsW + ENERGY_UNIT_GAP, base, energyUnitPaint,
            )
        }
        gx = pctRight

        // ⑤ 进度条：贴着基线下方，左端从图标右边起、右端顶到百分比格末尾，
        //    也就是「条宽 = 这一组的文字宽」。填充按百分比走，最短留一个圆头。
        val barTop = base + ENERGY_BAR_GAP
        val barRight = gx
        val barRect = RectF(barLeft, barTop, barRight, barTop + ENERGY_BAR_H)
        val rad = ENERGY_BAR_H / 2f
        energyBarPaint.shader = null
        energyBarPaint.color = ink.faint
        canvas.drawRoundRect(barRect, rad, rad, energyBarPaint)
        val span = barRight - barLeft
        if (knownPct && pct > 0 && span > 0f) {
            val fw = maxOf(ENERGY_BAR_H, span * pct / 100f)
            energyBarPaint.shader = LinearGradient(
                barLeft, 0f, barLeft + fw, 0f, from, to, Shader.TileMode.CLAMP,
            )
            barRect.right = barLeft + fw
            canvas.drawRoundRect(barRect, rad, rad, energyBarPaint)
            energyBarPaint.shader = null
        }

        return gx - x
    }

    /**
     * **瞬时功率**（本轮新增）：方向箭头 + 数字 + `kW`。
     *
     * - 驱动（正）：白色 **▲** + 白色数字；
     * - 回收 / 充电（负）：绿色 **▼** + 带负号的绿色数字；
     * - 读不到：`-- kW` 弱色，**箭头位仍然留空占位**，读数在「有 / 没有」
     *   之间切换时整段不左右跳。
     *
     * @return 这一段占用的宽度
     */
    private fun drawPower(canvas: Canvas, ink: WallpaperContrast.Ink, x: Float, base: Float): Float {
        val v = powerKw
        val known = v != null && !v.isNaN()
        val regen = known && v!! < -POWER_DEADBAND
        val color = when {
            !known -> ink.faint
            regen -> Skin.OK
            else -> ink.text
        }

        // 箭头：与数字的大写高度同高、垂直居中
        val capH = POWER_TEXT_SIZE * CAP_RATIO
        val arrowTop = base - capH / 2f - POWER_ARROW_H / 2f
        if (known) {
            arrowPaint.color = color
            val tri = Path()
            if (regen) {
                tri.moveTo(x, arrowTop)
                tri.lineTo(x + POWER_ARROW_W, arrowTop)
                tri.lineTo(x + POWER_ARROW_W / 2f, arrowTop + POWER_ARROW_H)
            } else {
                tri.moveTo(x, arrowTop + POWER_ARROW_H)
                tri.lineTo(x + POWER_ARROW_W, arrowTop + POWER_ARROW_H)
                tri.lineTo(x + POWER_ARROW_W / 2f, arrowTop)
            }
            tri.close()
            canvas.drawPath(tri, arrowPaint)
        }

        var px = x + POWER_ARROW_W + POWER_ARROW_GAP
        powerPaint.textSize = POWER_TEXT_SIZE
        powerPaint.typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        powerPaint.textAlign = Paint.Align.LEFT
        powerPaint.color = color
        val num = if (known) {
            val a = kotlin.math.abs(v!!)
            val mag = if (a >= 100f) {
                String.format(Locale.CHINA, "%.0f", a)
            } else {
                String.format(Locale.CHINA, "%.1f", a)
            }
            // U+2212（真减号），比 ASCII 连字符窄、也不会被当成连读
            if (regen) "\u2212$mag" else mag
        } else {
            POWER_UNKNOWN
        }
        canvas.drawText(num, px, base, powerPaint)
        px += powerPaint.measureText(num) + POWER_UNIT_GAP

        powerUnitPaint.textSize = POWER_UNIT_SIZE
        powerUnitPaint.textAlign = Paint.Align.LEFT
        powerUnitPaint.color = when {
            !known -> ink.faint
            regen -> Skin.OK
            else -> ink.soft
        }
        canvas.drawText(POWER_UNIT, px, base, powerUnitPaint)
        px += powerUnitPaint.measureText(POWER_UNIT)

        return px - x
    }

    /**
     * 驾驶模式：**卡片胶囊**（对齐车友版 2026-12-14，按用户给的参考图重做）。
     *
     * 参考图是一枚**贴着文字的紧凑胶囊**：白底 + 淡描边，左侧一颗小蓝点，右侧
     * 「舒适模式」蓝灰文字。这一版把**绘制**与**命中**拆开：胶囊本体用
     * [DRIVE_CHIP_H]（贴文字），命中区仍用 [DRIVE_HIT_H]（手指友好），
     * 宽度与旧版一致（参考图胶囊宽/文字宽 ≈ 1.6，我们也是 1.6，只压高度、不动宽）。
     *
     * 配色：底板 [chipFill] = [WallpaperContrast.Ink.surface]、描边 [chipStroke] = [.stroke]，
     * 跟着壁纸明暗成套切换（不会深底深字）；**圆点与文字同色** [chipInk]：
     * 日间 = 参考图取色 [DRIVE_CHIP_INK_DAY]（≈#177BAE），夜间 = 同色相提亮
     * [DRIVE_CHIP_INK_NIGHT]。
     *
     * 垂直对齐：文字基线是整行共用的 [base]，其视觉中心在
     * `base − DRIVE_TEXT_SIZE × CAP_RATIO / 2`；胶囊本体 / 圆点 / 文字统一对齐这条线，
     * 三者同轴，不会出现「圆点在上、文字在下」的错位。
     *
     * 命中判定只看 [assistRect]、绘制胶囊落在它**内部**（上下居中），
     * 所以点胶囊一定命中，「画在哪就点在哪」仍然成立。
     */
    private fun drawDriveMode(
        canvas: Canvas,
        ink: WallpaperContrast.Ink,
        x: Float,
        base: Float,
        cy: Float,
    ) {
        textPaint.textSize = DRIVE_TEXT_SIZE
        textPaint.textAlign = Paint.Align.LEFT
        val label = assistText.ifBlank { DRIVE_FALLBACK }
        val labelW = textPaint.measureText(label)
        val contentW = DRIVE_DOT + DRIVE_DOT_GAP + labelW
        assistRect.set(
            x - DRIVE_PAD,
            cy - DRIVE_HIT_H / 2f,
            x + contentW + DRIVE_PAD,
            cy + DRIVE_HIT_H / 2f,
        )
        // 文字视觉中心线：文字基线是整行共用的 base，其大写高度中心在 base − 半字高。
        val textCenterY = base - DRIVE_TEXT_SIZE * CAP_RATIO / 2f
        // 胶囊本体 = 命中区左右不变，上下压到 DRIVE_CHIP_H 并对齐文字中心线。
        chipRect.set(
            assistRect.left,
            textCenterY - DRIVE_CHIP_H / 2f,
            assistRect.right,
            textCenterY + DRIVE_CHIP_H / 2f,
        )
        val radius = DRIVE_CHIP_H / 2f
        val dotCx = x + DRIVE_DOT / 2f
        // 圆点与文字统一成参考图那颗蓝（日间取色 / 夜间提亮）。
        val chipInk = if (Skin.isNight) DRIVE_CHIP_INK_NIGHT else DRIVE_CHIP_INK_DAY
        // 整枚胶囊 + 内容作为一个整体缩放，按压的落点才明确。
        withPress(canvas, "assist", x + contentW / 2f, textCenterY) {
            chipFill.color = ink.surface
            chipStroke.color = ink.stroke
            canvas.drawRoundRect(chipRect, radius, radius, chipFill)
            canvas.drawRoundRect(chipRect, radius, radius, chipStroke)
            iconFill.color = chipInk
            canvas.drawCircle(dotCx, textCenterY, DRIVE_CHIP_DOT / 2f, iconFill)
            textPaint.color = chipInk
            canvas.drawText(label, dotCx + DRIVE_DOT / 2f + DRIVE_DOT_GAP, base, textPaint)
        }
    }

    /**
     * 驾驶模式的**点击命中区**（只读，测试用）。
     *
     * 「画在哪就点在哪」不能靠肉眼：命中判定与绘制共用 [assistRect]，
     * 这里把它交出去，单测才能点它**真正的中心**，而不是猜一个坐标。
     */
    fun driveModeHitBounds(): RectF = RectF(assistRect)

    /**
     * 右侧整行（**裸元素，全部无底板**，从右往左排）。
     *
     * 顺序：时间 → 连接类图标（信号/WiFi/蓝牙/热点）→ 天气（图标 + 温度）
     * → 位置（定位针 + 城市）。
     *
     * ⚠️ **2026-12-12 起这一行不再有油量**：原先的「油量% + 油箱图标」整段删除，
     * 油量改到**左段**成为独立一组（见 [drawEnergyGroup]，图标 + 「油量」+ 进度条 + 百分比），
     * 由设置页「顶部状态栏显示项 → 状态栏显示油量」开关控制。
     */
    private fun drawRightRow(canvas: Canvas, ink: WallpaperContrast.Ink, cy: Float) {
        // 右侧边距与左侧**不一样**：画板左侧 28、右侧 ≈41（实测 17:10 的右边缘在 1877）。
        // 这里用一个独立常量，免得为了让右边对上而把左边推歪。
        val end = width - EDGE_RIGHT
        var x = end

        // 时间（设计稿里是这一行最重的一块：17px 粗体）
        if (showClock) {
            clockPaint.textSize = CLOCK_TEXT_SIZE
            clockPaint.typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            clockPaint.textAlign = Paint.Align.LEFT
            clockPaint.color = ink.text
            val clockW = clockPaint.measureText(clockText)
            canvas.drawText(clockText, x - clockW, baselineCentered(clockPaint, cy), clockPaint)
            x -= clockW + CLOCK_GAP
        }

        // 2026-12-12：**右侧油量已整段删除**。
        // 原来这里是「油量% + 油箱图标」，现已挪到**左段**成为独立一组
        // （[drawEnergyGroup]），显隐仍由设置页同一个开关（[showFuel]）控制。
        // 右侧从此只剩「时间 / 连接类图标 / 天气位置」，纯信息展示，不再有能量数据。

        // 「时间之前」的整段（连接图标 / 天气 / 位置）统一上抬 [RIGHT_ICON_LIFT]。
        //
        // 对齐车友版 2026-12-14：日期的墨迹中心比这一行几何中心高约 1.5px
        // （中文字面框 ascent 0.88em / descent 0.12em，而 [baselineCentered] 用的是
        // 字体 ascender/descender 的中点，两者差 ~0.04em，29px 时约 1.2px），
        // 图标又正好压在几何中心上 —— 于是「图标 / 温度」看起来比日期低一档。
        // 只抬这一段，日期不动（它是这一行的视觉基准）。
        val icy = cy - RIGHT_ICON_LIFT

        // 连接类图标（第138轮）：按真实状态 + 用户自定义显隐开关绘制。
        //
        // 2026-12-14（对齐车友版）：**改成按「墨迹」排布**。
        // 原来每个图标都占一个固定方格，可蓝牙的墨迹又高又瘦、WiFi 又扁又宽 ——
        // 方格一样大，看起来却一大一小、一高一低。现在每个图标先按自己的墨迹框
        // [inkOf] 等比塞进 [ICON_INK_W]×[ICON_INK_H] 的光学框，再把**墨迹中心**
        // 压到行中心 icy 上，最后按**实际墨迹宽度**推进 x。
        for (slot in statusSlots) {
            val allowed = when (slot.kind) {
                SystemStatusPolicy.Kind.CELLULAR -> showCellular
                SystemStatusPolicy.Kind.WIFI, SystemStatusPolicy.Kind.HOTSPOT -> showWifi
                SystemStatusPolicy.Kind.BLUETOOTH -> showBluetooth
            }
            if (!allowed) continue
            val inkW = statusIconInkWidth(slot.kind)
            drawStatusIcon(canvas, x - inkW / 2f, icy, slot)
            x -= inkW + ICON_GAP
        }

        // 天气 + 位置：支持各自独立显隐（REQ-20261203-02）
        if (showLocation || showWeather) {
            x -= drawWeatherAndLocation(canvas, ink, icy, x)
        }
    }

    /**
     * 按**墨迹**绘制一个连接图标：把 26×26 内部坐标系里的墨迹框等比缩放，
     * 让墨迹中心落在 `(cx, cy)`，并按 [ICON_INK_W] × [ICON_INK_H] 的光学框约束大小。
     *
     * 为什么不用「固定方格 + 统一缩放」（对齐车友版）：各图标墨迹的宽高比差得远
     * （蓝牙又高又瘦、WiFi 又扁又宽），同一个缩放系数下高的顶到框外、扁的只占半框，
     * 视觉上就是「大小不一、高低不齐」。换成按墨迹归一化之后，
     * 每个图标的最大边都约占 26~31px，且中线一致。
     */
    private fun drawStatusIcon(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        slot: SystemStatusPolicy.Slot,
    ) {
        val ink = inkOf(slot.kind)
        val k = inkScale(ink)
        canvas.save()
        canvas.translate(cx, cy)
        canvas.scale(k, k)
        canvas.translate(-ink.cx, -ink.cy)
        drawStatusSlot(canvas, slot)
        canvas.restore()
    }

    /** 某个连接图标排布时实际要占的宽度（已按光学框缩放）。 */
    private fun statusIconInkWidth(kind: SystemStatusPolicy.Kind): Float {
        val ink = inkOf(kind)
        return ink.w * inkScale(ink)
    }

    /**
     * 连接图标在 **26×26 内部坐标系**里的真实墨迹框。
     *
     * 含描边的**外沿**（描边是居中描的，所以每边要算半线宽），
     * [cx] / [cy] 是墨迹的几何中心 —— 归一化时就按它对齐行中心。
     */
    private class Ink(val w: Float, val h: Float, val cx: Float, val cy: Float)

    private fun inkOf(kind: SystemStatusPolicy.Kind): Ink = when (kind) {
        // 蓝牙：一笔画完的卢恩字形，墨迹 15.6 × 21.6，中心 (13, 13)
        SystemStatusPolicy.Kind.BLUETOOTH -> Ink(15.6f, 21.6f, 13f, 13f)
        // WiFi：点 (13,20) r2.1 + 最外弧 r12.0、线宽 2.2 → 宽 19.2、y6.9..22.1，中心 (13, 14.5)
        SystemStatusPolicy.Kind.WIFI -> Ink(19.2f, 15.2f, 13f, 14.5f)
        // 热点：两个方环 x2.2..23.8 / y5.2..20.8、线宽 2.2 → 23.8 × 17.8，中心 (13, 13)
        SystemStatusPolicy.Kind.HOTSPOT -> Ink(23.8f, 17.8f, 13f, 13f)
        // 信号：四根条 x0..23.5 / y1..22（含 1.2 描边的空心态外沿），中心 (11.75, 11.5)
        SystemStatusPolicy.Kind.CELLULAR -> Ink(24.7f, 22.4f, 11.75f, 11.5f)
    }

    /** 把一个墨迹框塞进 [ICON_INK_W] × [ICON_INK_H] 所需的缩放系数（等比、取小者）。 */
    private fun inkScale(ink: Ink): Float = minOf(ICON_INK_W / ink.w, ICON_INK_H / ink.h)

    /**
     * 让一段文字的**字面框中心**落在 [cy] 上的基线 y。
     *
     * 右侧这一行原先都写 `cy + textSize / 3f`（经验值），字号一变、字体一换，
     * 这个 1/3 就和真实字面框（`ascent..descent`）对不上 ——
     * 中文字体 ascent ≈ −1.0em、descent ≈ 0.3em，真实中心在 `cy + 0.35em`。
     * 右侧那排连接图标、天气图标都是按**墨迹中心**对齐 cy 的，
     * 文字偏高就整体「不在一条中心线上」，所以统一改成按字体度量算。
     */
    private fun baselineCentered(paint: Paint, cy: Float): Float {
        val fm = paint.fontMetrics
        return cy - (fm.ascent + fm.descent) / 2f
    }

    /**
     * 「位置 + 天气」段（第四轮新增；**第八十二轮**挪到右侧图标行；
     * **第三百轮**按设计稿改成**裸元素**，不再各带一个圆角胶囊底板）。
     *
     * 位置取天气链路带回来的**城市名**，天气取同一个链路的**天气文案 + 温度**，
     * 所以状态栏和第一页天气卡显示的一定是同一份数据。
     *
     * 段内顺序（从左往右）：位置（定位针 + 城市）→ 天气（图标 + 温度），
     * 与画板 `Main.png` 一致（`📍 尤奇亚 …… 4°`）。
     *
     * @param cy 状态栏这一行的中心 y
     * @param rightX 这一段的**右边界**（连接图标的左边）
     * @return 这一段占用的宽度（调用方据此继续往左排）
     */
    private fun drawWeatherAndLocation(
        canvas: Canvas,
        ink: WallpaperContrast.Ink,
        cy: Float,
        rightX: Float,
    ): Float {
        val hasLocation = locationText.isNotEmpty()
        val city = if (hasLocation) locationText else LOCATION_PENDING
        val temp = weatherTemp
        val tempText = if (temp != null) "$temp°" else TEMP_UNKNOWN

        locationPaint.textSize = LOCATION_TEXT_SIZE
        // 第223轮：文字跟着壁纸明暗走；第三百轮去掉底板后这一点更重要了 ——
        // 裸字压在壁纸上，颜色选错就是「看不见」，不是「丑」。
        locationPaint.color = if (hasLocation) ink.soft else ink.faint
        tempPaint.textSize = TEMP_TEXT_SIZE
        tempPaint.color = if (temp != null) ink.text else ink.faint
        locationPaint.textAlign = Paint.Align.LEFT
        tempPaint.textAlign = Paint.Align.LEFT

        val cityW = locationPaint.measureText(city)
        val tempW = tempPaint.measureText(tempText)

        // 城市名过长时截断（第八十二轮的老规矩：这一段是从右往左排的，
        // 地名一长就会顶到正中的翻页点上）。
        val maxCityW = LOC_MAX_W - (PIN_W + PIN_GAP)
        val cityText = if (cityW > maxCityW) clipEllipsis(city, maxCityW) else city
        val cityWW = if (cityW > maxCityW) locationPaint.measureText(cityText) else cityW

        val wxW = if (showWeather) WX_ICON_W + WX_ICON_GAP + tempW else 0f
        val locW = if (showLocation) PIN_W + PIN_GAP + cityWW else 0f
        val gapW = if (showLocation && showWeather) WEATHER_LOCATION_GAP else 0f
        val total = locW + gapW + wxW
        if (total <= 0f) return 0f
        val x = rightX - total

        // ① 位置：定位针 + 城市名（裸）
        if (showLocation) {
            drawLocationPin(canvas, x + PIN_W / 2f, cy)
            canvas.drawText(
                cityText,
                x + PIN_W + PIN_GAP,
                baselineCentered(locationPaint, cy),
                locationPaint,
            )
        }

        // ② 天气：图标 + 温度（裸）
        if (showWeather) {
            val wxX = x + locW + gapW
            val wxCx = wxX + WX_ICON_W / 2f
            canvas.save()
            canvas.scale(WX_ICON_SCALE, WX_ICON_SCALE, wxCx, cy)
            WeatherGlyphs.draw(
                canvas,
                wxCx,
                cy,
                weatherSky,
                if (temp != null) ink.text else ink.faint,
                WX_ICON_STROKE / WX_ICON_SCALE,
            )
            canvas.restore()
            canvas.drawText(
                tempText,
                wxX + WX_ICON_W + WX_ICON_GAP,
                baselineCentered(tempPaint, cy),
                tempPaint,
            )
        }

        return total
    }

    /**
     * 把文本截到不超过 [maxW]（超出部分用「…」收尾）。
     *
     * 与 `ScenePage.clipLabel` 同一套口径：**先按整串量，超了就一个字一个字地截**，
     * 保证截完的宽度真的塞得进上限里。
     */
    private fun clipEllipsis(s: String, maxW: Float): String {
        if (s.isEmpty()) return s
        if (locationPaint.measureText(s) <= maxW) return s
        var out = s
        while (out.isNotEmpty() && locationPaint.measureText("$out…") > maxW) out = out.dropLast(1)
        return "$out…"
    }

    /** 定位针（一个水滴形轮廓 + 中心点）。 */
    private fun drawLocationPin(canvas: Canvas, cx: Float, cy: Float) {
        // 第六十三轮：定位针跟着字与图标一起放大（[PIN_SCALE]），
        // 描边宽度由 canvas 缩放一起放大，比例不变。
        canvas.save()
        canvas.scale(PIN_SCALE, PIN_SCALE, cx, cy)
        val p = Path().apply {
            moveTo(cx, cy + 6.7f)
            cubicTo(cx - 5.3f, cy + 0.7f, cx - 4.7f, cy - 6.7f, cx, cy - 6.7f)
            cubicTo(cx + 4.7f, cy - 6.7f, cx + 5.3f, cy + 0.7f, cx, cy + 6.7f)
            close()
        }
        pinPaint.color = Skin.overlayTop.soft
        canvas.drawPath(p, pinPaint)
        canvas.drawCircle(cx, cy - 2.7f, 2f, pinDotPaint)
        canvas.restore()
    }

    /**
     * 蓝牙（[SystemStatusPolicy.Kind.BLUETOOTH]）。
     *
     * @param emphasized 已连接 → 强调色；只是「已开启」→ 弱色。
     */
    private fun drawBluetooth(canvas: Canvas, x: Float, y: Float, emphasized: Boolean) {
        // 对齐车友版 2026-12-13：按卢恩字形（ᛒ / Bjarkan）**一笔画完**。
        //
        // 旧画法墨迹 14×24（又高又瘦，几乎顶满 26 的框），与旁边的 WiFi、天气太阳
        // 一对比就是「蓝牙看着最大」。现在墨迹收到 15.6×21.6：
        // 中轴 x=13，上下顶点 y3.5 / 22.5，两个右顶点 y8.25 / 17.75，
        // 两个左折点 x6.5，对角线在 (13,13) 交叉 —— 一笔连续，没有多余收尾。
        val paint = Paint(iconPaint).apply {
            color = if (emphasized) Skin.overlayTop.accent else Skin.overlayTop.text
            strokeWidth = 2.6f
            strokeJoin = Paint.Join.ROUND
        }
        val p = Path().apply {
            moveTo(x + 6.5f, y + 17.75f)
            lineTo(x + 19.5f, y + 8.25f)
            lineTo(x + 13f, y + 3.5f)
            lineTo(x + 13f, y + 22.5f)
            lineTo(x + 19.5f, y + 17.75f)
            lineTo(x + 6.5f, y + 8.25f)
        }
        canvas.drawPath(p, paint)
    }

    /**
     * 热点（[SystemStatusPolicy.Kind.HOTSPOT]）。
     *
     * ## 形状（第三百三十五轮重画：苹果的「双环链条」）
     *
     * 用户反馈「热点图标太丑，与其他图标不协调」，并点名要**苹果的热点图标**。
     *
     * 苹果 iOS 状态栏的 Personal Hotspot 图标就是**两个交扣的圆角方环**
     * （SF Symbol `personalhotspot`：一条链子扣着另一条链子，
     * 也被描述成「两个交叠的环 / 链条链接」）——
     * 与「设备 + 辐射弧」那种「发射塔」画法完全不同。
     *
     * 所以这里画成**上下交扣的两个圆角方环**：
     * - 上环偏左、下环偏右，中间交扣 ⇒ 一眼就是「链条链接」；
     * - 线条粗细（2.2）与 WiFi / 蓝牙一致 ⇒ 与其他图标协调；
     * - 轮廓与 WiFi（点 + 弧）、蜂窝（竖条）**完全不同** ⇒ 不会认错。
     *
     * ## 强调色 / 角标
     *
     * 只有 [SystemStatusPolicy.Slot.clients] > 0（确实有设备连入）才用 `accentLight`，
     * 并在右上角画设备数角标；只是「开着」或设备数读不到时用普通墨色、不画角标。
     * 角标文案 / 字号 / 外框由 [StatusIconLayout] 计算（纯逻辑，单测钉死）。
     *
     * @param clients 已连接设备数；`-1` / `0` 不画角标
     * @param emphasized 是否有设备连入（用强调色）
     */
    private fun drawHotspot(
        canvas: Canvas,
        x: Float,
        y: Float,
        clients: Int,
        emphasized: Boolean,
    ) {
        val color = if (emphasized) Skin.overlayTop.accentLight else Skin.overlayTop.text
        val p = Paint(iconPaint).apply {
            this.color = color
            strokeWidth = 2.2f
            style = Paint.Style.STROKE
        }
        // 苹果「双环链条」：两个交扣的圆角方环（上环偏左、下环偏右）。
        // 内部坐标 26×26，整体占 x2..x24 / y5..y21。
        val linkW = 11.4f
        val linkH = 8.2f
        // 上环
        tmp.set(x + 2.2f, y + 5.2f, x + 2.2f + linkW, y + 5.2f + linkH)
        canvas.drawRoundRect(tmp, 3.4f, 3.4f, p)
        // 下环（向右下错开，形成交扣）
        tmp.set(x + 26f - 2.2f - linkW, y + 26f - 5.2f - linkH, x + 26f - 2.2f, y + 26f - 5.2f)
        canvas.drawRoundRect(tmp, 3.4f, 3.4f, p)

        val text = StatusIconLayout.hotspotBadgeText(clients) ?: return
        badgePaint.textSize = StatusIconLayout.BADGE_TEXT_SIZE
        badgePaint.color = color
        val box = StatusIconLayout.hotspotBadgeBox(badgePaint.measureText(text))
        canvas.drawText(text, x + box.right, y + box.bottom - badgePaint.descent(), badgePaint)
    }

    /**
     * WiFi（[SystemStatusPolicy.Kind.WIFI]）。
     *
     * ## 分档（Phase 1 修正）
     *
     * - `level >= 0`：一个点 + `level` 段弧（**0 格 = 只有点**，1..4 段弧）；
     * - `level == -1`（读不到）：只画点，**弱色** —— 不假装满格。
     *
     * 旧实现只画 `min(level, 3)` 段、且弧心在图标上方（`13, 14`），
     * 四格信号看起来还是三格、弧也没从圆点发散出去；现在弧心与圆点同在 `(13, 21)`，
     * 四段弧的半径由 [StatusIconLayout] 之外的固定档位给出。
     */
    private fun drawWifi(canvas: Canvas, x: Float, y: Float, level: Int) {
        val known = level >= 0
        // 第222轮：同 [drawBluetooth]。
        val color = if (known) Skin.overlayTop.text else Skin.overlayTop.faint
        val dot = Paint(iconFill).apply { this.color = color }
        // 对齐车友版 2026-12-13：圆心从贴底的 (13,21) 提到 (13,20)，
        // 三段弧半径 4.8 / 8.4 / 12.0（等距 3.6），线宽 2.2，圆点 r2.1。
        // 墨迹变成 19.2 × 15.2、完整落在 26 框内，再由 [inkOf] 统一归一化对齐。
        // **四段弧改三段**：四段在 31px 显示尺寸下弧间距不足 1px，糊成一片；
        // 满格也只画三段，靠弧的疏密已足够区分强弱。
        val cx = x + 13f
        val cy = y + 20f
        canvas.drawCircle(cx, cy, 2.1f, dot)

        val arcCount = StatusIconLayout.wifiArcCount(level)
        if (arcCount == 0) return
        val arc = Paint(iconPaint).apply {
            this.color = color
            strokeWidth = 2.2f
        }
        for (i in 0 until arcCount) {
            val r = StatusIconLayout.WIFI_ARC_R0 + i * StatusIconLayout.WIFI_ARC_STEP
            tmp.set(cx - r, cy - r, cx + r, cy + r)
            canvas.drawArc(tmp, 225f, 90f, false, arc)
        }
    }

    /**
     * 蜂窝信号（[SystemStatusPolicy.Kind.CELLULAR]）。
     *
     * 三种状态必须**一眼可分**（见 [SystemStatusPolicy.SignalState]）：
     *
     * - [SystemStatusPolicy.SignalState.NORMAL]：`level` 根亮条 + 其余弱色空条；
     * - [SystemStatusPolicy.SignalState.NO_SIGNAL]：四根**实心弱条** + 一条斜线（飞行模式 / 无卡）；
     * - [SystemStatusPolicy.SignalState.UNKNOWN]：四根**空心条**（读不到，不伪装成满格，
     *   也不能跟「0 格」的实心弱条长得一样）。
     *
     * ## 第三百三十五轮：UNKNOWN 不再用灰色
     *
     * 用户反馈「有网络但显示没网络，颜色不好，灰色显得像是没有信号」。
     *
     * 旧实现 UNKNOWN 用 `Skin.overlayTop.faint`（弱色）画空心条 ——
     * 而 `faint` 是「弱 / 关闭」语义色，于是**「读不到」看起来就是「没信号」**。
     *
     * 现在 UNKNOWN 用**正常墨色**画空心条：
     * - 实心 = 有信号；
     * - 空心（正常墨色）= 有链路、强度未知；
     * - 实心弱条 + 斜线 = 明确没信号。
     */
    private fun drawCellular(
        canvas: Canvas,
        x: Float,
        y: Float,
        level: Int,
        signal: SystemStatusPolicy.SignalState,
    ) {
        // 第222轮：同 [drawBluetooth]。
        val on = Paint(iconFill).apply { color = Skin.overlayTop.text }
        val off = Paint(iconFill).apply { color = Skin.overlayTop.faint }
        for (i in 0..3) {
            val h = 6f + i * 5f
            val bar = RectF(x + i * 6.5f, y + 22f - h, x + i * 6.5f + 4f, y + 22f)
            when (signal) {
                SystemStatusPolicy.SignalState.NORMAL ->
                    canvas.drawRoundRect(bar, 2f, 2f, if (i < level) on else off)
                SystemStatusPolicy.SignalState.NO_SIGNAL ->
                    canvas.drawRoundRect(bar, 2f, 2f, off)
                SystemStatusPolicy.SignalState.UNKNOWN -> {
                    // 内缩 0.6，让 1.2 的描边完整落在条内，看起来是「空心的四根」。
                    val hollow = RectF(bar.left + 0.6f, bar.top + 0.6f, bar.right - 0.6f, bar.bottom - 0.6f)
                    val stroke = Paint(iconPaint).apply {
                        // 第三百三十五轮：用**正常墨色**而不是弱色 ——
                        // 灰色是「弱 / 关闭」的语义色，用在这里会被读成「没网络」。
                        color = Skin.overlayTop.text
                        strokeWidth = 1.2f
                    }
                    canvas.drawRoundRect(hollow, 1.4f, 1.4f, stroke)
                }
            }
        }
        if (signal == SystemStatusPolicy.SignalState.NO_SIGNAL) {
            val slash = Paint(iconPaint).apply {
                color = Skin.overlayTop.text
                strokeWidth = 2.2f
            }
            canvas.drawLine(x + 2f, y + 23.5f, x + 23.5f, y + 1.5f, slash)
        }
    }

    /**
     * 画一个状态槽（第138轮）。
     *
     * 槽的种类 / 等级 / 是否强调都由 [SystemStatusPolicy] 决定，
     * 这里只做「怎么画」。
     */
    private fun drawStatusSlot(
        canvas: Canvas,
        slot: com.cardesk.launcher.core.SystemStatusPolicy.Slot,
    ) {
        when (slot.kind) {
            com.cardesk.launcher.core.SystemStatusPolicy.Kind.CELLULAR ->
                drawCellular(canvas, 0f, 0f, slot.level, slot.signal)
            com.cardesk.launcher.core.SystemStatusPolicy.Kind.WIFI ->
                drawWifi(canvas, 0f, 0f, slot.level)
            com.cardesk.launcher.core.SystemStatusPolicy.Kind.HOTSPOT ->
                drawHotspot(canvas, 0f, 0f, slot.clients, slot.emphasized)
            com.cardesk.launcher.core.SystemStatusPolicy.Kind.BLUETOOTH ->
                drawBluetooth(canvas, 0f, 0f, slot.emphasized)
        }
    }

    private var downHit = false

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                // 只有命中左段最后一个元素（能量/驾驶模式）才消费事件，其余位置放行给下层页面。
                // 第三百五十四轮：左上角的设置齿轮整格去掉，这一行现在只剩一个可点目标。
                downHit = assistRect.contains(event.x, event.y)
                // 按下就缩（命中判定与点击完全一致，不改行为）。
                // 没命中就**不启动**动画 —— 这一层本来就不消费事件。
                if (downHit) startPress("assist")
                return downHit
            }
            MotionEvent.ACTION_UP -> {
                if (downHit && assistRect.contains(event.x, event.y)) {
                    Logx.event(LogTags.DOCK, "状态栏驾驶模式胶囊点击", "assist" to assistText)
                    onAssist?.invoke()
                }
                downHit = false
                endPress()
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                downHit = false
                endPress()
                return false
            }
        }
        return downHit
    }

    // --------------------------------------------------------------- 按压反馈

    /**
     * 按下时把该区域缩放到 [MotionSpec.PRESS_SCALE]，抬起回 1.0。
     *
     * 只缩**被按的那一块**（围绕它自己的中心）——
     * 状态栏其余内容不跟着动，才看得出按的是齿轮还是驾驶模式。
     */
    private fun withPress(canvas: Canvas, region: String, cx: Float, cy: Float, block: () -> Unit) {
        val s = if (pressedRegion == region) pressScale else 1f
        canvas.save()
        if (s != 1f) canvas.scale(s, s, cx, cy)
        block()
        canvas.restore()
    }

    private fun startPress(region: String?) {
        pressedRegion = region
        pressAnimator?.cancel()
        pressAnimator = ValueAnimator.ofFloat(pressScale, MotionSpec.PRESS_SCALE).apply {
            duration = MotionSpec.PRESS_DOWN_DURATION
            // 按下用标准减速：起步快、尾巴长 —— 手指还没抬起来就看到缩放了。
            interpolator = Motion.STANDARD
            addUpdateListener { pressScale = it.animatedValue as Float; invalidate() }
        }.also { it.start() }
    }

    private fun endPress() {
        pressedRegion = null
        pressAnimator?.cancel()
        pressAnimator = ValueAnimator.ofFloat(pressScale, 1f).apply {
            duration = MotionSpec.PRESS_UP_DURATION
            // 松手带回弹：略微冲过 1 再回来，按键才「活」。
            interpolator = Motion.REBOUND
            addUpdateListener { pressScale = it.animatedValue as Float; invalidate() }
        }.also { it.start() }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(Design.W.toInt(), Design.H.toInt())
    }

    companion object {
        // ================================================================
        // 第五十二轮：状态栏整行元素**统一缩到 2/3**
        //
        // 第四十三轮缩小过一档 → 第四十四轮恢复成原值
        // 第五十二轮用户再要求「缩小到目前的 2/3」。
        //
        // 缩放口径：**每一项 × 2/3 后取整**，行内相对关系保持不变。
        //   左右边距 44 → 29
        //   顶边距 26 → 17，行高 64 → 43（行底 60）
        //   头像 54 → 36，圆角 18 → 12，字号 26 → 17
        //   胶囊 高 44 → 29、间距 18 → 12、状态点 12 → 8、
        //              内边距 22/12/22 → 15/8/15、文案 20 → 13
        //   连接图标 26 → 17（相邻间距 22 → 15）
        //   燃油图标 24 → 16、燃油百分比 20 → 13、间距 6 → 4
        //   时钟 38 → 25、与燃油百分比间距 18 → 12
        //   位置/天气胶囊 高 44 → 29、内边距 16 → 11、字号 20/26 → 13/17
        //
        // 内容基线随之由 **110 → 73**（= 110 × 2/3），
        // 页面内容整体上移，不留空白带。
        //
        // ----------------------------------------------------------------
        // 第六十三轮：**行内元素放大一档**（字 + 图标），**行本身大小不动**。
        //
        // 用户反馈：「状态栏的字和图标放大一点，状态栏上下都有一段空间」，
        // 要求「不要调整状态栏的整体大小」。
        //
        // 口径 = **行（band）一个字都不动**：[ROW_TOP] / [ROW_H] / [EDGE]
        // 全部保持第五十二轮的值；只把行内的字与图标放大。
        // 行内元素都是**垂直居中**的，字号图标一大，
        // 元素上下留白自然就收窄了 —— 这正是用户要的效果。
        //
        // 放大幅度取「2/3」与「原值」之间（约为原值的 0.8~0.85）：
        //   头像 36 → 40，圆角 12 → 13，字号 17 → 21
        //   胶囊 高 29 → 34、圆角 15 → 17、状态点 8 → 10、
        //            内边距 15/8/15 → 16/9/16、文案 13 → 17
        //   连接图标 17 → 22（相邻间距 17 → 18）
        //   燃油图标 16 → 21、燃油百分比 13 → 17、间距 13 → 14
        //   时钟 25 → 32、与燃油百分比间距 17 → 18
        //   位置/天气胶囊 高 29 → 34、内边距 15 → 16、字号 13/17 → 17/22
        //   定位针 描边形状整体 ×1.3
        // ================================================================
        //
        // 第三百零二轮：**行内文字 / 图标 / 胶囊整体放大 1.3~1.5 倍**
        // （用户反馈「留白多，但图标和文字较小」）。
        //
        // 口径（每项 = 第三百轮值 × 放大倍数后取整）：
        //   行带 ROW_TOP 5 → 8、ROW_H 33 → 39（行中心 21.5 → 27.5，
        //     容纳放大后的 46 高元素；行底 47，内容区仍从 73 起）
        //   设置方块 34 → 46（×1.35），圆角 12 → 16，
        //     齿轮外径半径 8.6 → 11.6 / 齿根 6.2 → 8.4 / 中心孔 2.6 → 3.5
        //   驾驶胶囊 高 34 → 46、圆角 17 → 23、状态点 8 → 11、
        //     内边距 14/8/14 → 18/11/18、文案 14 → 19（×1.36）
        //   连接图标 18 → 25（×1.39），相邻间距 14 → 16
        //   燃油图标 18 → 25、燃油百分比 14 → 19、间距 12 → 13
        //   时钟 17 → 24（×1.41，这一行最重的元素放最多）、与油量间距 16 → 18
        //   城市名 / 温度 14 → 19，定位针占位 14 → 20、PIN_SCALE 1.0 → 1.45
        //   天气图标 16 → 22（×1.375）、描边 1.7 → 2.3、与温度间距 4 → 6
        //   城市名最大宽 260 → 320（字号大了，上限同步放宽）
        //   间距类（ICON_GAP / CLOCK_GAP 等）只微调不翻倍 —— 收窄留白是本轮目的
        // ================================================================

        /** 左边距（设置方块左边 = 29；画板实测 28，差 1px）。 */
        const val EDGE = 29f

        /**
         * 右边距（第三百轮）。
         *
         * 画板这一行是**左右不对称**的：左边距 28，右边距约 41
         * （时间「17:10」的右边缘实测在 1877，屏宽 1920）。
         * 共用 [EDGE] 会让整行右侧多出 12px 空隙。
         */
        const val EDGE_RIGHT = 41f

        /**
         * 这一行元素整体的顶边距。
         *
         * 第三百轮：17 → **5**（设计稿实测元素 y5..38）。
         * 第三百零二轮：5 → **8** —— 行内元素放大到 46 高之后，
         * 行中心随 [ROW_H] 一起下移，元素上沿才不顶出屏幕（最高元素 y4.5 起）。
         */
        const val ROW_TOP = 8f

        /**
         * 这一行的高度（元素的垂直中心线 = ROW_TOP + ROW_H / 2）。
         *
         * 第三百轮：43 → **33**（设计稿元素高 34、行中心 21.5 ⇒ 5 + 33/2 = 21.5）。
         * 第三百零二轮：33 → **39**（行中心 27.5 —— 放大后的 46 高元素
         * 落在 y4.5..50.5，下方内容区仍从 73 开始，互不挤压）。
         */
        /**
         * **行内元素的统一倍率**（对齐车友版，2026-12-14）。
         *
         * 车友那版把「电量/油量组、功率、驾驶模式、时钟、连接图标、城市名温度、
         * 定位针/天气图标」全部写成 `原值 × SCALE`，上车实测 **1.5 偏大、1.2 正好**。
         * 这里照抄同一口径：以后觉得大/小只改这一个数，整行等比跟着变，
         * 不会再出现「某项 45、某项 58」的散乱。
         *
         * 不参与缩放的：屏幕边距 [EDGE] / [EDGE_RIGHT]、顶边距 [ROW_TOP] ——
         * 它们锚的是屏幕边缘，与元素大小无关。
         */
        const val SCALE = 1.2f

        const val ROW_H = 39f * SCALE

        // ------------------------------------------------ 左段（第三百五十轮，三分屏顶栏）

        /** 左段各元素之间的距离（统一 20：参考图 10dp ≈ 20px）。 */
        const val LEFT_GAP = 18f * SCALE

        /**
         * 字体的**大写高度 / 字号**比（用于把文字的视觉中心放到行中心上）。
         *
         * 车机默认字体（Roboto / 思源黑体）的大写高度约 0.71~0.73 em，
         * 取 0.72 —— 用 FontMetrics 居中会把 ascent 的空隙也算进去，数字看起来偏低。
         */
        const val CAP_RATIO = 0.72f

        /**
         * 能量读数组（电量 / 油量）—— **2026-12-12 第三轮改版**：
         *
         * ```
         * [图标]  693km   62%
         *         ▓▓▓▓▓▓▓▓▓░░░░     ← 圆角细条，宽度 = 上面整行文字宽
         * ```
         *
         * 相对第二轮的三处修正（都是用户指出的「不一致」）：
         * 1. **续航数字与百分比数字同字号**（都是 [ENERGY_VALUE_SIZE]）；
         *    `km` 与 `%` 两个单位也统一成 [ENERGY_UNIT_SIZE]；
         * 2. **图标高度 = 整块高度**（数字大写高 + [ENERGY_BAR_GAP] + [ENERGY_BAR_H]），
         *    宽度按原图 143 : 156 的宽高比推出 —— 图标上下沿与「文字顶 / 条底」齐平；
         * 3. **进度条颜色跟着各自的图标走**：电量用图标那支绿、油量用图标那支蓝，
         *    不再两组共用一条亮黄绿。
         *
         * ⚠️ 缩放系数只跟**行高**走，不跟屏宽走 —— 状态栏本来就是 1920 设计坐标系，
         * 换机器由外层整体缩放，这里不能自己按 dp 再算一遍，否则小屏上会缩两次。
         */

        /**
         * 图标宽高比（原图 143 × 156）。
         *
         * 图标**高度是算出来的**（见 [drawEnergyGroup]），宽度只要乘这个比例，
         * 所以这里只需留一个比例常量，不再有固定的 `ENERGY_ICON_W/H`。
         */
        const val ENERGY_ICON_ASPECT = 143f / 156f

        const val ENERGY_ICON_GAP = 4f * SCALE

        /** 数字字号：百分比（`62`）—— 这一组的主笔，也是垂直中心的锚点。 */
        const val ENERGY_VALUE_SIZE = 22f * SCALE

        /** 续航数字（`693`）字号：**与百分比同一个常量**，改一处两边一起变。 */
        const val ENERGY_RANGE_SIZE = ENERGY_VALUE_SIZE

        /** `km` / `%` 两个单位**共用一档**字号（都比数字小）。 */
        const val ENERGY_UNIT_SIZE = 15f * SCALE

        /** 数字与单位之间的贴边距（`693` 和 `km` 几乎挨着，只留 2px）。 */
        const val ENERGY_UNIT_GAP = 2f * SCALE

        /** 续航段与百分比段之间的留白。 */
        const val ENERGY_RANGE_GAP = 9f * SCALE

        /**
         * 两个定宽格（续航 / 百分比），不是按文字量收格。
         *
         * `9%` 和 `100%` 差 20 多个像素，按实际文字收格的话，百分比每变一次，
         * 后面的功率 / 挡位 / 驾驶模式就整体左右抖一下 —— 车机屏上这种
         * 「一行里别的字在动」比百分比本身更刺眼。续航同理（`9km` / `693km`）。
         *
         * 数字同字号之后按**最宽的那种读数**留：续航格放得下 `693km`
         * （三位数字 + `km` ≈ 62），百分比格放得下 `100%`（≈ 55）。
         */
        const val ENERGY_RANGE_W = 64f * SCALE
        const val ENERGY_VALUE_W = 56f * SCALE

        /** 进度条：高 6、圆角 = 半高、压在文字基线下方。 */
        const val ENERGY_BAR_H = 6f * SCALE
        const val ENERGY_BAR_GAP = 3f * SCALE

        const val ENERGY_GROUP_GAP = 16f * SCALE

        /** 读不到时的占位（续航 / 百分比口径一致：不拿 0 冒充）。 */
        const val ENERGY_UNKNOWN = "--"

        /** 单位文案单独画，字号比数字小。 */
        const val ENERGY_UNIT_KM = "km"
        const val ENERGY_UNIT_PCT = "%"

        /**
         * 进度条渐变的颜色，**各组跟各自的图标同一个色系**：
         *
         * - 电量 `#17B87C → #12A66F` —— 终点色就是 `ic_energy_soc.png` 的绿（`#12A66F`）；
         * - 油量 `#3B7CF6 → #2563EB` —— 终点色就是 `ic_energy_fuel.png` 的蓝（`#2563EB`）。
         *
         * 起点只是同色系提亮一档，肉眼看就是「图标那支色」，不会像上一版那样
         * 电量绿条（`#A6F45C`，偏黄）和图标绿对不上。底槽仍用壁纸对比色
         * （[WallpaperContrast.Ink.faint]），不搬截图里的固定浅灰。
         */
        const val ENERGY_SOC_A = 0xFF17B87C.toInt()
        const val ENERGY_SOC_B = 0xFF12A66F.toInt()
        const val ENERGY_FUEL_A = 0xFF3B7CF6.toInt()
        const val ENERGY_FUEL_B = 0xFF2563EB.toInt()

        // —— 瞬时功率（本轮新增，参考图没有这一项）——

        /** 功率数字字号（27）：2026-12-12 续航块删除后，这是左段**唯一的重笔**，也是基线参照。 */
        const val POWER_TEXT_SIZE = 27f * SCALE

        /** `kW` 单位字号。 */
        const val POWER_UNIT_SIZE = 15f * SCALE

        /** 方向箭头宽 / 高（▲ 驱动 / ▼ 回收）。 */
        const val POWER_ARROW_W = 20f * SCALE
        const val POWER_ARROW_H = 18f * SCALE

        /** 箭头与数字之间的距离。 */
        const val POWER_ARROW_GAP = 12f * SCALE

        /** 数字与 `kW` 之间的距离。 */
        const val POWER_UNIT_GAP = 10f * SCALE

        /**
         * 判「回收」的阈值（kW）。
         *
         * 车端电流在 0 附近会抖出 ±0.0x kW，不设死区的话箭头会来回翻。
         */
        const val POWER_DEADBAND = 0.05f

        /** 功率单位（单独画，字号比数字小）。 */
        const val POWER_UNIT = "kW"

        /** 读不到功率时的占位（**不拿 0 冒充**）。 */
        const val POWER_UNKNOWN = "--"

        // —— 左段尾部（瞬时功率 + 驾驶模式胶囊）——

        /**
         * 左段**尾部两项**相对整行中心的整体上移量（对齐车友版 2026-12-14）。
         *
         * 车友版按用户要求把「瞬时功率 + 驾驶模式」一起抬 5px：这两项共用左段基线，
         * 所以只需在传给 [drawPower] / [drawDriveMode] 时把基线与胶囊中心 cy 一起减 5；
         * 电量 / 油量两组、右侧时间天气位置都保持原位。
         *
         * **不乘 [SCALE]**：5px 是设计坐标里的目标位移（与时钟 29px 同一口径）。
         */
        const val LEFT_TAIL_LIFT_Y = 5f

        /** 驾驶模式文案字号（沿用第三百零二轮胶囊里那一档）。 */
        const val DRIVE_TEXT_SIZE = 20f

        /**
         * 驾驶模式那一块**相对整行的额外倍率**。
         *
         * 车友版原式：`DRIVE_SCALE = DRIVE_TEXT_SIZE / (19 × SCALE)` ——
         * 文案从 19 提到 20 的同时，行内其它元素已经乘了 1.2，
         * 若胶囊里的圆点/内边距也跟 1.2 走，胶囊会比文字大出一圈（实机显得又高又松）。
         * 这里保持车友版的比例，胶囊只随文案走。
         */
        const val DRIVE_SCALE = DRIVE_TEXT_SIZE / (19f * SCALE)

        /** 胶囊描边宽度（日间浅底上 1.6×1.2 的细线刚好）。 */
        const val DRIVE_CHIP_STROKE = 1.6f * SCALE * DRIVE_SCALE

        /**
         * **胶囊本体**高度（贴文字，不是命中区）。
         *
         * 车友版第一版误把命中区高度（[DRIVE_HIT_H] = 55.2）当成胶囊本体，
         * 实机看着又高又松；这一版拆开：本体 34×0.877 ≈ 29.8，命中区仍留 55.2。
         */
        const val DRIVE_CHIP_H = 34f * DRIVE_SCALE

        /** 胶囊里那颗圆点的直径（比 [DRIVE_DOT] 小，贴合紧凑胶囊）。 */
        const val DRIVE_CHIP_DOT = 12f * DRIVE_SCALE

        /** 胶囊文字与圆点共用的蓝色（日间取车友参考图那颗蓝 ≈ #177BAE）。 */
        const val DRIVE_CHIP_INK_DAY = 0xFF177BAE.toInt()

        /** 夜间同色相提亮，保证深底上仍清晰。 */
        const val DRIVE_CHIP_INK_NIGHT = 0xFF5AC8F6.toInt()

        /** 圆点直径。 */
        const val DRIVE_DOT = 14f * SCALE * DRIVE_SCALE

        /** 圆点与文案之间的距离。 */
        const val DRIVE_DOT_GAP = 14f * SCALE * DRIVE_SCALE

        /** 命中区在内容左右各外扩的距离（手指友好）。 */
        const val DRIVE_PAD = 10f * SCALE * DRIVE_SCALE

        /** 命中区高度（点起来的手感不变；**不等于**胶囊本体高度）。 */
        const val DRIVE_HIT_H = 46f * SCALE

        /** 没拿到驾驶模式时的兜底文案。 */
        const val DRIVE_FALLBACK = "驾驶模式"

        /**
         * 连接图标的边长（蓝牙 / 热点 / WiFi / 信号）。
         * 第三百轮：22 → 18；第三百零二轮 ×1.39 → 25。
         *
         * Phase 1 起与 [StatusIconLayout] 同源（纯逻辑层，单测钉死），避免绘制与
         * 角标/弧段计算各拿一份数字、改一处漏一处。
         */
        const val ICON = StatusIconLayout.ICON

        /**
         * 图标内部路径的基准尺寸（缩放用）。
         *
         * 五个图标的路径都按 **26×26** 的坐标系硬编码，这里只改显示尺寸（[ICON]），
         * 由 [drawIcon] 统一 `scale(size / ICON_BASE)` 缩放 ——
         * 基准值本身不能跟着缩，否则缩放会被抵消（图标反而变大）。
         */
        const val ICON_BASE = StatusIconLayout.ICON_BASE

        /**
         * 连接图标的**光学框**（对齐车友版）：每个图标按自己的墨迹等比塞进这个框。
         *
         * 高 22×1.2、宽 26×1.2 —— 竖向只占行高的一半左右，与日期墨迹（≈31）同一个量级；
         * 宽给得比高多一些，扁的图标（WiFi / 信号）才不会被压成一条线。
         */
        const val ICON_INK_W = 26f * SCALE

        const val ICON_INK_H = 22f * SCALE

        /** 连接图标之间的距离。第三百轮：18 → 14；第三百零二轮微调 → 16。 */
        const val ICON_GAP = 16f * SCALE

        /**
         * 右侧「时间之前」整段相对行中心的上抬量（对齐车友版 2px）。
         *
         * 日期是这一行的视觉基准，连接图标 / 温度若压在几何中心上会显得低一档。
         */
        const val RIGHT_ICON_LIFT = 2f

        /** 时钟与左侧紧跟元素之间的距离。第三百轮：18 → 16；第三百零二轮微调 → 18 → 21。 */
        const val CLOCK_GAP = 21f * SCALE

        /**
         * 时钟字号（第三百轮新增：设计稿里 17:10 是这一行最重的一块，17px 粗体）。
         * 第三百零二轮 ×1.41 → 24 —— 放大倍数里给得最足的一项。
         */
        const val CLOCK_TEXT_SIZE = 29f

        /**
         * 顶部渐变遮罩的高度。
         *
         * 第四十九轮「浮屿」起**不再画遮罩**（[onDraw] 里已删掉），
         * 常量保留是为了不动外部引用（若有）。
         */
        const val SCRIM_H = ROW_TOP + ROW_H

        /** 渐变遮罩顶部颜色（半透明深色）。 */
        const val SCRIM_TOP_COLOR = 0x7A000000.toInt()

        /** 渐变遮罩底部颜色（全透明）。 */
        const val SCRIM_BOTTOM_COLOR = 0x00000000.toInt()

        /** 时间格式：`HH:mm`（24 小时制、补零，例 `21:05`）。 */
        /** 日期格式：`12月13日`（不带年份，见 [setClock]）。 */
        private val CLOCK_DATE = SimpleDateFormat("M月d日", Locale.CHINA)

        /** 星期全称表：`0 = 星期日`（`Calendar.DAY_OF_WEEK` 口径）。 */
        private val WEEKDAYS = arrayOf(
            "星期日", "星期一", "星期二", "星期三", "星期四", "星期五", "星期六",
        )

        /**
         * 把日期格式化成「12月13日 星期日」。
         *
         * 第三百零八轮：用户要求撤掉第三百零七轮加在状态栏里的 `HH:mm` 时分 ——
         * 大字时分改到「屏幕页」（场景页）右上角天气块上方显示，状态栏只留日期 + 星期。
         * 拆成函数是为了单测能直接钉住文案（不依赖时区 / CLDR）。
         */
        fun formatClock(date: Date): String {
            val cal = java.util.Calendar.getInstance(Locale.CHINA).apply { time = date }
            val idx = (cal.get(java.util.Calendar.DAY_OF_WEEK) - 1).coerceIn(0, 6)
            return CLOCK_DATE.format(date) + " " + WEEKDAYS[idx]
        }

        /** [fuelPercent] 的「无数据」哨兵值（左侧油量块据此整段不画）。 */
        const val FUEL_UNKNOWN_VALUE = -1

        /** [rangeKm] / [fuelRangeKm] 的「无数据」哨兵值（组里画 `--`，不画 `0km`）。 */
        const val RANGE_UNKNOWN_VALUE = -1

        // -------------------------------------------------- 位置 + 天气（第四轮新增）

        /** 还没定位到时的占位文案（与场景页天气卡的「天气获取中」同一口径）。 */
        const val LOCATION_PENDING = "位置获取中"

        /** 没有天气数据时的温度占位（场景页用的是 `--`，这里带一度符号）。 */
        const val TEMP_UNKNOWN = "--°"

        /** [weatherTemp] 的「无数据」哨兵值（只用于日志）。 */
        const val TEMP_UNKNOWN_VALUE = -1

        /** 城市名字号（第三百轮：17 → 14；第三百零二轮 ×1.36 → 19）。 */
        const val LOCATION_TEXT_SIZE = 23f * SCALE

        /** 温度字号（第三百轮：22 → 14；裸元素后和城市名同一档；第三百零二轮 → 19）。 */
        const val TEMP_TEXT_SIZE = 23f * SCALE

        // -------------------------------------------------- 翻页点：第三百五十三轮已移除
        //
        // 正中间原来画过一组 accent 长条 + 弱色圆点（设计稿实测：长条 22×6、
        // 圆点直径 6、组中心 x≈888，**不在屏幕正中 960**；第三百零二轮随整行
        // 放大到 30×8 / 8 / 间隙 10）。用户明确要求「正中间那个切换和胶囊去除，
        // 那里不需要任何元素」，所以常量连同绘制代码一起删掉。
        //
        // 如果以后要恢复，别再把「组中心」当屏幕中心用 —— 它当初就是偏左 72px 的。

        /** 定位针占位宽。第三百轮：18 → 14（裸元素里不需要胶囊内边距）；第三百零二轮 → 20。 */
        const val PIN_W = 20f * SCALE

        /** 定位针与城市名之间的间距。第三百轮：8 → 6；第三百零二轮微调 → 7。 */
        const val PIN_GAP = 7f * SCALE

        /**
         * 定位针的放大倍数（第六十三轮）。
         *
         * 定位针的路径是按固定坐标画的水滴（高 13.4），字与图标放大后
         * 它显得偏小 —— 这里整体乘一个倍数，描边宽度随之一起放大。
         * 第三百轮字缩到 14，倍数回到 1.0（不再放大）。
         * 第三百零二轮字放大到 19 ⇒ 倍数 1.45（水滴高 13.4 → 19.4，与文字同档）。
         */
        const val PIN_SCALE = 1.75f * SCALE

        /** 城市名与分隔点之间的间距（当前未使用，保留）。 */
        const val SEP_W = 17f

        /**
         * 位置文案的**最大宽度**。
         *
         * 位置 + 天气是**从右往左**排的，城市名越长，这一段的左边界越靠左 ——
         * 而状态栏正中摆着翻页指示圆点，地名一长就会顶上去。
         * 所以给一个宽度上限，超了就把地名截断加省略号。
         *
         * 第三百轮：300 → 260。字号从 17 收到 14、又去掉了两侧胶囊内边距，
         * 260 已经够 18 个中文字（正常城市名远够不着）。
         * 第三百零二轮：字号放大到 19 ⇒ 上限同步放宽到 320（仍够 16 个中文字）。
         */
        const val LOC_MAX_W = 320f * SCALE

        /** 分隔点半径。 */
        const val SEP_DOT_R = 1.1f

        /** 天气图标占位宽（第三百轮：21 → 16；第三百零二轮 ×1.375 → 22）。 */
        const val WX_ICON_W = 22f * SCALE

        /** 天气图标与温度之间的间距（第三百轮：8 → 4；第三百零二轮微调 → 6）。 */
        const val WX_ICON_GAP = 6f * SCALE

        /** 天气图标的显示边长（第三百轮：21 → 16；第三百零二轮 ×1.375 → 22）。 */
        const val WX_ICON_SIZE = 26f

        /** 天气图标缩放比（[WeatherGlyphs] 的图形按 24×24 视觉框硬编码）。 */
        const val WX_ICON_SCALE = WX_ICON_SIZE / 24f

        /** 天气图标描边（缩放后的实际宽度，设计 px；第三百零二轮 1.7 → 2.3，随图标等比）。 */
        const val WX_ICON_STROKE = 2.3f * SCALE

        /**
         * 天气组与位置组之间的空档（第三百轮）。
         *
         * 设计稿实测：位置（定位针 + 「尤奇亚」）在 x≈1280..1400，
         * 天气（☀ 4°）从 x≈1420 起 —— 中间约 20。取 16，
         * 给「城市名英文变长」留一点缓冲。
         * 第三百零二轮随整行微调 → 18。
         */
        const val WEATHER_LOCATION_GAP = 18f * SCALE

        private val live = mutableListOf<java.lang.ref.WeakReference<ShellStatusBar>>()

        /** 立即将最新状态栏显示项偏好同步到所有存活的状态栏实例。 */
        fun refreshAll(context: Context) {
            val prefs = com.cardesk.launcher.core.Prefs(context)
            live.removeAll { it.get() == null }
            for (ref in live) {
                ref.get()?.applyVisibility(prefs)
            }
        }
    }
}
