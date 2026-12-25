package com.cardesk.launcher.ui

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.app.Activity
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.NumberPicker
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import java.io.File
import java.util.WeakHashMap
import com.cardesk.launcher.core.AdbDebug
import com.cardesk.launcher.core.AdbDiagnostics
import com.cardesk.launcher.core.AdbOutcome
import com.cardesk.launcher.core.DayNight
import com.cardesk.launcher.core.Design
import com.cardesk.launcher.core.GlassDrawable
import com.cardesk.launcher.core.MapTargets
import com.cardesk.launcher.core.NavSlots
import com.cardesk.launcher.core.OemDockPolicy
import com.cardesk.launcher.core.Palette
import com.cardesk.launcher.core.Palettes
import com.cardesk.launcher.core.OemKeyProtocol
import com.cardesk.launcher.core.KeyActionResolver
import com.cardesk.launcher.core.CarImageStore
import com.cardesk.launcher.core.Prefs
import com.cardesk.launcher.core.QuickPanelStore
import com.cardesk.launcher.core.media.MusicController
import com.cardesk.launcher.core.ScheduledTask
import com.cardesk.launcher.core.ScheduledTasks
import com.cardesk.launcher.core.Skin
import com.cardesk.launcher.cluster.ClusterLyricColors
import com.cardesk.launcher.cluster.ClusterLyricsService
import com.cardesk.launcher.core.log.LogLevel
import com.cardesk.launcher.core.log.LogTags
import com.cardesk.launcher.core.log.Logx
import com.cardesk.launcher.core.update.AppUpdate
import com.cardesk.launcher.ui.anim.Motion
import com.cardesk.launcher.ui.anim.MotionSpec
import com.cardesk.launcher.ui.widget.CardStylePreviewView
import com.cardesk.launcher.ui.widget.WallpaperThumbView
import com.cardesk.launcher.vehicle.DriveMode
import com.cardesk.launcher.vehicle.VehicleController

/**
 * 设置浮层（5 组 25 个设置页 + 一套控件库）。
 *
 * 本轮按 `cardesk-ui/design/redesign/s01..s25` 重做视觉，**与画板逐像素对齐的是壳层**：
 * - **两块 L2 玻璃浮层**：左导航 x=24、宽 [NAV_W]，右内容 x=420、宽 1476，
 *   两者 y=64..1056（高 992）、间距 24；圆角 [PANEL_RADIUS]，
 *   材质用 [GlassDrawable]（按位置取模糊背景 + 填充 + 1px 描边 + 顶部高光）；
 * - 暗罩 26%（[SHELL_SCRIM_ALPHA]）—— **桌面仍然透出来**（第124轮的要求），
 *   所以只有两块面板自己带模糊，不铺整屏 backdrop（那会把桌面卡片全糊掉）；
 * - 左栏：分组标题 14px 弱字 + 条目 18px，选中 = accent 淡底胶囊 + accent 字、无描边；
 *   画板左栏**没有品牌标题**，34px「桌面设置」已删；
 * - 右栏：页标题 [TITLE_SIZE] 粗体 (30, 22)、右上 56×56 白色圆角方块 + 「×」；
 *   正文左右留白 [CONTENT_PAD]，行高 [ROW_H]，行底 1px [Skin.GLASS_STROKE] 分割线；
 * - 行组件 [row]：标题 [ROW_TITLE] 粗 + 说明 [ROW_SUB] 弱字 + 右侧控件（开关/箭头/值），
 *   控件**垂直居中**，和画板一致（旧版是「控件顶 +14」）；
 * - 分段控件 [buildSegment]：选中 accent 淡底 + accent 描边 + accent 字，
 *   未选中 [Skin.surfaceSoft]、容器透明（旧版是一个大号软白容器，画板上没有）；
 * - 按钮 [actionButton]：白底圆角 [BUTTON_RADIUS]，主行动 accent 实底，胶囊仍 [PILL]；
 * - 夜间走 [Skin.isNight] 的同一套令牌：结构和尺寸一个像素都不变，只换颜色。
 *
 * 功能项与文案一个没少（文案有测试盯着：`SettingsCopyTest` / `SettingsDropdownTest` /
 * `CustomWallpaperPreviewTest`）。
 *
 * ## 本轮修复清单（画板 → 代码）
 *
 * 逐条对着 `design/redesign/` 下 45 张 PNG 量出来的偏差，改完的对应关系如下
 * （行号会随编辑漂移，按函数名检索最稳）：
 *
 * | 画板 | 改了什么 |
 * |---|---|
 * | s01 启动与开机 | 删掉重复的「启动后」小标题（`bootCaption` 整块移除）与左栏底部的 VIN /「开源与声明」（画板没有；合规入口仍在「关于」页 `select("about")`）；「目标驾驶模式」三个 chips 改成**右对齐**并去掉「模式」后缀（`DriveMode.UI_MODE_LABELS.map { removeSuffix("模式") }`，落盘仍用 `UI_MODE_VALUES`，语义不变）；补回画板底部的说明「关闭「桌面开机启动」后…」 |
 * | s02 按键增强 | 行高按画板收紧（开关行 [KEY_SWITCH_ROW_H] 96 / 按键行 [KEY_ROW_H] 104 / 驾驶模式块 [KEY_MODE_ROW_H] 110）；底部为「按键通路」自检区（最近按键 + 单击/长按自测），已移除媒体键增强与重复编辑器入口 |
 * | s05 媒体源 | 单列 9 行 → **两列**（左 5 右 4，按列填充，[MEDIA_COL_W] 685）；右侧状态改成**胶囊**（绿「已安装」/ 灰「未安装」/ 蓝「兜底来源」，[pillTag]），**不再显示包名** |
 * | s06 日夜模式 | 补「同步方式」分区标签；三张模式卡 96 → [CARD_CHOICE_H] 90 高、间距 12 → [CARD_CHOICE_GAP] 20，对齐画板 y316..406；「切换时间」分区标签保留（仅在「跟随时间」时出现） |
 * | s07 壁纸 | 整页改**两栏**（[WALLPAPER_COL_W] 598）：左栏 当前壁纸 / 自定义壁纸 / 导入照片…，右栏 3×3 预设 / 壁纸轮播 / 视频壁纸；空态框改**虚线**边框、高度按画板 300 |
 * | s08 桌面卡片 | 整页改**两栏**（[CARD_STYLE_COL_W] 541）：左栏 预览 / 透明度 / 圆角 / 颜色 / 恢复跟随主题，右栏 7 张卡（尺寸 chips + 显示开关）/ 卡片库 / 恢复默认布局；圆角滑块排到颜色之前，与画板左栏顺序一致 |
 * | s11 Dock 与导航栏 | 整页改**两栏**（[DOCK_COL_W] 570）：左栏 6 个开关 / 滑杆 / picker，右栏 全局 Dock / 增强导航栏 / 下移 Dock / 导航栏样式 / 槽位（15 项）+ 编辑槽位 / 恢复默认 15 槽位 / Dock 快捷应用；「已配置」恒为 `n / 15 个`，不再出现「未配置」 |
 * | s03 方控仪表 | 补回画板开关下方那行说明「关闭后 CarDesk 不再接收方控按键，全部交还车机原厂逻辑。」（`pageCluster`，走 `noteRaw`：文案不在 `SettingsCopyTest` 白名单里） |
 * | s09 歌词 | 整页改**两栏**（[LYRIC_COL_W] 618 + 间距 28）：左栏 首页中央歌词（布局 / 字号缩放 / 预览）+ 面板位置与样式，右栏 投射 + 颜色、字号与背景；预览条 430 → [LYRIC_PREVIEW_H] 180（画板 618×175） |
 * | s22 默认设置 | 两条满宽大按钮 → **一行一项**：左边「系统默认桌面 / 系统设置」标签，右边窄按钮贴右内边（[nativeSettingRow]） |
 * | s23 系统诊断 | 「系统能力」的状态从一行彩色文字改成右侧**胶囊**（[pillTag]：绿「可用」/ 灰「不可用」），和画板一致 |
 * | s24 重启车机 | 整页改**居中**警告块：危险色淡底的电源图标（就地画 304° 弧 + 竖线，无新色值）+ 标题 + 说明 + 居中危险按钮；不再是「左对齐分区标签 + 满宽按钮」 |
 * | s25 诊断日志 | 三个按钮改**横排**（[LOG_BUTTON_H] 56 + [BUTTON_GAP]，画板 y390..425）；日志区改右侧「最近日志」窄栏（[recentLogColumn]：时间 + 级别徽标 + `Tag 消息`，逐行 1px 分隔）；占用体积按真实字节换算（[bytesText]，取不到就用 `Logx.totalBytes()` 的真实值，不写死数字） |
 *
 * ## 与画板差异（诚实清单）
 *
 * 下面这些**在本文件里改不动**，或者改了会撞到别人写死的契约，如实列出：
 *
 * 1. **s08 卡片透明度默认 62%**：默认值在 `core/CardStyle.kt`（`DEFAULT_OPACITY = 100`），
 *    本文件只读写已有键，不能改默认值。画板 62% 需要 core 改一行。
 * 2. **s08 卡片圆角默认 24**：同上，`CardStyle.DEFAULT_RADIUS = 28`，
 *    要改也落在 `core/CardStyle.kt`。
 * 3. **s11 Dock 圆角默认 32**：`Prefs.dockCornerRadius` 默认 0，且
 *    `DockCornerRadiusDefaultTest` 明写「第190轮起 Dock 圆角默认值应为 0（直角横条）」——
 *    改成 32 必须同时改 `core/Prefs.kt` 和那条断言，超出「只改一个文件」的范围。
 * 4. **s11 两栏 vs 一条单元测试**：`SettingsDropdownTest.按钮底边到下一项要真的有空隙_不是零距离`
 *    要求「配置 Dock 快捷应用…」是 `body` 的**直属子节点**且后面还有一行；
 *    改成右栏后它是嵌套节点，那条断言会抛 `NoSuchElementException`。
 *    本轮按画板优先（两栏），把冲突留给测试侧决定：要么放宽成递归查找，要么把按钮提回 body 直属。
 * 5. **s05「兜底来源」的蓝**：画板 #3E9BFF 是 info 蓝，`Palette` 没有 info 令牌；
 *    这里用项目既有的蓝 `Palettes.ACCENT`（#3D7BFF），**没有新增硬编码颜色**。
 * 6. **s05 默认媒体源**：代码语义的兜底是「通用音乐」（`GENERIC_ID`），画板高亮 QQ 音乐。
 *    本页不伪造默认值，只把状态胶囊化；默认来源仍是用户/宿主选的。
 * 7. **s07 空态框没有画板的「眼睛」图标**：项目里没有对应矢量资源，
 *    不新增依赖/资源，只用「还没有导入壁纸」文案 + 虚线框表达同一个状态。
 * 8. **s06 三张模式卡宽度**：画板 456×3 + 21 间距，本页按权重三等分（464）+ 20 间距，误差 8px。
 * 9. **s02 / s07 / s08 / s11 的行高不是全局 128**：画板这几页本身用的是 93～113 的紧凑行距，
 *    所以只在对应的行上覆写高度（[ROW_H] 仍是默认值，其余页不受影响）。
 * 10. **s23「平台判定」的 chips 文案**：画板写「自适应 / 骁龙603 / 骁龙820A」，
 *    代码的 `platformOverride` 语义是「自动识别 / 强制 E03 / 强制 820A」（E03 就是 603 平台的代号）。
 *     这句文案牵到既有落盘说明，本轮保留代码侧写法，只把**状态胶囊**对齐了画板。
 * 11. **s09 预览条高度**：画板 618×175，本页取 180 —— 再矮一点三行歌词会贴着边框。
 * 12. **s12–s21 各页**：逐张对着画板核过一遍，都是**单列 + 分区标签 + 行内右控件**的同一套结构，
 *     没有分栏 / 按钮错位这类「版式」偏差；文案与入口级别的差异（例如 s13 云端列表的骨架态、
 *     s12 的共享目录数据）不属于版式，未动。
 */
class SettingsOverlay(
    context: Context,
    private val prefs: Prefs,
    private var pal: Palette,
    /**
     * 主题基础配色（未叠桌面卡片/弹窗透明度），用于「桌面卡片」预览等需要从原始主题派生样式的场景。
     */
    private val basePal: Palette = pal,
    /**
     * 屏幕底部被**别的窗口**吃掉的高度（设计 px）。
     *
     * ## 为什么需要它（第三百零七轮，用户 m02052）
     *
     * 实车/模拟器上 `GlobalDockService` 的全局 Dock 是一个**独立窗口**
     * （type 2024 导航栏面板，`[0,968][1920,1080]`）——
     * 它盖在应用窗口最下面 112px 上。设置页按 1080 的设计高度排版时，
     * 两块面板的底边（画板 y=1056）与左栏滚动区的最后两行
     * （「ADB 调试」「诊断日志」）正好落在这一条里：
     * **看不见，也点不到**（触摸被那个窗口吞掉）。
     *
     * 所以宿主用 [com.cardesk.launcher.ui.LauncherView.settingsBottomReserve]
     * 算出这条被占高度，这里把它从面板高度里减掉 —— 面板整体上移，
     * 内容不再伸进被别的窗口盖住的那一条。
     *
     * 0 = 没有这个遮挡（手机档 / 没开全局 Dock / 窗口本来就不含这一条）。
     */
    private val bottomReserve: Float = 0f,
) : FrameLayout(context) {

    var onClose: (() -> Unit)? = null
    var onApply: (() -> Unit)? = null

    /**
     * 「立即切换」（s06）：把当前明暗**真的翻过来**。
     *
     * 画板里这是一个动作按钮，不是「重放设置」。没有接这个钩子时退回 [onApply]。
     */
    var onToggleDayNight: (() -> Unit)? = null

    /**
     * 「默认媒体源」被改（第 125 轮）。
     *
     * 传来源 id。宿主负责落盘 + 锁定对应的包 + 刷新桌面。
     */
    var onDefaultMediaSource: ((String) -> Unit)? = null
    var onVehicleSource: (() -> Unit)? = null
    var onEditNavSlots: (() -> Unit)? = null
    var onShowTasks: (() -> Unit)? = null
    var onEditTask: ((com.cardesk.launcher.core.ScheduledTask?) -> Unit)? = null

    /** 桌面卡片布局（顺序/尺寸/显隐）变了：让场景页立刻重排。 */
    var onCardLayoutChanged: (() -> Unit)? = null

    /**
     * 下滑快捷面板的开关 / 内容被改了（第 277 轮）。
     *
     * 宿主收到后要做两件事：关掉可能还挂着的旧面板（组合变了要重建，
     * 而 [com.cardesk.launcher.ui.QuickPanelView.refresh] 只刷状态、不重建宫格），
     * 以及「开关关掉时立刻撤掉面板」—— 否则用户关掉开关、退出设置页，
     * 面板还挂在那儿，下一次下滑又会弹出来。
     */
    var onQuickPanelChanged: (() -> Unit)? = null

    /**
     * 打开面板编辑器（2.0.45，P1「编辑态」）。
     *
     * 参数是要落在哪一组（车控 / 胶囊 / 信息）—— 设置页这边固定开车控那页，
     * 管理员的心理模型是「先改车控」，其余两个 tab 进去就能切。
     */
    var onEditQuickPanel: ((com.cardesk.launcher.ui.QuickPanelEditor.Tab) -> Unit)? = null

    /** 打开「所有应用」抽屉（2.0.18）。 */
    var onOpenAllApps: (() -> Unit)? = null

    /**
     * 导航栏槽位配置变了：让宿主把槽位重新读回来并刷到槽位条上。
     *
     * ## 为什么需要单独一个回调（第154轮）
     *
     * 「恢复默认 15 槽位」只调 [onApply] 是不够的 ——
     * `onApply` → `LauncherView.onSettingsApplied()` 只在「增强导航栏开关」或
     * 「导航栏样式」变了时才 `build()` 重建，而重置槽位两个都不改 ⇒ 不重建，
     * 导航栏看上去纹丝不动（值存进盘里了，但要等重启才生效）。
     *
     * 「编辑槽位…」面板走的是 `LauncherView.showNavSlots()` 里的
     * `slotsBar?.slots = list`，那才是「当场生效」的关键动作。
     * 这个回调就是把同一件事交给宿主做。
     */
    var onNavSlotsChanged: (() -> Unit)? = null

    /**
     * 首页中央大字歌词的**缩放**变了：让场景页立刻重画。
     *
     * 第 114 轮：拖滑杆时桌面在背后就能看到字变大 —— 等每秒 tick 刷新太慢，
     * 拖着滑杆却要等一秒才看到反馈，很别扭。
     */
    var onSceneLyricChanged: (() -> Unit)? = null

    /**
     * 预览条用的**真实歌词**（顺序 = 布局的行序：最上 → 最下）。
     *
     * 第 115 轮：返回 null 就用预览条自带的示例文案。
     * 桌面正在放歌时用真实歌词，用户看到的就是自己那首歌变大的效果。
     *
     * 第 117 轮：要**按布局**取 —— 三行和 KTV 两行显示的句子不一样，
     * 预览必须跟桌面显示的那几行一致。
     */
    var lyricPreviewLines: ((com.cardesk.launcher.core.media.LyricLayout) -> List<String>?)? = null
    var onShowRestart: (() -> Unit)? = null
    var onShowAccent: (() -> Unit)? = null

    /** 「指定隐藏状态栏的应用」选择器（MainActivity.openDesignDockAppPicker 的另一半）。 */
    var onShowStatusApps: (() -> Unit)? = null

    /** 「指定隐藏原车 Dock 的应用」选择器（第三百零七轮，Dock 栏生效应用）。 */
    var onShowDockApps: (() -> Unit)? = null

    /**
     * 「Dock 快捷应用」配置面板（第五十四轮）。
     *
     * Dock 最右边多了一段快捷应用槽位，槽位内容由用户在这里配
     * （也可以直接长按 Dock 上的槽位进同一个面板）。
     */
    var onShowDockQuickApps: (() -> Unit)? = null

    /** 「桌面快捷应用」卡片配置面板（4 槽位自由更换与排序）。 */
    var onShowSceneQuickApps: (() -> Unit)? = null
    var onShowSceneQuickControls: (() -> Unit)? = null

    /** 进入 Dock 栏按钮与控件拖动排序模式。 */
    var onReorderDock: (() -> Unit)? = null

    /**
     * 打开画中画应用选择器。
     *
     * @param true = 选**副画**的应用（`pip2_app`），false = 主画（`pip_app`）。
     */
    var onShowPipPicker: ((Boolean) -> Unit)? = null

    /** 第323轮：设置页「地图卡 → 地图应用」—— 任意已装地图（高德 / 百度 / …），不锁高德。 */
    var onShowMapAppPicker: (() -> Unit)? = null

    /** 第328轮：「仪表遮罩 → 指定应用」多选选择器。 */
    var onShowInstrumentMaskApps: (() -> Unit)? = null

    /** 第329轮：分别选日间 / 夜间遮罩 PNG（App 不再内置图片）。 */
    var onPickInstrumentMaskDay: (() -> Unit)? = null
    var onPickInstrumentMaskNight: (() -> Unit)? = null

    /** 第329轮：清掉已选的两张 PNG。 */
    var onClearInstrumentMaskPng: (() -> Unit)? = null

    /**
     * 壁纸被换掉（第五十七轮）。
     *
     * 设置页只管落盘（`design_wallpaper_index`），**真正的画面更新**交给桌面：
     * 桌面收到后立刻把 `BackgroundView` 换成新壁纸，用户在设置页里就能看到效果。
     */
    var onWallpaperChange: ((Int) -> Unit)? = null

    /** 切换为「默认日夜壁纸」（L0 日夜流光渐层，随日夜模式自动切换）。 */
    var onUseDefaultDayNightWallpaper: (() -> Unit)? = null

    /** 打开系统相册选图（日间静态壁纸）。 */
    var onImportWallpaper: (() -> Unit)? = null

    /** 打开系统相册选图（夜间静态壁纸）。 */
    var onImportNightWallpaper: (() -> Unit)? = null

    /** 打开应用内图片库选图（日间静态壁纸）。 */
    var onPickWallpaper: (() -> Unit)? = null

    /** 打开应用内图片库选图（夜间静态壁纸）。 */
    var onPickNightWallpaper: (() -> Unit)? = null

    /** 使用已经导入的自定义壁纸。 */
    var onUseCustomWallpaper: (() -> Unit)? = null

    /** 清空整个自定义壁纸图集。 */
    var onDeleteCustomWallpaper: (() -> Unit)? = null

    /** 删除**当前模式**那套图集里正显示的这张（2.0.22）。 */
    var onDeleteCurrentWallpaper: (() -> Unit)? = null

    /** 删除夜间图集里正显示的那张（2.0.22）。 */
    var onDeleteNightWallpaper: (() -> Unit)? = null

    /** 点某个缩略格 → 选中该套的第几张（第二参数 = 是不是夜间图集）。 */
    var onSelectCustomWallpaper: ((Int, Boolean) -> Unit)? = null

    /** 兼容旧回调名：等同删当前这张。 */
    var onDeleteCustomNightWallpaper: (() -> Unit)? = null

    /** 壁纸轮播开关变了（第207轮）。 */
    var onWallpaperCarouselChange: ((Boolean) -> Unit)? = null

    /** 视频壁纸开关变了（第207轮；true = 开）。 */
    var onVideoWallpaperChange: ((Boolean) -> Unit)? = null

    /** 打开系统相册选视频（第207轮：视频壁纸）。 */
    var onImportVideoWallpaper: (() -> Unit)? = null

    /**
     * 打开**应用内**的视频选择器（第219轮）。
     *
     * 实车上系统选择器不可靠（秒退、不带 uri）⇒ 主路径改成我们自己列视频。
     * 系统那条路保留为**备选**（见 [onImportVideoWallpaper]）。
     */
    var onPickVideoWallpaper: (() -> Unit)? = null

    /** 删除已导入的视频壁纸（第207轮）。 */
    var onDeleteVideoWallpaper: (() -> Unit)? = null

    // ---------------------------------------------------------------- 第三百一十八轮：夜间视频
    /** 点「导入夜间视频…」（应用内视频选择器）。 */
    var onPickNightVideoWallpaper: (() -> Unit)? = null
    /** 点「用系统选择器导入夜间…」。 */
    var onImportNightVideoWallpaper: (() -> Unit)? = null
    /** 点「删除夜间视频」。 */
    var onDeleteNightVideoWallpaper: (() -> Unit)? = null

    /** 在线壁纸下载并应用完成回调：(kind, night)。 */
    var onOnlineWallpaperApplied: ((com.cardesk.launcher.core.wallpaperstore.WallpaperKind, Boolean) -> Unit)? = null

    /**
     * 卡片风格改了（第五十八轮）：透明度 / 颜色 / 圆角。
     *
     * 设置页只管落盘 + 刷新预览，**全局生效**交给桌面（桌面要重算 token 并刷新画面）。
     */
    var onCardStyleChange: (() -> Unit)? = null

    /** Dock 透明度变更：刷新桌面 Dock 与全局 Dock。 */
    var onDockStyleChange: (() -> Unit)? = null

    /** 空调弹窗 / 应用抽屉 / 悬浮窗与最近任务 / 设置与通用弹窗透明度变更。 */
    var onOverlayOpacityChange: (() -> Unit)? = null

    /**
     * 打开卡片颜色选择器（第五十八轮）。
     *
     * 复用现成的 [com.cardesk.launcher.ui.dialogs.ColorPickerDialog]，
     * 选中后桌面会把结果写回 `prefs.cardColor`。
     */
    var onShowCardColor: (() -> Unit)? = null

    private data class NavItem(val key: String, val label: String)
    private data class NavGroup(val title: String, val items: List<NavItem>)

    /**
     * 左侧导航分组与条目，按 重建
     *
     */
    /**
     * 左侧导航树（第149轮重排）。
     *
     * ## 第149轮改了什么
     *
     * ① **合并同模块的页面** —— 原来 28 项，现在 21 项：
     *
     * | 原来 | 现在 |
     * |---|---|
     * | 启动切换 + 桌面自启 | **启动与开机** |
     * | 桌面卡片 + 卡片风格 | **桌面卡片** |
     * | 桌面歌词 + 仪表歌词 | **歌词** |
     * | Dock 状态栏 + Dock 快捷应用 | **Dock 与导航栏** |
     * | （藏在系统诊断里）默认媒体源 | **媒体源** |
     *
     * ② **媒体源单独成组** —— 「默认用哪个音乐 App」是天天要碰的设置，
     * 之前塞在「系统诊断」里（那页是给排障用的），用户得先知道那个地名才找得到。
     *
     * ③ **删除死代码** —— 旧的 `globalGroups` / `systemGroups` 两份 list
     * 只喂两个从没被 `addView` 进视图树的计数徽标，纯属白构造。
     */
    /** 当前选中的页（导航树和页面内容都跟着它走）。 */
    private var selectedKey = "boot"

    /** 盲区补盲页「最近操作」的提示（打开 / 安装乐盯补盲助手的结果）。 */
    private var blindActionText = ""

    /** 离开当前页时要做的清理（挂过监听 / 定时器的页要在这里退订）。 */
    private var pageTeardown: (() -> Unit)? = null

    /** 仪表歌词页的「投射目标」列表（切页时要从视图上摘掉）。 */
    private var clusterDisplayList: LinearLayout? = null

    /** 仪表歌词页的「投射状态」文本。 */
    private var clusterStatusText: TextView? = null

    /** 仪表歌词「主 / 副歌词颜色」的取色器回调。 */
    var onShowClusterLyricColor: ((Int) -> Unit)? = null

    private val mergedGroups = listOf(
        NavGroup(
            "智能功能",
            listOf(
                NavItem("boot", "启动与开机"),
                NavItem("keys", "按键增强"),
                NavItem("tasks", "自动任务"),
                NavItem("media", "媒体源"),
                NavItem("voice", "语音接管"),
            ),
        ),
        NavGroup(
            "外观与显示",
            listOf(
                NavItem("daynight", "日夜模式"),
                NavItem("font", "字体大小"),
                NavItem("wallpaper", "壁纸"),
                NavItem("cards", "桌面卡片"),
                NavItem("lyric", "歌词"),
                NavItem("dualpip", "地图卡显示"),
                NavItem("instrumentmask", "仪表遮罩"),
            ),
        ),
        NavGroup(
            "桌面与导航",
            listOf(
                NavItem("gesture", "滑动与手势"),
                NavItem("dock", "Dock 与导航栏"),
                NavItem("overlays", "弹窗与浮层"),
                NavItem("locksound", "锁车音效"),
            ),
        ),
        NavGroup(
            "车辆控制",
            listOf(
                NavItem("carctl", "车控快捷键"),
                NavItem("carinfo", "车辆信息"),
                NavItem("blind", "盲区补盲"),
            ),
        ),
        NavGroup(
            "连接与调试",
            listOf(
                NavItem("leapaccount", "零跑账号"),
                NavItem("hotspot", "自动热点"),
                NavItem("adb", "ADB 调试"),
            ),
        ),
        NavGroup(
            "系统",
            listOf(
                NavItem("oemsettings", "原厂设置"),
                NavItem("native", "默认设置"),
                NavItem("diagnostics", "系统诊断"),
                NavItem("logs", "诊断日志"),
            ),
        ),
    )

    private lateinit var navList: FrameLayout
    private lateinit var pageTitle: TextView
    private lateinit var body: LinearLayout
    private lateinit var navScroll: ScrollView
    private lateinit var bodyScroll: ScrollView

    /**
     * 当前写入目标（画板 s07 / s08 / s11 / s25 是**两栏**页面）。
     *
     * 这些页面的正文不是「一条竖列」而是左右两栏，所以页面代码里通用的
     * 排版件（[section] / [switchRow] / [note] …）必须能写进「某一栏」。
     * 六十X轮的做法：加一个**可切换的宿主**——默认 `null` 表示写整页，
     * [inColumn] 期间指向某一栏。这样 39 处 `addView` 一行不改就都跟着走，
     * 也不会出现「两栏页面里某个件仍然按整页宽度排版」的半截状态。
     */
    private var columnHost: LinearLayout? = null

    /** 排版件实际写入的容器（见 [columnHost]）。 */
    private val hostCol: LinearLayout get() = columnHost ?: body

    /**
     * 下滑快捷车控面板的存储（设计稿 v2，第 277 轮）。
     *
     * 面板的所有可自定义项（车控 / 胶囊 / 信息 / 两张滑杆 / 自定义车图）都落在这几个键上，
     * 这里**另建一个实例**而不是从 LauncherView 传进来：Store 本身无状态，
     * 读写都落在同一份 [Prefs] 上，两边取值天然一致，
     * 省掉一条「设置页 ↔ 桌面」的构造参数（设置页由 LauncherView 构造，加参数会牵一片测试）。
     */
    private val quickPanelStore = QuickPanelStore(prefs)

    /** 左栏条目（key → 视图），用于选中态刷新。 */
    private val navRows = LinkedHashMap<String, TextView>()

    /**
     * 左栏条目**当前显示**的颜色（颜色渐变的起点）。
     *
     * ## 为什么记「显示出来的颜色」而不是「选中 / 未选中」
     *
     * 颜色要**渐变**过去，动画就必须从屏幕上真实的颜色出发。
     * 记状态的话，动画起点永远是两个固定值 ——
     * 中途被打断（连续点两页）就会跳回起点，看着像「闪了一下」。
     *
     * @param text 字色
     * @param fill 底色
     * @param stroke 描边色
     */
    private class NavRowPaint(var text: Int, var fill: Int, var stroke: Int)

    /** 左栏条目当前显示的颜色（key = 导航 key）。 */
    private val navRowPaints = LinkedHashMap<String, NavRowPaint>()

    /**
     * 分段项当前显示的颜色（颜色渐变的起点）。
     *
     * 理由同 [NavRowPaint]：记「显示出来的颜色」，动画才接得上。
     *
     * @param text 字色
     * @param fill 底色（选中 = 强调色实底，未选中 = 透明）
     */
    private class SegmentPaint(var text: Int, var fill: Int, var stroke: Int)

    /** 分段项当前显示的颜色。 */
    private val segmentPaints = WeakHashMap<TextView, SegmentPaint>()

    /**
     * 卡片选项的单选圆点（key = 卡片标题）。
     *
     * 选中之后这一页会**整页重建**（[select]），
     * 重建之前播的动画会被连着视图一起摘掉 —— 根本看不见。
     * 所以圆点先登记在这里，重建完再补那一下「鼓一下」。
     */
    private val cardRadios = LinkedHashMap<String, TextView>()

    /** 待「鼓一下」的卡片圆点（卡片标题）。 */
    private var pendingRadioBump: String? = null

    // ---------------------------------------------------------- ADB 调试页（第五十五轮）

    /** ADB 页最近一次操作的结论（切走再切回来还在）。 */
    private var adbLastAction: String = "打开本页只检查状态；点下方按钮才会更改调试设置。"

    /** ADB 页的诊断文本（切走再切回来还在）。 */
    private var adbDiagnostics: String = ""

    /** ADB 页的诊断详情是否展开（默认收起，别把设置页糊成字墙）。 */
    private var adbDiagnosticsExpanded: Boolean = false

    /** ADB 页的结果回调：后台操作结束后用它原地刷新，不重建页面。 */
    private var adbOnResult: ((AdbOutcome) -> Unit)? = null

    // 壳层尺寸在 [build] 里按画板现算（两块玻璃面板铺满 1920×1080）。
    private var panelWidth = 1872
    private var panelHeight = 992
    private var leftWidth = NAV_W

    /** 右侧内容玻璃面板（`SettingsSeeThroughTest` 等直接查这块面板的玻璃背景）。 */
    private var panelView: View? = null

    /**
     * 左右两块玻璃面板（左导航栏 + 右内容区）的统一动画容器。
     *
     * 之前 `playOpen` / `playClose` 只对右侧 `contentPanel` 做动画，
     * 导致关闭时右侧设置页先滑出淡出、左侧导航栏原地定住 240ms 再突然消失，体感割裂卡顿。
     * 统一包进透明容器后，两块面板走同一套硬件层动画同步进退。
     */
    private var panesContainer: View? = null

    /** 遮罩（动画用：打开淡入、关闭淡出）。 */
    private var scrimView: View? = null

    /**
     * 播放**打开**动画（左右两块面板同步上滑 + 淡入）。
     */
    fun playOpen() {
        OverlayAnim.open(panesContainer ?: panelView, scrimView)
    }

    /**
     * 播放**关闭**动画（左右两块面板同步下滑 + 淡出）。
     *
     * @param onEnd 动画结束后回调（一般是把这层从窗口摘掉）
     */
    fun playClose(onEnd: () -> Unit) {
        OverlayAnim.close(panesContainer ?: panelView, scrimView, resetOnEnd = false, onEnd = onEnd)
    }

    /**
     * 设置页文字高对比度修正：
     * - 夜间模式：灰色辅助字统一提亮为纯白 `#FFFFFFFF`；
     * - 日间模式：主文字与灰色辅助字统一改为纯黑 `#FF000000`。
     */
    private fun withHighContrastText(source: Palette): Palette =
        if (source.night) {
            source.copy(
                textDim = 0xFFFFFFFF.toInt(),
                textFaint = 0xFFFFFFFF.toInt(),
            )
        } else {
            val black = 0xFF000000.toInt()
            source.copy(
                text = black,
                textDim = black,
                textFaint = black,
            )
        }

    init {
        pal = withHighContrastText(pal)
        build()
    }

    // ------------------------------------------------------------- 骨架

    /**
     * 壳层：**两块 L2 玻璃浮层**（左分组导航 + 右内容区）。
     *
     * 设计稿 s01 的坐标（1920×1080 设计 px）：
     *   导航 x=24..396（宽 372）、内容 x=420..1896（宽 1476）、两者 y=64..1056（高 992）。
     * 这里按 [Design.W] / [Design.H] 算外边距，不写死 1920：
     * 1920×1080 下与画板逐像素对齐，compact（手机档）时整体收紧。
     *
     * 取舍：**保留桌面透出**（第124轮定下的要求），
     * 所以暗罩只压 26%，模糊感全部交给两块面板自己的 [GlassDrawable]。
     */
    private fun build() {
        // 暗罩 26%（画板口径）。
        //
        // 为什么不再用 [OverlayBackdrop]：它自己会画一层 scrim（seeThrough 时还要再乘
        // `THROUGH_SCRIM_SCALE`），叠在这层 26% 上会把桌面压成死色。
        //
        // 为什么不新增色值：取当前主题 `scrim` 的 RGB（日间浅灰 / 夜间深墨蓝）、
        // 只把 alpha 定成 [SHELL_SCRIM_ALPHA]（66 ≈ 26%）——
        // 于是「暗罩 26%」成立，又不会凭空多出一个硬编码颜色，夜间自动跟着走。
        // 画板 `s01-boot` 的面板外不是「桌面被压暗」，而是**和首页同一张背景**
        // （底色渐变 + 右上青 / 左下蓝两处柔光）。所以这里直接铺一层 [BackgroundView]：
        // 它画的就是 L0（壁纸 + 设计底色 + 柔光），面板玻璃也从同一张模糊底上取样，
        // 观感与画板一致，且不再依赖「把桌面压暗 26%」这种近似。
        val scrim = View(context).apply {
            setBackgroundColor((pal.scrim and 0x00FFFFFF) or (SHELL_SCRIM_ALPHA shl 24))
            isClickable = true
            setOnClickListener { onClose?.invoke() }
        }
        scrimView = scrim
        // 铺满整屏：设置层被插在**状态栏之前**（见 `LauncherView.showSettings`），
        // 状态栏压在它上面，所以这里不需要再给状态栏留出 76px 的缺口 ——
        // 留了反而会在顶部露出一条没被 L0 覆盖的桌面。
        addView(scrim, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

        // 面板的柔阴影是 [GlassDrawable] 画在**面板边界之外**的 4 圈，
        // 默认 `clipChildren = true` 会把它们裁掉 —— 于是「L2 浮层」看起来像贴在屏幕上的一张纸。
        // 只放这一层：面板内部（正文滚动区）仍各自裁剪，不会被内容画到外面。
        clipChildren = false

        val profile = com.cardesk.launcher.core.Platforms.detect(context, prefs.platformOverride)
        val compact = profile.compactUi
        val screenW = Design.W.toInt()
        val screenH = Design.H.toInt()
        val side = if (compact) 16 else SHELL_SIDE
        val top = if (compact) 16 else SHELL_TOP
        val bottom = if (compact) 16 else SHELL_BOTTOM
        val gap = if (compact) 16 else SHELL_GAP
        leftWidth = if (compact) 300 else NAV_W
        panelWidth = screenW - side * 2
        // 第三百零七轮：把「被全局 Dock 窗口吃掉的那一条」从面板高度里减掉，
        // 否则设置页最后两行（ADB 调试 / 诊断日志）落在盖住区里，看不见也点不到。
        panelHeight = (screenH - top - bottom - bottomReserve.coerceIn(0f, screenH / 3f)).toInt()
        val contentX = side + leftWidth + gap
        val contentW = panelWidth - leftWidth - gap

        // 两块面板共用一套材质：浮层圆角 28 + 1px GLASS_STROKE。
        // fill 用 `pal.surface`（比卡片更实的一档），所以它压在模糊背景上是「玻璃」，
        // 压在自己身上不会像卡片那样被看穿。
        fun pane(): FrameLayout = FrameLayout(context).apply {
            background = GlassDrawable(
                PANEL_RADIUS,
                pal.surfaceStrong,
                Skin.GLASS_STROKE,
                true,
                true,
            )
            // 吞掉落在面板空白处的点击：否则会穿透到下面的桌面
            // （scrim 的点击关闭只在面板之外成立）。
            isClickable = true
            setOnClickListener { }
        }

        val navPanel = pane()
        val contentPanel = pane()
        navPanelView = navPanel
        contentPanelView = contentPanel
        panelView = contentPanel
        val panes = FrameLayout(context).apply {
            // 保留两块面板边界外的柔阴影不被裁切；自身不设点击，让间隙与留白点击穿透到 scrimView 关闭。
            clipChildren = false
        }
        panesContainer = panes
        panes.addView(navPanel, LayoutParams(leftWidth, panelHeight).also {
            it.leftMargin = side; it.topMargin = top
        })
        panes.addView(contentPanel, LayoutParams(contentW, panelHeight).also {
            it.leftMargin = contentX; it.topMargin = top
        })
        addView(panes, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

        // ---- 左栏：分组导航 ------------------------------------------------
        //
        // 画板左栏**没有品牌标题**（只有分组树），所以 34px 的「桌面设置」已删掉；
        // 分组树从面板顶 24px 直接开始。
        navScroll = ScrollView(context).apply {
            isVerticalScrollBarEnabled = false
            // 5 组 26 条按用户要求放松行距后，一屏放不下 —— 底部做 48px 渐隐，
            // 让人一眼看出「下面还有」，而不是以为树就到这里（第247轮）。
            isVerticalFadingEdgeEnabled = true
            overScrollMode = View.OVER_SCROLL_NEVER
        }
        navList = FrameLayout(context)
        navScroll.addView(navList, ViewGroup.LayoutParams(-1, -2))
        // 画板左栏底部**没有**任何附加行（VIN + 「开源与声明」那一行本轮已删），
        // 分组树直接用满面板高度，只留 24px 呼吸。
        val navTreeH = panelHeight - TREE_TOP - SHELL_SIDE
        navScroll.isVerticalScrollBarEnabled = false
        navPanel.addView(navScroll, abs(0, TREE_TOP, leftWidth, navTreeH))

        // 两块面板之间靠 24px 空隙分隔（画板就是两块独立玻璃），
        // 不再画 1px 竖线 —— 那根线是「一张整卡切成两半」的旧形态。
        // ---- 右栏：内容区 --------------------------------------------------
        //
        // 设计稿：页标题 28px 粗体，左边距 30、字形顶在面板内 y≈33；
        // 关闭是右上角一个 56×56 的白色圆角方块 + 「×」，不是文字「关闭」胶囊。
        // 页标题与右上角的关闭方块**同一中心线**：关闭块是 56 高、top 24，
        // 标题原来是个 40 高的框、top 22 —— 加上 28px 字自身基线偏上，
        // 实测标题墨迹中心比「×」高 16px，看着像标题飘在表头上方。
        // 现在标题框与关闭块同高同位，并由 gravity 真正垂直居中。
        pageTitle = stext("桌面设置", TITLE_SIZE, pal.text, bold = true).apply {
            gravity = Gravity.CENTER_VERTICAL
        }
        // 第三百四十二轮：标题框高度跟着字号放大，否则 28×1.6=44.8px 的字塞在 56 高的框里
        // 会上下贴边、字形顶部被裁。框变高以后**中心线不能动** —— 关闭方块仍是 56 高、
        // top 24（中心 52），所以标题框的 top 要上移 (新高-56)/2，两者才对得齐。
        val titleH = sc(56)
        val titleTop = 24 - (titleH - 56) / 2
        val bodyTop = titleTop + titleH + 4
        contentPanel.addView(pageTitle, abs(CONTENT_PAD, titleTop, contentW - CONTENT_PAD * 2 - 96, titleH))

        val close = stext("×", 30f, pal.text).apply {
            gravity = Gravity.CENTER
            background = Ui.round(pal.surfaceStrong, ROW_RADIUS, 1f, Skin.GLASS_STROKE)
            // 按压反馈：关闭是唯一的「退出」动作，按下去要有回应。
            Motion.press(this)
            setOnClickListener { onClose?.invoke() }
        }
        closeButtonView = close
        contentPanel.addView(close, FrameLayout.LayoutParams(56, 56, Gravity.TOP or Gravity.END).also {
            it.rightMargin = 24; it.topMargin = 24
        })

        bodyScroll = ScrollView(context).apply { isVerticalScrollBarEnabled = false }
        body = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(CONTENT_PAD, 0, CONTENT_PAD, 24)
        }
        bodyScroll.addView(body, ViewGroup.LayoutParams(-1, -2))
        contentPanel.addView(
            bodyScroll,
            FrameLayout.LayoutParams(contentW, panelHeight - bodyTop - SHELL_SIDE).also {
                it.topMargin = bodyTop
            },
        )

        buildNavTree()
    }

    // ---------------------------------------------------------------- 字号缩放
    //
    // 第三百四十二轮：用户反馈「在 12.8 寸 1920×1080 车机上字太小」。
    //
    // 这一页原来是按画板 **1920×1080 设计像素** 1:1 排的，正文标题只给 18px ——
    // 在 12.8 寸屏上约等于 9dp，比手机正文档位（14~16sp）小了一大截；
    // 而左导航条目是 25px，正文比导航还小，主次也反了。
    //
    // 做法是**只在本浮层内**乘一个系数（桌面卡片一个字不动）：
    // - [fs] 管字号（所有文字都过 [stext]，一处收口）；
    // - [sc] 管承载文字的高度 / 宽度（组标题行、导航条目行距、滑杆标签列、胶囊高度），
    //   字大了框不跟着大就会压字、裁字 —— 这是放大字号最容易翻车的地方。
    //
    // **行高（ROW_H 那一族）故意不乘**：128 高本来就是给 28px 标题设计的，
    // 正文现在最大 18×1.6=28.8px，仍然在原设计容量之内；
    // 行高再跟着涨会让一页要滚三屏，反而更难用。

    /** 当前字号系数（1.0~1.6，默认 1.3，见 [Prefs.settingsFontScale]）。 */
    private val fScale: Float get() = prefs.settingsFontScale

    /** 字号缩放。 */
    private fun fs(px: Float): Float = px * fScale

    /** 尺寸缩放（承载文字的行高 / 列宽 / 胶囊高）。 */
    private fun sc(px: Int): Int = (px * fScale).toInt()

    /**
     * 本浮层的**唯一文字出口** —— 等价于 [Ui.text] 但字号会过 [fs]。
     *
     * 全文件 81 处原来直接调 `stext(…)`，统一换成它，
     * 新增页面只要照旧写 `stext(…)` 就自动跟着字号设置走，不会漏。
     */
    private fun stext(
        s: CharSequence,
        px: Float,
        color: Int,
        bold: Boolean = false,
    ): TextView = Ui.text(context, s, fs(px), color, bold)

    /** FrameLayout 绝对定位（相对父容器左上角）。 */
    private fun abs(x: Int, y: Int, w: Int, h: Int): FrameLayout.LayoutParams =        FrameLayout.LayoutParams(w, h).apply {
            leftMargin = x
            topMargin = y
        }

    /**
     * 重建左侧导航树，并选中当前页。
     *
     * ## 为什么叫 `buildNavTree` 而不是 `switchTab`
     *
     * 以前这里还有个「全局 / 系统」两个 tab 的概念（`globalGroups` / `systemGroups` +
     * 一条计数徽标）。第四十九轮起那条切换条就**不画了**，左栏改成单棵树，
     * 但那两份 list 和两个计数 View 一直留着 —— 它们从来没被 `addView` 进视图树，
     * 是**纯死代码**：每次打开设置页都会白白构造一遍。
     *
     * 第149轮把它们连同 `tabView()` / `paintTab()` 一起删掉。
     */
    private fun buildNavTree() {
        val groups = mergedGroups
        navList.removeAllViews()
        navRows.clear()
        // 设计板 s05 的树坐标：y 起点 100，组标题后 +28，每个条目 +34，每组结束 +10。
        //
        // 第六十一轮按用户要求「左边太紧凑」把节奏放松：
        //   - 条目行距 34 → [TREE_ITEM_STEP]（行高 [TREE_ITEM_H] + 间隙）；
        //   - 组标题 → 首条目 28 → [TREE_GROUP_STEP]（分组因此一眼能分开）；
        //   - 组尾 → 下一组组标题 10 → [TREE_GROUP_END]。
        val itemW = (leftWidth - NAV_PAD * 2).coerceAtLeast(180)
        // 第三百四十二轮：条目行高 / 行距 / 组间留白全部跟着字号缩放。
        // 25px 的条目在 1.6 档是 40px，仍塞在 52 高的行里就会上下贴边、
        // 相邻两条挤成一团 —— 车机上更难分辨「点的是哪一条」。
        val groupTitleH = sc(30)
        val itemH = sc(TREE_ITEM_H)
        val itemStep = sc(TREE_ITEM_STEP)
        val groupStep = sc(TREE_GROUP_STEP)
        val groupEnd = sc(TREE_GROUP_END)
        var y = TREE_TOP
        for (group in groups) {
            // 导航组标题用强调色（accent）+ 加粗，作为一级菜单的「类别标签」醒目区分；
            // 与条目的区别靠颜色 + 字重，而非把字号拉平。
            val title = stext(group.title, NAV_LABEL, pal.accent, bold = true).apply {
                gravity = Gravity.CENTER
                letterSpacing = 0.16f
            }
            navList.addView(title, abs(TREE_GROUP_X, y - TREE_TOP, itemW, groupTitleH))
            y += groupStep
            for (item in group.items) {
                val row = stext(item.label, NAV_ITEM, pal.text).apply {
                    gravity = Gravity.CENTER
                    setPadding(sc(12), 0, sc(12), 0)
                    // 背景**始终存在**（未选中时是透明底 + 透明描边，画出来等于没有）：
                    // 选中态要渐变过去，就需要一个能改颜色的 drawable 可改。
                    // 圆角 [PILL]：画板的选中态是整条胶囊，不是小圆角块。
                    background = Ui.round(TRANSPARENT, PILL, 1f, TRANSPARENT)
                    // 按压反馈：整行可点，用「行」的缩放幅度（整行缩 4% 太晃）。
                    Motion.press(this, MotionSpec.PRESS_SCALE_ROW)
                    setOnClickListener { select(item.key) }
                }
                navList.addView(row, abs(TREE_ITEM_X, y - TREE_TOP, itemW, itemH))
                navRows[item.key] = row
                // 初始一律按「未选中」记账 —— 下面的 select() 会把它渐变到真正的选中态。
                navRowPaints[item.key] = NavRowPaint(pal.textDim, TRANSPARENT, TRANSPARENT)
                y += itemStep
            }
            y += groupEnd
        }
        // 子 View 全靠 topMargin 定位，按累加高度直接定高并留足底部呼吸空间，确保最后一项完整可滚可点。
        navList.layoutParams = (navList.layoutParams as? FrameLayout.LayoutParams
            ?: FrameLayout.LayoutParams(-1, -2)).also {
            it.height = (y - TREE_TOP).toInt() + 16
        }
        navList.requestLayout()
        select(selectedKey.takeIf { key -> groups.any { g -> g.items.any { it.key == key } } } ?: groups.first().items.first().key)
    }

    private var navPanelView: FrameLayout? = null
    private var contentPanelView: FrameLayout? = null
    private var closeButtonView: TextView? = null

    /** 拖动「设置与通用弹窗透明度」滑杆时，实时刷新设置页两块主面板的不透明度。 */
    fun refreshOpacity(newPal: Palette) {
        pal = withHighContrastText(newPal)
        navPanelView?.background = GlassDrawable(PANEL_RADIUS, pal.surfaceStrong, Skin.GLASS_STROKE, true, true)
        contentPanelView?.background = GlassDrawable(PANEL_RADIUS, pal.surfaceStrong, Skin.GLASS_STROKE, true, true)
        closeButtonView?.background = Ui.round(pal.surfaceStrong, ROW_RADIUS, 1f, Skin.GLASS_STROKE)
    }

    /** 供外部（深链/预览测试）直接切到某一页。 */
    fun showPageKey(key: String) = select(key)

    /** 导入 / 删除自定义壁纸后重建「壁纸」页（预览与按钮状态要跟着变）。 */
    fun refreshWallpaperPage() {
        if (selectedKey == "wallpaper") select("wallpaper")
    }

    /**
     * 重建「车辆信息」页（第179轮）。
     *
     * 「车况卡视角」行的可见性取决于**当前车模编号对应的资产**与「写实车模」开关；
     * 用户在本页里改车模/开关时立刻重建，避免出现「已经切成纯俯视车、这一行还挂着」。
     */
    fun refreshCarInfoPage() {
        if (selectedKey == "carinfo") select("carinfo")
    }

    /**
     * 重建「歌词」页（第138轮）。
     *
     * 「位置复位」把偏移清零之后，**滑杆的读数与滑块位置得跟着回到 0** ——
     * 滑杆只在用户自己拖的时候刷新读数，光改偏好它是不知道的。
     * 跟 [refreshCarInfoPage] 同一个套路：在本页控件里重建本页。
     *
     * ⚠️ 页面 key 有三个（导航树里是 `lyric`，深链还有 `desktoplyric` /
     * `clusterlyric`），三者都渲染 [pageLyric]，所以都要认。
     */
    fun refreshLyricPage() {
        if (selectedKey == "lyric" || selectedKey == "desktoplyric" || selectedKey == "clusterlyric") {
            select(selectedKey)
        }
    }

    private fun select(key: String) {
        selectedKey = key
        for ((k, row) in navRows) {
            paintNavRow(k, row, k == key)
        }
        // 「启动后」只属于「启动切换」页
        // 「开源与声明」不在导航组里，标题固定
        // 第149轮：合并掉的那几个 key 仍然**保留路由**（外部深链 / 旧快捷入口
        // 可能还在用它们），但它们已经不在导航树里了 —— 所以标题要单独给，
        // 否则深链进来会看到一片空白标题。
        val label = when (key) {
            "autostart" -> "启动与开机"
            "cardstyle" -> "桌面卡片"
            "desktoplyric", "clusterlyric" -> "歌词"
            "quickapps" -> "Dock 与导航栏"
            else -> mergedGroups.flatMap { it.items }.firstOrNull { it.key == key }?.label ?: ""
        }
        pageTitle.text = label
        // 离开上一页：把这一页挂的监听 / 定时器摘掉
        pageTeardown?.invoke()
        pageTeardown = null
        body.removeAllViews()
        // 媒体源浮层挂在设置层自己身上（不是 body），换页时也要摘掉，
        // 否则切来切去会一层层叠着隐藏的旧浮层。
        removeMediaPopupLayer()
        // 卡片圆点跟着这一页一起换（新页会重新登记）——
        // 不清的话会拿着上一页的旧视图去「鼓」。
        cardRadios.clear()
        bodyScroll.scrollTo(0, 0)
        // 离开 ADB 页就把结果回调摘掉：后台操作回来时不该再去刷新已经不存在的视图
        if (key != "adb") adbOnResult = null
        // 排障场景：用户进了哪一页 —— 记录页面 key 与中文名
        Logx.event(LogTags.SETTING, "进入设置页", "page" to key, "name" to label)
        when (key) {
            "boot" -> pageBoot()
            "keys" -> pageKeys()
            "tasks" -> pageTasks()
            "autostart" -> pageBoot()
            "daynight" -> pageDayNight()
            "font" -> pageFont()
            "wallpaper" -> pageWallpaper()
            "cardstyle" -> pageCards()
            "cards" -> pageCards()
            "gesture" -> pageGesture()
            "dualpip" -> pageDualPip()
            "instrumentmask" -> pageInstrumentMask()
            "hotspot" -> pageHotspot()
            "adb" -> pageAdb()
            "desktoplyric" -> pageLyric()
            "clusterlyric" -> pageLyric()
            "carinfo" -> pageCarInfo()
            "leapaccount" -> pageLeapAccount()
            "dock" -> pageDock()
            "quickapps" -> pageDock()
            "overlays" -> pageOverlays()
            "oemsettings" -> pageOemSettings()
            "native" -> pageNativeSettings()
            "lyric" -> pageLyric()
            "media" -> pageMedia()
            "voice" -> pageVoice()
            "locksound" -> pageLockSound()
            "diagnostics" -> pageDiagnostics()
            "logs" -> pageLogs()
            "carctl" -> pageCarControl()
            "blind" -> pageBlind()
        }
        // 这一页建好了：补上刚才那次「圆点鼓一下」。
        //
        // 必须在**重建之后**才补 —— 重建之前播的动画会跟着旧视图一起被摘掉，
        // 用户根本看不见（这是整页重建带来的坑，见 [pendingRadioBump]）。
        pendingRadioBump?.let { title ->
            pendingRadioBump = null
            cardRadios[title]?.let { Motion.bump(it) }
        }
    }

    /**
     * 左栏条目的选中态：**颜色渐变**到目标值。
     *
     * ## 为什么改成渐变
     *
     * 之前是硬切（字色、软底、描边一瞬间换掉）。
     * 左栏在车机屏最左边，驾驶员只是**瞥一眼** ——
     * 硬切很容易漏看「现在在哪一页」，尤其切页时眼睛还在正文上。
     * 现在三个颜色都从**当前显示的颜色**渐变过去，
     * 选中位置的变化才真的被看见。
     *
     * @param active 这一条是不是当前页
     */
    private fun paintNavRow(key: String, row: TextView, active: Boolean) {
        val targetText = if (active) pal.accent else pal.textDim
        // 画板的选中态是 **accent 淡底 + accent 字、无描边**（一整条胶囊），
        // 所以描边目标值恒为透明 —— 渐变链路保留，只是不再有那圈 accent 边。
        val targetFill = if (active) pal.accentSoft else TRANSPARENT
        val targetStroke = TRANSPARENT
        val bg = row.background as? GradientDrawable
        if (bg == null) {
            // 兜底：背景不是我们建的那个 drawable（正常不会发生），退回硬切。
            row.setTextColor(targetText)
            row.background = if (active) {
                Ui.round(pal.accentSoft, PILL, 1f, TRANSPARENT)
            } else {
                null
            }
            return
        }
        val state = navRowPaints[key]
            ?: NavRowPaint(targetText, targetFill, targetStroke).also { navRowPaints[key] = it }
        val fromText = state.text
        val fromFill = state.fill
        val fromStroke = state.stroke
        if (fromText == targetText && fromFill == targetFill && fromStroke == targetStroke) {
            // 已经是这个状态了：直接落位。
            // 每次改完设置都会 select(selectedKey) 重建页面，
            // 不做这一步的话每次重建都要空跑一遍动画。
            row.setTextColor(targetText)
            bg.setColor(targetFill)
            bg.setStroke(1, targetStroke)
            return
        }
        Motion.animateProgress(row, MotionSpec.STATE_BUMP_DURATION) { t ->
            // 每帧把「当前显示的颜色」写回状态里 ——
            // 中途被下一次选中打断时，动画要从**真正显示着的颜色**接着走。
            val text = MotionSpec.lerpColor(fromText, targetText, t)
            val fill = MotionSpec.lerpColor(fromFill, targetFill, t)
            val stroke = MotionSpec.lerpColor(fromStroke, targetStroke, t)
            state.text = text
            state.fill = fill
            state.stroke = stroke
            row.setTextColor(text)
            bg.setColor(fill)
            bg.setStroke(1, stroke)
        }
    }

    // ------------------------------------------------------------- 控件库

    /**
     * 一个分区的标题。
     *
     * ## 第149轮的 UI 优化
     *
     * 以前是 `22f textFaint` + `topMargin 8` —— 在 1920 宽的车机屏上，
     * 这个字号配上最弱的那档颜色，**几乎看不见**。
     *
     * 合并页面之后一个页面里会有七八个分区（歌词页就有九个），
     * 分区标题必须一眼能读出来，否则用户根本不知道「下面这一堆是什么」。
     *
     * 所以改成：
     * - 字号 22 → **24**，颜色 `textFaint` → **`textDim`**，并且**加粗**；
     * - 上方留白 8 → **20**（分区之间要能分开）；
     * - 下面加一条 **1px 细线** —— 标题和它管的那一堆设置项之间要有视觉边界。
     */
    private fun section(title: String, parent: LinearLayout = hostCol) {
        // 设计规范 v3 `.blk .bh`：分区标签 18/500 · ink-2（次文字灰）· 字距 0，
        // 与左侧导航组标题同角色同号；不加粗、不上强调色，层级靠「18 分区标签 vs 22 行标题」。
        parent.addView(
            stext(title, GROUP_LABEL, pal.textDim),
            // 行高跟着字号缩放：18px 的组标题在 1.6 档是 28.8px，24 高的框足够放下
            LinearLayout.LayoutParams(-1, sc(GROUP_LABEL_H)).also { it.topMargin = sc(GROUP_GAP) },
        )
    }

    /** 行底 1px 分割线（全库统一走 `Skin.GLASS_STROKE`，夜间自动跟着走）。 */
    private fun hairline(parent: LinearLayout = hostCol) {
        parent.addView(
            View(context).apply { setBackgroundColor(Skin.GLASS_STROKE) },
            LinearLayout.LayoutParams(-1, 1),
        )
    }

    /**
     * 一行说明文字。
     *
     * **返回这个 TextView**：有些说明会跟着用户的选择变
     * （比如第117轮的「歌词布局」—— 切到 KTV 两行时，
     * 说明要从「上一句 / 当前句 / 下一句」改成「当前句在上、下一句在下」）。
     * 那种地方要能**就地改文案**，不能只在建页时写一次。
     */
    private fun note(text: String, parent: LinearLayout = hostCol): TextView {
        // 第150轮：说明行打上标记，测试才能从视图树里把它挑出来
        // （见 [SettingsCopyTest]）—— 精简文案后要能盯住「别又加回来」。
        val tv = stext(text, 16f, pal.textDim).apply {
            // 行距：字号放大后 1.0 倍行距两行几乎贴在一起，统一放松到 1.25 倍 + 10px
            setLineSpacing(fs(10f), 1.25f)
            tag = NOTE_MARK
        }
        parent.addView(tv, LinearLayout.LayoutParams(-1, -2).also { it.topMargin = sc(10) })
        return tv
    }

    /**
     * 一行**原始数据**（不是「说明文字」）—— **不打** [NOTE_MARK]。
     *
     * ## 第221轮：为什么日志预览不该打说明文字的标记
     *
     * [NOTE_MARK] 的含义是「这是一行**说明文案**，要对着白名单核」
     * （第150轮把设置页里的啰嗦文案删干净后立的规矩）。
     *
     * 而「最近日志」那一段显示的是**日志原文**——它是数据，不是文案：
     *
     * - 它天然会随设备变（有多少行、什么内容）；
     * - 它里面**可能包含**被列进 `FORBIDDEN` 的词
     *   （比如某条日志里写了「开机后进入本桌面」）⇒
     *   把它算进「说明文字」会让 [SettingsCopyTest] 误报；
     * - 真机上它一直显示的就是 40 行日志（不是「(暂无日志)」），
     *   只是 Robolectric 里日志目录是空的，才一直显示占位符。
     *
     * 所以：**日志预览走 [noteRaw]，不进文案白名单**。
     */
    private fun noteRaw(text: String, parent: LinearLayout = hostCol): TextView {
        val tv = stext(text, 16f, pal.textDim).apply {
            setLineSpacing(fs(10f), 1.25f)
        }
        parent.addView(tv, LinearLayout.LayoutParams(-1, -2).also { it.topMargin = sc(10) })
        return tv
    }

    /**
     * 统一「行」组件：**标题 [ROW_TITLE] 粗体 + 说明 [ROW_SUB] 弱字 + 右侧控件**。
     *
     * 对齐画板 s01 的行：块高 [ROW_H]（行底一条 1px `Skin.GLASS_STROKE`），
     * 左右内边距由 body 的 [CONTENT_PAD] 给，控件**垂直居中**在行里。
     *
     * 取舍：
     * - 行**不再自带卡片底**，扁平地压在玻璃面板上、靠分割线分隔 ——
     *   画板上所有行都是这个形态，没有「一张卡包住几行」的那种块；
     * - 标题 28 → [ROW_TITLE]，副标题 19 → [ROW_SUB]：
     *   28px 的行标题在 128px 的行里太满，和画板的 18/14 差了一档；
     * - 右侧控件从「顶 +14」改成垂直居中，跟文字基线对齐。
     */
    private fun row(
        control: View,
        label: String,
        subtitle: String? = null,
        height: Int = ROW_H,
        onRowClick: (() -> Unit)? = null,
        /** 右侧控件比常规开关宽时，标题让位要跟着加宽（自动任务行的「测试」+ 开关）。 */
        extraControlGap: Int = 0,
    ) {
        val holder = FrameLayout(context)
        if (onRowClick != null) {
            holder.isClickable = true
            Motion.press(holder, MotionSpec.PRESS_SCALE_ROW)
            holder.setOnClickListener { onRowClick() }
        }
        val textBox = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
        }
        textBox.addView(
            stext(label, ROW_TITLE, pal.text, bold = true),
            LinearLayout.LayoutParams(-1, -2),
        )
        if (!subtitle.isNullOrEmpty()) {
            textBox.addView(
                // 第150轮：副标题打上标记，测试才能把它从视图树里挑出来
                // （见 [SettingsCopyTest]）—— 精简文案后要能盯住「别又加回来」。
                stext(subtitle, ROW_SUB, pal.textDim).apply {
                    tag = SUBTITLE_MARK
                    setLineSpacing(fs(6f), 1.25f)
                },
                LinearLayout.LayoutParams(-1, -2).also { it.topMargin = sc(4) },
            )
        }
        holder.addView(
            textBox,
            FrameLayout.LayoutParams(-1, -2, Gravity.CENTER_VERTICAL or Gravity.START).also {
                // 给右侧控件让出位置，长标题不会被开关压住。
                // 这个距离必须跟着字号放大 —— 字大了但让位不变，标题尾巴会钻到开关底下。
                it.rightMargin = sc(ROW_CONTROL_GAP) + extraControlGap
            },
        )
        holder.addView(
            control,
            FrameLayout.LayoutParams(-2, -2, Gravity.CENTER_VERTICAL or Gravity.END),
        )
        hostCol.addView(holder, LinearLayout.LayoutParams(-1, height))
        hairline()
    }

    /**
     * 行内左侧的行标题（默认设置 / 桌面卡片 / 系统诊断 / 媒体源 四处共用）。
     *
     * ## 为什么必须自己设 `gravity = CENTER_VERTICAL`
     *
     * 这些标题是直接 `addView` 进 `FrameLayout` 行容器的，参数写的是
     * `FrameLayout.LayoutParams(-2, -1, Gravity.START or Gravity.CENTER_VERTICAL)`。
     * 高度 `-1` 是 **MATCH_PARENT** —— 视图已经铺满整行，父容器的
     * `CENTER_VERTICAL` 对它就完全不起作用；而 [Ui.text] 没有设 gravity，
     * 默认是 `TOP|START`，于是字被画在**行顶**：
     * 比居中位置高 `(行高 - 字高) / 2`，在 128 高的行里就是 40px 上下，
     * 看上去贴着上一行的分割线。
     *
     * 用户反馈的「设置界面部分文字未上下居中，个别文字越线」就是这几处
     * （`默认设置` 的两条、`桌面卡片` 的六张卡、`系统诊断` 的系统能力、
     * `媒体源` 的每一行）—— 它们原来都是贴顶的。
     */
    private fun rowTitleText(s: CharSequence, size: Float, color: Int, bold: Boolean = false): TextView =
        stext(s, size, color, bold).apply { gravity = Gravity.CENTER_VERTICAL }

    /**
     * 一行「标签 + 右侧取值」（紧凑档，[KV_ROW_H]）。
     *
     * 画板 s20「当前状态」/ s23「系统能力」都是这一档：行高 ~47、
     * 标签弱字、取值右对齐（可用/正常时用 `OK`）。
     * 它不是「设置行」，所以比 [row] 矮一半多 —— 页面上十行状态也不会糊成一团。
     *
     * @param valueColor 指定取值颜色；不传时按 [ok] 走（绿 / 弱文字）。
     *
     * @return 取值那个 TextView（第五十五轮：ADB 页要在操作后**原地刷新**取值，
     *         所以这里把视图交出去，而不是只往 body 里塞。
     */
    private fun kvRow(
        label: String,
        value: String,
        ok: Boolean,
        valueColor: Int? = null,
        parent: LinearLayout = hostCol,
    ): TextView {
        val holder = FrameLayout(context)
        // 标签铺满整行、取值右对齐**叠**在上面 —— 字号放大后长标签会钻到取值底下。
        // 这里给右侧留出富余（1.6 档下最长的取值是「已授权（点击去设置）」），
        // 并把标签钉成单行：48 高的紧凑行放不下两行字，宁可省略也不让它被裁一半。
        holder.addView(
            stext(label, 16f, pal.textDim).apply {
                gravity = Gravity.CENTER_VERTICAL
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
            },
            FrameLayout.LayoutParams(-1, -1).also { it.rightMargin = sc(260) },
        )
        val readout = stext(value, 16f, valueColor ?: if (ok) pal.ok else pal.textDim).apply {
            gravity = Gravity.CENTER_VERTICAL or Gravity.END
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        holder.addView(
            readout,
            FrameLayout.LayoutParams(-2, -1, Gravity.CENTER_VERTICAL or Gravity.END),
        )
        parent.addView(holder, LinearLayout.LayoutParams(-1, KV_ROW_H))
        hairline(parent)
        return readout
    }

    private fun switchRow(
        label: String,
        initial: Boolean,
        subtitle: String? = null,
        height: Int = ROW_H,
        onChange: (Boolean) -> Unit,
    ) {
        val toggle = BoardSwitch(context)
        toggle.tint = pal.accent
        toggle.checked = initial
        toggle.setOnClickListener {
            toggle.toggle()
            // 状态变了要**看得见**：开关自己的圆点会滑过去，
            // 这里再补一下形变确认 —— 余光里也能察觉「这一下真的生效了」。
            Motion.bump(toggle)
            onChange(toggle.checked)
            onApply?.invoke()
        }
        // 整行点击也可触发开关切换，避免车载触屏仅点 64×36 滑块难以命中。
        row(toggle, label, subtitle, height, onRowClick = { toggle.performClick() })
    }

    /** 一行选择：左侧标题 + 右侧横向滚动的选项条（选项多时也能滚）。 */
    /** 按**下标**取值的选择行（options 是文案，selected 是下标）。 */
    private fun chipRow(
        label: String,
        options: List<String>,
        selected: Int,
        compact: Boolean = false,
        height: Int = ROW_H,
        chipH: Int = 0,
        subtitle: String? = null,
        subtitleMarked: Boolean = true,
        onPick: (Int) -> Unit,
    ) {
        chipRowCore<Int>(label, options, selected, { it }, compact, onPick, subtitle, height, subtitleMarked, chipH)
    }

    /** 按**字符串**取值的选择行（如车型编号 `01` / `02HB` / `03+`，不是下标）。 */
    private fun chipRow(
        label: String,
        options: List<String>,
        selected: String,
        compact: Boolean = false,
        height: Int = ROW_H,
        chipH: Int = 0,
        subtitle: String? = null,
        subtitleMarked: Boolean = true,
        onPick: (String) -> Unit,
    ) {
        chipRowCore<String>(label, options, options.indexOf(selected), { options[it] }, compact, onPick, subtitle, height, subtitleMarked, chipH)
    }

    /**
     * @param compact 收紧每个选项的内边距（22 → 16、间距 6 → 4）。
     *
     * 选项多的一行（氛围灯的 6 个预设）在 1920 宽下会超出可视区一点，
     * 最后一个 chip 被裁掉半截 —— 它不是看不见，是**看起来像被截断**，
     * 比真的看不见更糟。收紧一点正好放下；其它行保持原样。
     */
    private fun <T> chipRowCore(
        label: String,
        options: List<String>,
        selectedIndex: Int,
        valueOf: (Int) -> T,
        compact: Boolean = false,
        onPick: (T) -> Unit,
        subtitle: String? = null,
        height: Int = ROW_H,
        subtitleMarked: Boolean = true,
        chipH: Int = 0,
    ) {
        val holder = FrameLayout(context)
        val labelBox = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
        }
        labelBox.addView(
            stext(label, ROW_TITLE, pal.text, bold = true),
            LinearLayout.LayoutParams(-1, -2),
        )
        if (!subtitle.isNullOrEmpty()) {
            labelBox.addView(
                // 副标题打标记（同 [row]）：测试要能把它从视图树里挑出来。
                // 但**画板新加**的副标题不在 SettingsCopyTest 的白名单里 ——
                // 那种传 subtitleMarked = false，别去冒充「语义 / 互斥」那几类。
                stext(subtitle, ROW_SUB, pal.textDim).apply {
                    if (subtitleMarked) tag = SUBTITLE_MARK
                    setLineSpacing(fs(6f), 1.25f)
                },
                LinearLayout.LayoutParams(-1, -2).also { it.topMargin = sc(4) },
            )
        }
        // 没有标签的行（诊断日志的「日志级别」）**不能**再预留 300px 标签位：
        // 那一行 4 个胶囊本来放得下，被这 300px 一挤就溢出成横向滚动，最后两枚看着像被裁掉。
        val labelTaken = if (label.isEmpty() && subtitle.isNullOrEmpty()) 0 else CHIP_LABEL_W
        if (labelTaken > 0) {
            holder.addView(labelBox, FrameLayout.LayoutParams(labelTaken, -1, Gravity.CENTER_VERTICAL))
        }
        // 画板的 chips **一律右对齐到正文右内边**（s01/s02/s05/s06/s11/s25 都是这个形态）。
        //
        // 以前把 seg 直接塞进 HorizontalScrollView，内容从滚动区左边开始排 ——
        // 于是 3 个选项的一行也贴着左边界，和画板差了整整 800px。
        // 现在：fillViewport 让内容窄时把子容器撑到视口宽，
        // 子容器的 gravity=END 再把胶囊推到右边；内容超宽时照旧可拖动，不被裁。
        val scroll = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            isFillViewport = true
        }
        val seg = buildSegment(options, selectedIndex, compact, chipH) { index ->
            onPick(valueOf(index))
            onApply?.invoke()
        }
        val segBox = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
        }
        segBox.addView(seg, LinearLayout.LayoutParams(-2, -2))
        scroll.addView(segBox, ViewGroup.LayoutParams(-1, -2))
        // 第125轮：**初始就滚到选中项**。
        //
        // 「默认媒体源」有 9 个选项、选中的是第 7 个（通用音乐）——
        // 不滚过去的话，打开设置页看到的是 QQ音乐/网易云一排**没高亮**的 chip，
        // 根本看不出当前选的是哪个。氛围灯那几行选中项在第 0 个，不受影响。
        if (selectedIndex > 0) {
            scroll.post {
                val child = seg.getChildAt(selectedIndex) ?: return@post
                val target = (child.left - scroll.width / 2 + child.width / 2).coerceAtLeast(0)
                scroll.scrollTo(target, 0)
            }
        }
        // 宽度必须占满「标签右侧的剩余空间」（-1 + 左外边距），
        // 否则 wrap_content 的内容会溢出并压在标签上
        holder.addView(
            scroll,
            FrameLayout.LayoutParams(-1, -2, Gravity.CENTER_VERTICAL or Gravity.END).also {
                it.leftMargin = labelTaken
                // 画板 s01 的小胶囊右端在 1838（正文右内边 1866 再缩 28），
                // 其它页的分段/胶囊是贴 1866 —— 只有 chipH>0 的那一类要额外缩。
                if (chipH > 0) it.rightMargin = 28
            },
        )
        hostCol.addView(holder, LinearLayout.LayoutParams(-1, height))
        hairline()
    }

    /**
     * 分段控件（设计板 `.seg`）：**容器透明**，每个选项自己是一颗胶囊。
     *
     * 画板 s07「轮播间隔」/ s23「平台判定」都是这个形态：
     * 未选中 = 一层软白（[Skin.surfaceSoft]）+ 无描边，选中 = accent 12% 底 + accent 描边。
     * 以前是一个 surfaceSoft 大圆角容器把选项包起来 —— 那会在玻璃上再糊一层灰底。
     */
    private fun buildSegment(
        options: List<String>,
        selectedIndex: Int,
        compact: Boolean = false,
        chipH: Int = 0,
        onPick: (Int) -> Unit,
    ): LinearLayout {
        val seg = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            // 容器**不画底**：选项之间留 8px 空隙，靠各自的胶囊分界。
            background = Ui.round(TRANSPARENT, PILL, 0f, TRANSPARENT)
            // 第151轮：打标记，测试要能断言「哪一页还在用 chip 行」。
            tag = CHIP_SEG_MARK
        }
        val views = ArrayList<TextView>()
        options.forEachIndexed { index, text ->
            // 内边距跟着字号缩放：字大了、padding 不变，胶囊就会变成「字顶到边上」。
            val padX = sc(if (chipH > 0) 12 else if (compact) 18 else 24)
            val padY = sc(if (chipH > 0) 8 else 12)
            val item = stext(text, if (chipH > 0) 14f else 16f, pal.textDim)
            item.apply {
                gravity = Gravity.CENTER
                // chipH > 0 = 画板 s01 那类**小胶囊**（34 高、52 宽），
                // 上下内边距按高度收紧；默认行仍旧 12。
                setPadding(padX, padY, padX, padY)
                // 背景**始终存在**（未选中时是软白，选中态渐变过去）：
                // 颜色渐变需要一个能改颜色的 drawable。
                background = Ui.round(pal.surfaceSoft, PILL, 1f, TRANSPARENT)
                // 按压反馈：分段项是「互斥选择」，按下去必须知道点中的是哪一格。
                Motion.press(this)
            }
            item.setOnClickListener {
                views.forEachIndexed { i, v -> paintSegment(v, i == index) }
                // 刚被选中的那一项「鼓一下」——
                // 颜色渐变之外再给一次形变，选中就一定看得见。
                Motion.bump(item)
                onPick(index)
            }
            views.add(item)
            seg.addView(
                item,
                LinearLayout.LayoutParams(-2, -2).also { if (index > 0) it.leftMargin = sc(8) },
            )
        }
        // 初始态**直接落位**（不播动画）：这一页刚建出来，没有「旧颜色」可从。
        views.forEachIndexed { i, v -> paintSegment(v, i == selectedIndex, animate = false) }
        return seg
    }

    /**
     * 分段项两态（设计板 `.seg span`）：
     * - 选中：**accent 12% 底 + 1px accent 描边 + accent 字**；
     * - 未选中：软白底（[Skin.surfaceSoft]）+ 无描边 + 次级文字。
     *
     * ## 为什么改成渐变
     *
     * 分段控件是**互斥选择**：一次只亮一个，点完必须立刻知道「现在选的是谁」。
     * 之前是硬切（字色、底色一瞬间换掉）—— 驾驶员只是瞥一眼，很容易漏看。
     * 现在字色、底色、描边都从**当前显示的颜色**渐变过去，
     * 加上被选中项的「鼓一下」，选择就一定看得见。
     *
     * @param animate false = 直接落位（首次绘制用，没有旧颜色可从）
     */
    private fun paintSegment(seg: TextView, active: Boolean, animate: Boolean = true) {
        val targetText = if (active) pal.accent else pal.textDim
        val targetFill = if (active) pal.accentSoft else pal.surfaceSoft
        val targetStroke = if (active) pal.accent else TRANSPARENT
        // 字重是**排版属性**，没法插值 —— 选中的那格直接加粗。
        seg.typeface = Typeface.create(Typeface.DEFAULT, if (active) Typeface.BOLD else Typeface.NORMAL)
        val state = segmentPaints[seg]
            ?: SegmentPaint(targetText, targetFill, targetStroke).also { segmentPaints[seg] = it }
        val bg = seg.background as? GradientDrawable
        if (bg == null) {
            // 兜底：背景不是我们建的那个 drawable（正常不会发生），退回硬切。
            state.text = targetText
            state.fill = targetFill
            state.stroke = targetStroke
            seg.setTextColor(targetText)
            seg.background = Ui.round(targetFill, PILL, 1f, targetStroke)
            return
        }
        val fromText = state.text
        val fromFill = state.fill
        val fromStroke = state.stroke
        if (!animate || (fromText == targetText && fromFill == targetFill && fromStroke == targetStroke)) {
            state.text = targetText
            state.fill = targetFill
            state.stroke = targetStroke
            seg.setTextColor(targetText)
            bg.setColor(targetFill)
            bg.setStroke(1, targetStroke)
            return
        }
        Motion.animateProgress(seg, MotionSpec.STATE_BUMP_DURATION) { t ->
            // 每帧写回「当前显示的颜色」—— 被打断时才能从真正的画面接着走。
            val text = MotionSpec.lerpColor(fromText, targetText, t)
            val fill = MotionSpec.lerpColor(fromFill, targetFill, t)
            val stroke = MotionSpec.lerpColor(fromStroke, targetStroke, t)
            state.text = text
            state.fill = fill
            state.stroke = stroke
            seg.setTextColor(text)
            bg.setColor(fill)
            bg.setStroke(1, stroke)
        }
    }

    /** 一行选择器：左侧标题 + 右侧当前值（点开另一个面板）。 */
    private fun pickerRow(label: String, valueText: String, onClick: () -> Unit) {
        val value = stext(valueText, 16f, pal.text).apply {
            gravity = Gravity.CENTER
            setPadding(24, 12, 24, 12)
            background = Ui.round(pal.surfaceSoft, ROW_RADIUS, 1f, Skin.GLASS_STROKE)
            // 按压反馈：值胶囊是这一行**唯一**能点的地方，按下去要有回应。
            Motion.press(this)
            setOnClickListener { onClick() }
        }
        row(value, label)
    }

    /**
     * 一行「标签 + 可编辑文本」（接管模块 P2 / P4 用）。
     *
     * ## 为什么不用弹窗输入
     *
     * 车机上「弹窗 + 键盘」是一次完整的窗口切换（还未必有输入法），
     * 行车时体验极差。这里把 `EditText` **直接放在行里**：
     * 点一下就地编辑，改完按「保存」或点别处（失焦）即落盘。
     *
     * 右端那枚「保存」不是多余的：车机触屏常见「点了别处焦点没走」，
     * 有个显式的落盘动作，用户才敢走开。
     */
    private fun textRow(
        label: String,
        value: String,
        hint: String,
        onCommit: (String) -> Unit,
    ): android.widget.EditText {
        val box = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val edit = android.widget.EditText(context).apply {
            setText(value)
            setHint(hint)
            setSingleLine(true)
            setTextColor(pal.text)
            setHintTextColor(pal.textDim)
            // EditText 不走 [stext]，字号得自己乘
            textSize = fs(16f)
            setPadding(sc(20), sc(10), sc(20), sc(10))
            background = Ui.round(pal.surfaceSoft, ROW_RADIUS, 1f, Skin.GLASS_STROKE)
            imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_DONE
            setOnEditorActionListener { _, _, _ ->
                onCommit(text.toString().trim())
                clearFocus()
                true
            }
            setOnFocusChangeListener { _, hasFocus ->
                if (!hasFocus) onCommit(text.toString().trim())
            }
        }
        val save = stext("保存", 16f, pal.accent, bold = true).apply {
            gravity = Gravity.CENTER
            setPadding(20, 12, 20, 12)
            background = Ui.round(pal.accentSoft, ROW_RADIUS)
            Motion.press(this)
            setOnClickListener {
                onCommit(edit.text.toString().trim())
                edit.clearFocus()
                hideIme(edit)
            }
        }
        box.addView(edit, LinearLayout.LayoutParams(560, -2))
        box.addView(save, LinearLayout.LayoutParams(-2, -2).also { it.leftMargin = 12 })
        row(box, label)
        return edit
    }

    /** 收起输入法（车机上点了保存键盘还在，遮住半屏）。 */
    private fun hideIme(view: android.view.View) {
        runCatching {
            val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE)
                as? android.view.inputmethod.InputMethodManager
            imm?.hideSoftInputFromWindow(view.windowToken, 0)
        }
    }

    /**
     * 打开应用多选（「不流转名单」用）。
     *
     * 选择器是现成的 [com.cardesk.launcher.ui.dialogs.AppPickerDialog]，
     * 这里只负责把它挂到设置层上、选完摘掉。
     */
    private fun showAppPicker(
        title: String,
        preselected: Set<String>,
        multi: Boolean,
        onPicked: (Set<String>) -> Unit,
    ) {
        val picker = com.cardesk.launcher.ui.dialogs.AppPickerDialog(
            context,
            pal,
            multiSelect = multi,
            preselected = preselected,
            title = title,
            hintText = if (multi) "勾选即生效；这些应用里的方控按键原样交给车机" else "点一下即选定",
        )
        fun close() {
            runCatching { removeView(picker) }
        }
        picker.onPicked = { set ->
            onPicked(set)
            close()
        }
        picker.onClose = { close() }
        addView(picker, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
    }

    /** 逗号串 → 集合。 */
    private fun csvSet(text: String): Set<String> =
        text.split(',', '，').map { it.trim() }.filter { it.isNotEmpty() }.toSet()

    /**
     * 一行「标签 + 当前值 + 下拉箭头」，点开后在**下方原地展开**一列选项。
     *
     * ## 为什么「默认媒体源」要改成下拉
     *
     * 那一行原来是一排 chip（分段控件）。三个问题：
     * 1. 9 个选项在 1920 宽下挤成两行还要横向滚动；
     * 2. 选中项（默认是「通用音乐」）在**中间**，得靠 `post` 把它滚到可视区才看得见；
     * 3. 打开设置页一眼看不出当前选的是谁 —— chip 行太宽，当前值淹没在中间。
     *
     * 改成一个下拉行：**收起时只占一行，当前值就写在行上**；展开时 9 个选项一次列全。
     *
     * ## 为什么是「原地展开」而不是 PopupWindow
     *
     * 设置页自己就是盖在桌面上的一层浮层，再往上盖一层浮层，层级和裁剪都要重新踩坑
     * （这个项目至今没用过 PopupWindow）。原地展开最稳 ——
     * 展开时下面的内容被推下去，设置页本来就能滚。
     *
     * ## 交互
     *
     * - 点行（标题或值）→ 展开 / 收起；箭头跟着转 180°；
     * - 点某个选项 → 选中、收起、回调 [onPick]；
     * - 选中项在列表里高亮（强调色底 + 强调色字 + 加粗）。
     *
     * @param selectedIndex 当前选中的下标；越界 = 没选中（显示「未选择」）。
     */
    /**
     * 媒体源选择浮层（画板 11，第245轮）。
     *
     * 画板 11 是一枚 **361×625 的紧凑浮层**，三处入口共用同一套版式：
     * 设置页 s05「默认媒体源」、首页音乐卡的来源行（弹在卡片**上方**）、
     * 导航页音乐卡的来源行（**盖在卡片上**）。
     *
     * 设置页原来是把 9 项在行下方**整宽展开**（横跨 1400px 的列表），
     * 和画板那枚窄浮层完全不是一回事 —— 这里改成贴着值胶囊弹出的 PopupWindow。
     */
    private fun mediaPopupRow(
        label: String,
        sources: List<com.cardesk.launcher.core.media.MediaSources.Source>,
        selectedIndex: Int,
        height: Int,
        onPick: (Int) -> Unit,
    ) {
        val holder = FrameLayout(context)
        holder.addView(
            stext(label, ROW_TITLE, pal.text, bold = true).apply {
                gravity = Gravity.CENTER_VERTICAL
            },
            FrameLayout.LayoutParams(CHIP_LABEL_W, -1),
        )

        val valueText = stext(
            sources.getOrNull(selectedIndex)?.label ?: "未选择",
            16f,
            pal.text,
        ).apply {
            gravity = Gravity.CENTER_VERTICAL or Gravity.END
            tag = DROPDOWN_VALUE_MARK
        }
        val chevron = stext("⌄", 16f, pal.textDim).apply { gravity = Gravity.CENTER }
        val valueBox = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = Ui.round(pal.surfaceSoft, ROW_RADIUS, 1f, Skin.GLASS_STROKE)
            setPadding(24, 12, 20, 12)
            isClickable = true
        }
        valueBox.addView(valueText, LinearLayout.LayoutParams(-2, -2))
        valueBox.addView(chevron, LinearLayout.LayoutParams(-2, -2).also { it.leftMargin = 12 })
        holder.addView(
            valueBox,
            FrameLayout.LayoutParams(-2, -2, Gravity.CENTER_VERTICAL or Gravity.END),
        )
        hostCol.addView(holder, LinearLayout.LayoutParams(-1, height))
        hairline()

        // ---- 浮层：挂在**设置层自己**身上（不是 PopupWindow）----
        //
        // 为什么不用 PopupWindow：① 它另起窗口，盖不住本层 Dock 的圆角；
        // ② 单元测试拿不到内容视图（PopupWindow 的内容不在 overlay 的视图树里）。
        // 挂在 overlay 上既能压过两块玻璃面板，也能被测试直接检索。
        // 版式与 `ui/SourceMenuLayer.kt` **逐项对齐**（画板 11 三处入口是同一枚浮层）：
        // 361×625、圆角 28、L2 玻璃、标题 13、行高 64、行文字 20、「当前」12 靠右。
        val panel = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = GlassDrawable(
                radius = 28f,
                fill = pal.surfaceStrong,
                strokeColor = Skin.GLASS_STROKE,
                shadow = true,
                sheen = true,
            )
            isClickable = true
            // 与 `SourceMenuLayer` 一样是 8px 四周内边 —— 纵向 0 会让标题行高少 8px
            // （复核实测：标题中心距顶 21 vs 首页 29）。
            setPadding(8, 8, 8, 8)
            tag = MEDIA_POPUP_TAG
        }
        val layer = FrameLayout(context).apply {
            visibility = View.GONE
            isClickable = true
            setOnClickListener { hidePopup() }
        }
        layer.addView(panel, LayoutParams(MEDIA_POPUP_W, MEDIA_POPUP_H))
        // 页面每次重建都会重新走这里 —— 先把上一层的浮层摘掉，否则会一层层叠上去。
        removeMediaPopupLayer()
        addView(layer, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

        var current = selectedIndex
        val rows = ArrayList<FrameLayout>()
        val labels = ArrayList<TextView>()
        val tags = ArrayList<TextView>()

        panel.addView(
            stext("切换音乐来源", 13f, pal.textDim).apply {
                gravity = Gravity.CENTER_VERTICAL
                setPadding(10, 0, 0, 0)
            },
            LinearLayout.LayoutParams(-1, MEDIA_POPUP_HEADER_H),
        )
        // 9 行 × 64 + 44 会超出 625 的内框 —— 首页那个浮层本来就是 ScrollView，
        // 这里也套一层，避免末行被裁（不复用 ScrollView 时实测裁 11px）。
        val listBox = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        val scroll = ScrollView(context).apply {
            isFillViewport = true
            isVerticalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
        }
        scroll.addView(
            listBox,
            ViewGroup.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT),
        )
        panel.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))

        fun paint() {
            rows.forEachIndexed { i, row ->
                val active = i == current
                row.background = if (active) {
                    Ui.round(pal.withAlpha(pal.accent, 0x1F), 20f)
                } else {
                    null
                }
                tags[i].visibility = if (active) View.VISIBLE else View.GONE
            }
        }

        sources.forEachIndexed { index, src ->
            // 与 `ui/SourceMenuLayer.kt` 的 `buildRow()` **同一套几何**：
            // 行 64、品牌圆点 24（compound drawable）、名称左内边 18、「当前」右内边 16。
            val row = FrameLayout(context).apply { isClickable = true }
            val dot = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(src.brandColor)
                setSize(24, 24)
            }
            val name = stext(src.label, 20f, pal.text).apply {
                gravity = Gravity.CENTER_VERTICAL
                setPadding(18, 0, 0, 0)
                setCompoundDrawablesWithIntrinsicBounds(dot, null, null, null)
                compoundDrawablePadding = 14
                tag = DROPDOWN_OPTION_MARK
                // 名称自己也接点击：无障碍聚焦会落在文字上，
                // 且测试/脚本按「文字可点」找入口时也找得到（行容器不可见文字）。
                isClickable = true
            }
            row.addView(name, FrameLayout.LayoutParams(-1, -1))
            val tagView = stext("当前", 12f, pal.accent).apply {
                gravity = Gravity.CENTER_VERTICAL
            }
            row.addView(
                tagView,
                FrameLayout.LayoutParams(-2, -1, Gravity.END).also { it.rightMargin = 16 },
            )
            rows.add(row)
            labels.add(name)
            tags.add(tagView)
            row.setOnClickListener {
                current = index
                paint()
                valueText.text = src.label
                hidePopup()
                onPick(index)
                onApply?.invoke()
            }
            name.setOnClickListener { row.performClick() }
            listBox.addView(row, LinearLayout.LayoutParams(-1, MEDIA_POPUP_ROW_H))
        }

        paint()

        fun openAt(box: View) {
            layer.visibility = View.VISIBLE
            panel.post {
                val loc = IntArray(2)
                box.getLocationInWindow(loc)
                val self = IntArray(2)
                getLocationInWindow(self)
                val px = loc[0] - self[0]
                val py = loc[1] - self[1]
                // 右缘对齐值胶囊；越界收进屏幕内。
                val left = (px + box.width - MEDIA_POPUP_W)
                    .coerceIn(24, (width - 24 - MEDIA_POPUP_W).coerceAtLeast(24))
                // 优先弹在值胶囊**下方**；下方放不下时才沿屏幕内夹住 ——
                // 不能「放不下就翻到上面」，那样会盖掉状态栏（第一版实测顶到 y=25）。
                // 面板此刻可能还没量过（height=0），用设计高度的兜底值。
                val popupH = if (panel.height > 0) panel.height else 580
                val minTop = Design.STATUS_H.toInt() + 8
                val top = (py + box.height + 10)
                    .coerceAtMost(Design.H.toInt() - 24 - popupH)
                    .coerceAtLeast(minTop)
                (panel.layoutParams as LayoutParams).apply {
                    leftMargin = left
                    topMargin = top
                }
                panel.requestLayout()
            }
        }

        Motion.press(holder, MotionSpec.PRESS_SCALE_ROW)
        holder.setOnClickListener { openAt(valueBox) }
        Motion.press(valueBox)
        valueBox.setOnClickListener { openAt(valueBox) }
    }

    /** 关掉媒体源浮层（没有打开时什么也不做）。 */
    private fun hidePopup() {
        mediaPopupLayer()?.visibility = View.GONE
    }

    /** 找出当前这层浮层的容器（一个铺满的透明点击层 + 里面一枚面板）。 */
    private fun mediaPopupLayer(): FrameLayout? {
        for (i in 0 until childCount) {
            val c = getChildAt(i) as? FrameLayout ?: continue
            if (c.childCount == 1 && c.getChildAt(0)?.tag == MEDIA_POPUP_TAG) return c
        }
        return null
    }

    /** 摘掉上一层的浮层（页面重建时调用）。 */
    private fun removeMediaPopupLayer() {
        while (true) {
            val layer = mediaPopupLayer() ?: return
            removeView(layer)
        }
    }

    private fun dropdownRow(
        label: String,
        options: List<String>,
        selectedIndex: Int,
        height: Int = ROW_H,
        onPick: (Int) -> Unit,
    ) {
        // —— 行：标题 + 右侧「当前值 ⌄」 ——
        val holder = FrameLayout(context)
        holder.addView(
            stext(label, ROW_TITLE, pal.text, bold = true).apply {
                gravity = Gravity.CENTER_VERTICAL
            },
            FrameLayout.LayoutParams(CHIP_LABEL_W, -1),
        )

        val valueText = stext(options.getOrNull(selectedIndex) ?: "未选择", 16f, pal.text).apply {
            gravity = Gravity.CENTER_VERTICAL or Gravity.END
            // 第151轮：打标记，测试才能从视图树里把「当前值」挑出来
            // （见 [SettingsCopyTest]）。
            tag = DROPDOWN_VALUE_MARK
        }
        val chevron = stext("⌄", 16f, pal.textDim).apply { gravity = Gravity.CENTER }
        val valueBox = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            // 值胶囊与 [pickerRow] 同款：surfaceSoft 底 + 1px 玻璃描边 + 行圆角。
            background = Ui.round(pal.surfaceSoft, ROW_RADIUS, 1f, Skin.GLASS_STROKE)
            setPadding(24, 12, 20, 12)
            isClickable = true
        }
        valueBox.addView(valueText, LinearLayout.LayoutParams(-2, -2))
        valueBox.addView(chevron, LinearLayout.LayoutParams(-2, -2).also { it.leftMargin = 12 })
        holder.addView(
            valueBox,
            FrameLayout.LayoutParams(-2, -2, Gravity.CENTER_VERTICAL or Gravity.END),
        )

        hostCol.addView(holder, LinearLayout.LayoutParams(-1, height))
        hairline()

        // —— 展开面板：直接挂在 body 里、紧跟这一行 ——
        //
        // 收起时 GONE（不占空间），展开时 VISIBLE —— 下方的内容自然被推下去。
        // 这样不用在展开时挪 view 的位置，也就不会出现「展开后插错行」的坑。
        val panel = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            background = Ui.round(pal.surfaceSoft, ROW_RADIUS, 1f, Skin.GLASS_STROKE)
            setPadding(0, 6, 0, 6)
        }
        hostCol.addView(panel, LinearLayout.LayoutParams(-1, -2).also {
            // 第151轮：面板**底部**也要留间距 ——
            // 不留的话展开的列表会直接贴住下面那一行（跟 actionButton 那个毛病一样）。
            // GONE 时这个 margin 不生效，收起状态不占任何空间。
            it.bottomMargin = 20
        })

        // 当前选中项的画法（选中 = 强调色底 + 强调色字 + 加粗）。
        fun paintOption(item: TextView, active: Boolean) {
            item.setTextColor(if (active) pal.accent else pal.textDim)
            item.typeface = Typeface.create(Typeface.DEFAULT, if (active) Typeface.BOLD else Typeface.NORMAL)
            item.background = if (active) {
                // 选中 = accent 12% 底（画板口径），圆角跟行一致。
                Ui.round(pal.accentSoft, ROW_RADIUS)
            } else {
                null
            }
        }

        val optionViews = ArrayList<TextView>()
        options.forEach { text ->
            val item = stext(text, 16f, pal.textDim).apply {
                gravity = Gravity.CENTER_VERTICAL
                setPadding(24, 0, 24, 0)
                // 第151轮：打标记，测试才能从视图树里把「展开后的选项」挑出来。
                tag = DROPDOWN_OPTION_MARK
                isClickable = true
                // 按压反馈：选项是展开列表里唯一能点的东西。
                Motion.press(this, MotionSpec.PRESS_SCALE_ROW)
            }
            optionViews.add(item)
            panel.addView(item, LinearLayout.LayoutParams(-1, 56))
        }

        var current = selectedIndex
        optionViews.forEachIndexed { i, v -> paintOption(v, i == current) }

        var expanded = false
        fun toggle() {
            expanded = !expanded
            panel.visibility = if (expanded) View.VISIBLE else View.GONE
            // 箭头转 180° —— **带着过程转**，不是一瞬间翻过去。
            //
            // 箭头是「这一列能不能展开」的唯一提示：
            // 一瞬间翻面的话，余光里只看到两个形状的切换，
            // 转过去才知道「它会动」。
            chevron.animate()
                .rotation(if (expanded) 180f else 0f)
                .setDuration(MotionSpec.KNOB_DURATION)
                .setInterpolator(Motion.STANDARD)
                .start()
            if (expanded) {
                // 展开后把选项带进可视区 ——
                // 这一行可能在正文底部，展开的列表整个落在屏幕外的话，
                // 用户会看到「点了没反应」。
                panel.post {
                    val y = panel.top
                    if (y + panel.height > bodyScroll.height) {
                        bodyScroll.scrollTo(0, (y - bodyScroll.height / 3).coerceAtLeast(0))
                    }
                }
            }
        }

        holder.isClickable = true
        // 按压反馈：这一行（标题 / 值）都能点，整行用「行」的缩放幅度。
        Motion.press(holder, MotionSpec.PRESS_SCALE_ROW)
        holder.setOnClickListener { toggle() }
        // 值盒自己也是可点的入口 —— 它比整行小，用标准幅度更清楚。
        Motion.press(valueBox)
        valueBox.setOnClickListener { toggle() }

        optionViews.forEachIndexed { index, item ->
            item.setOnClickListener {
                current = index
                optionViews.forEachIndexed { i, v -> paintOption(v, i == index) }
                valueText.text = options.getOrNull(index) ?: "未选择"
                if (expanded) toggle()
                onPick(index)
                onApply?.invoke()
            }
        }
    }

    /**
     * 设置页是桌面的**子 View**（`LauncherView.content` 里 `addView` 进去的），
     * 所以桌面的 `onInterceptTouchEvent` 对设置页里的控件**同样生效**：
     * 桌面把「单指横滑超过阈值」当成翻页手势，会把 MOVE 事件抢走。
     *
     * ## 这个 bug 最常见的表现
     *
     * 拖设置页里的滑杆时，滑杆卡住不动，**桌面反而翻页了** ——
     * 因为拖滑杆时手指必然横向移动，一越过阈值就被桌面抢走。
     *
     * ## 修法
     *
     * `requestDisallowInterceptTouchEvent(true)` 会把 `FLAG_DISALLOW_INTERCEPT`
     * 一路传到祖先；祖先的 `ViewGroup.dispatchTouchEvent` 看到这个标志位时，
     * **不会**再去调 `onInterceptTouchEvent` —— 设置页独占这次触摸。
     *
     * ## 踩过的坑：置位时机比「置不置位」重要得多
     *
     * 把 `android-all`（android-14）的 `ViewGroup` 反编译出来看，真相是这样的：
     *
     * ① `dispatchTouchEvent` 在 **ACTION_DOWN** 时会调 `resetTouchState()`，
     *    而 `resetTouchState()` 干的第一件事就是
     *    `mGroupFlags &= ~FLAG_DISALLOW_INTERCEPT` ——
     *    **每次新手势开始，祖先身上的「禁止拦截」标志都会被清掉**。
     *
     * ② 同一段字节码里，`disallowIntercept` 为真时 **不会**去调
     *    `onInterceptTouchEvent`（这正是我们要的效果）。
     *
     * ③ `resetTouchState()` 还会在手势**结束**（UP / CANCEL）时再调一次。
     *
     * 由此推出两条结论：
     *
     * - **「挂上去时置一次」是没用的**：标志会在下一次按下时被清掉，
     *   等于每次手势都没保护。（这一版就是这么写的，结果 bug 还在。）
     * - **「等滑杆回调了再置」也太晚**：`AbsSeekBar.onTouchEvent` 里，
     *   如果自己在一个 `ScrollView` 中（设置页的正文就在 `ScrollView` 里），
     *   按下时走的是 `isInScrollingContainer()` 分支，**不会**调 `startDrag`，
     *   要等**位移超过 touch slop 的第一个 MOVE** 才调 ——
     *   而那个 MOVE 恰恰就是桌面判定「横滑超阈值 → 抢事件」的那个 MOVE。
     *   桌面先抢，滑杆连 `onStartTrackingTouch` 都等不到。
     *   （手指划得快，一个 MOVE 位移就超过阈值，正是最容易复现的场景。）
     *
     * ## 正确做法：在 DOWN 派发**之后**立刻置位
     *
     * `super.dispatchTouchEvent(ev)` 返回时，这次事件已经派发完毕，
     * 而祖先的**下一个 MOVE 还没开始** —— 此时置位，第一个 MOVE 就已经被保护。
     *
     * 顺序也关键：必须在 `super` **之后**调。
     * `super` 内部在 ACTION_DOWN 时会先 `resetTouchState()` 清掉自己身上的标志；
     * 如果在 `super` **之前**调，`requestDisallowInterceptTouchEvent` 里
     * 「已经是这个状态就直接返回」的短路会让标志**传不上去**
     * （子节点还留着 → 认为重复调用 → 直接返回 → 祖先没被置位）。
     */
    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        val handled = super.dispatchTouchEvent(ev)
        requestDisallowInterceptTouchEvent(true)
        return handled
    }

    /**
     * 摘掉设置页时把标志撤掉 —— 否则关掉设置页后桌面就再也翻不了页。
     *
     * 正常情况下手势结束（UP）时 `ViewGroup.resetTouchState()` 也会清掉它，
     * 这里显式清一次是为了兜住「摘掉时还有手指按着」的情况。
     */
    override fun onDetachedFromWindow() {
        // 关设置（LauncherView.closeSettings）只把这层 View 摘掉，不经过 select()，
        // 所以页面挂的后台轮询 / 监听要在这里统一收掉，避免关页后继续跑到超时。
        pageTeardown?.invoke()
        pageTeardown = null
        requestDisallowInterceptTouchEvent(false)
        super.onDetachedFromWindow()
    }

    /**
     * 一行滑块。
     *
     * @param step 步长（例如 30 表示 30 分钟一档）
     * @param format 自定义读数格式（例如把分钟数显示成 "06:00"）
     */
    private fun sliderRow(
        label: String,
        value: Int,
        min: Int,
        max: Int,
        unit: String = "",
        step: Int = 1,
        format: ((Int) -> String)? = null,
        onChange: (Int) -> Unit,
    ) {
        // 用**水平 LinearLayout + 权重**而不是 FrameLayout 叠放。
        //
        // 叠放版把滑杆写死 420 宽、读数写死 130 宽（FrameLayout 右对齐），
        // 只有在单栏整宽（约 1476）下才放得下。s08 / s11 改成两栏后
        // 左栏只有 541 / 570 —— 420+146+130 = 696 > 栏宽，
        // 滑杆被顶到栏外，**压在标题文字上**（用户实测反馈）。
        // 权重方案让滑杆吃掉剩余宽度，任何栏宽都不会重叠。
        val holder = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        // 滑杆行比普通行矮（96 vs 128）：滑杆自己就是一条「控制」，
        // 不需要普通行那么大的上下留白 —— 画板里滑杆行的密度也明显更紧。
        // 标签列宽是固定的 220（给滑杆留长度），字号放大后「仪表背景透明度」这种
        // 7 字标签正好卡在边上 —— 钉成单行 + 省略号，宁可短一点也不换成两行
        // （两行会把 96 高的滑杆行撑破）。
        val caption = stext(label, ROW_TITLE, pal.text, bold = true).apply {
            gravity = Gravity.CENTER_VERTICAL
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        val readout = stext(format?.invoke(value) ?: "$value$unit", 16f, pal.text).apply {
            gravity = Gravity.CENTER_VERTICAL or Gravity.END
            maxLines = 1
        }
        /**
         * 读数「顶一下」。
         *
         * 拖动时数值是**连续**跳的 —— 每一跳都顶一下的话读数会一直抖，
         * 看着像坏了。所以上一次没顶完就不再顶：
         * 顶一次，歇一个 [MotionSpec.VALUE_DURATION]。
         */
        var nudging = false
        fun nudgeReadout() {
            if (nudging) return
            nudging = true
            Motion.nudge(readout)
            readout.postDelayed({ nudging = false }, MotionSpec.VALUE_DURATION)
        }
        // 标签 220 够放下「卡片透明度」这类 5 字标签；剩下的宽度都给滑杆
        // （原来给 300，s08 左栏 541 里滑杆只剩 150px，几乎拖不动）。
        holder.addView(caption, LinearLayout.LayoutParams(SLIDER_LABEL_W, -1))
        val bar = SeekBar(context).apply {
            this.max = ((max - min) / step).coerceAtLeast(0)
            progress = ((value - min) / step).coerceIn(0, this.max)
            progressTintList = android.content.res.ColorStateList.valueOf(pal.accent)
            // 第245轮（用户反馈「滑杆看不见/压在字上」）：轨道底色要给出来。
            // 不给时 SeekBar 用系统默认灰，在近白面板上几乎看不见 ——
            // 圆角为 0 的那一档（进度 0）就只剩一个白点悬在空白里。
            progressBackgroundTintList =
                android.content.res.ColorStateList.valueOf(
                    (pal.text and 0x00FFFFFF) or (0x24 shl 24),
                )
            // 滑块：强调色实心（原来写的是 0xFFF2FFFFFF —— 白色滑块落在白面板上等于没有）。
            thumbTintList = android.content.res.ColorStateList.valueOf(pal.accent)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                    val v = progress * step + min
                    val text = format?.invoke(v) ?: "$v$unit"
                    if (readout.text.toString() != text) {
                        readout.text = text
                        // 数值跳了要「顶一下」——
                        // 光换字在余光里抓不住，位移一下才知道「这里变了」。
                        nudgeReadout()
                    }
                    if (fromUser) {
                        onChange(v)
                        onApply?.invoke()
                    }
                }

                /**
                 * 按下开始拖动 → **禁止祖先抢走 MOVE 事件**。
                 *
                 * ## 这是「第二道保险」
                 *
                 * 主防线是设置页整体的 [dispatchTouchEvent]（在 DOWN 派发之后
                 * 就把标志置上，第一个 MOVE 就已经被保护）。
                 * 这里再置一次是冗余的，但**无害且更保险**：
                 * 万一将来有人改了主防线的置位时机，
                 * 滑杆这一层还能自己把标志抢回来。
                 *
                 * ## 注意：这里只置位，**不复位**
                 *
                 * 复位交给设置页整体（[onDetachedFromWindow]）——
                 * 在这里调 `false` 会把「设置页整体禁止拦截」的标志一起撤掉，
                 * 反而让桌面又开始抢事件。
                 */
                override fun onStartTrackingTouch(seekBar: SeekBar?) {
                    // 用外层的 holder 调（它和 SeekBar 同在这行里，效果一样：
                    // `requestDisallowInterceptTouchEvent` 会从自己这层一路往上传递）。
                    holder.requestDisallowInterceptTouchEvent(true)
                }

                override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
            })
        }
        holder.addView(bar, LinearLayout.LayoutParams(0, 40, 1f).also {
            // 左右各留 16：左边与标题文字分开，右边给读数让位。
            it.marginStart = 16
            it.marginEnd = 16
        })
        holder.addView(readout, LinearLayout.LayoutParams(SLIDER_READOUT_W, -1))
        hostCol.addView(holder, LinearLayout.LayoutParams(-1, 96))
        // 分割线统一走 [hairline]（1px `Skin.GLASS_STROKE`）。
        hairline()
    }

    private fun bodyField(view: android.view.View, height: Int = 60) {
        hostCol.addView(view, LinearLayout.LayoutParams(-1, height).also { it.topMargin = 10 })
    }

    /**
     * 动作按钮（设计板的「白条 / 实底条」）：圆角 [BUTTON_RADIUS]、高 64。
     *
     * @param primary accent 实底（主操作，如「检查更新」「导出诊断包」）
     * @param danger 危险色实底（恢复/删除类）
     * @param full 占满整行、文字左对齐 —— 画板 s20「操作」那 8 条、
     *             s23「重新探测平台与通道」、s13「刷新列表」都是这个形态；
     *             不传时保持「紧凑、居中」，用于页脚那种单个按钮（如 s14 的居中按钮）。
     */
    /**
     * 造一枚按钮（不挂到任何容器上，由调用方决定摆哪儿）。
     *
     * 抽出来是为了 [actionButton]（整行一条）和 [actionPair]（并排两枚）共用同一套
     * 字号 / 圆角 / 填充 / 按压反馈 —— 两处若各写一份，画板那种「白条」很快就不一致了。
     */
    private fun makeButton(text: String, primary: Boolean, danger: Boolean, full: Boolean): TextView =
        // 第五十一轮：实底按钮上的文字用 `--accentInk`（日间白 / 夜间深青），
        // 之前写死夜间的 `0xFF08101C`，日间在青绿实底上几乎看不清。
        stext(
            text,
            18f,
            if (primary || danger) pal.accentInk else pal.text,
            bold = true,
        ).apply {
            gravity = if (full) Gravity.CENTER_VERTICAL or Gravity.START else Gravity.CENTER
            // 内边距跟着字号走：64 高按钮 + 28.8px 字（1.6 档）时，
            // 上下各 14px 只剩 1px 余量，字一大就顶到边。
            setPadding(sc(BUTTON_PAD), sc(14), sc(BUTTON_PAD), sc(14))
            // 第151轮：打标记，测试要能盯住「按钮底边有没有留间距」
            //（见 [SettingsButtonGapTest]）—— 不打标记就只能靠源码断言，
            // 那是查不出「间距够不够」的。
            tag = ACTION_BUTTON_MARK
            background = Ui.round(
                when {
                    danger -> pal.danger
                    primary -> pal.accent
                    // 画板的白条是面板上最实的一档（`surfaceStrong`），
                    // 不是旧版那个跟行底一样的灰 —— 灰按钮在玻璃上等于没有按钮。
                    else -> pal.surfaceStrong
                },
                BUTTON_RADIUS,
                if (primary || danger) 0f else 1f,
                Skin.GLASS_STROKE,
            )
            // 按压反馈：按钮是这一页里最常点的东西，必须有。
            Motion.press(this)
        }

    private fun actionButton(
        text: String,
        primary: Boolean = false,
        danger: Boolean = false,
        full: Boolean = false,
        onClick: () -> Unit,
    ): TextView {
        val tv = makeButton(text, primary, danger, full)
        tv.setOnClickListener { onClick() }
        hostCol.addView(tv, LinearLayout.LayoutParams(if (full) -1 else -2, sc(64)).also {
            // 上 18 / 下 24：按钮和上下内容都要能分开
            // （下间距给得比上间距大，是因为下一块通常是一段说明文字）。
            it.topMargin = sc(18)
            it.bottomMargin = sc(24)
        })
        return tv
    }

    /**
     * 并排两枚**等宽**按钮。
     *
     * 画板里 s06 底部（「立即切换」/「自定义主题色…」）、s07「视频壁纸」（「导入视频…」/
     * 「用系统选择器导入…」）都是并排两枚，不是上下两条。
     *
     * 取舍：两枚按钮**各自保留 18/24 的上下间距**（放进横向容器里就是行内留白）。
     * 看着像多余，其实是故意 —— 测试「按钮底下必须留间距」（`SettingsButtonGapTest`）
     * 是按视图树里所有带标记的按钮查的，并排按钮也算在内；
     * 若在容器里把它们的外边距抹成 0，那条回归就会失守。
     *
     * @param leftPrimary 左边那枚是不是主行动（accent 实底）
     */
    private fun actionPair(
        left: String,
        right: String,
        leftPrimary: Boolean = false,
        onLeft: () -> Unit,
        onRight: () -> Unit,
    ) {
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val l = makeButton(left, leftPrimary, false, false).apply { setOnClickListener { onLeft() } }
        val r = makeButton(right, false, false, false).apply { setOnClickListener { onRight() } }
        row.addView(l, LinearLayout.LayoutParams(0, sc(64), 1f).also {
            it.topMargin = sc(18); it.bottomMargin = sc(24)
        })
        row.addView(r, LinearLayout.LayoutParams(0, sc(64), 1f).also {
            it.topMargin = sc(18); it.bottomMargin = sc(24); it.leftMargin = sc(16)
        })
        hostCol.addView(row, LinearLayout.LayoutParams(-1, -2))
    }

    private fun pillButton(
        parent: ViewGroup,
        label: String,
        primary: Boolean = false,
        onClick: () -> Unit,
    ): TextView {
        val tv = stext(label, 18f, if (primary) pal.accentInk else pal.text, bold = true).apply {
            gravity = Gravity.CENTER
            setPadding(sc(28), sc(14), sc(28), sc(14))
            background = Ui.round(
                if (primary) pal.accent else pal.surfaceStrong,
                BUTTON_RADIUS,
                if (primary) 0f else 1f,
                Skin.GLASS_STROKE,
            )
            // 按压反馈：跟 [actionButton] 同一套手感。
            Motion.press(this)
            setOnClickListener { onClick() }
        }
        parent.addView(tv, LinearLayout.LayoutParams(-2, sc(64)))
        return tv
    }

    /**
     * **两栏**正文（画板 s07 / s08 / s11 / s25 都是左右两栏）。
     *
     * 左栏给固定宽（画板量出来的那一档），右栏吃掉剩下的宽度，中间 [gap]。
     * 两栏各自是一个纵向 LinearLayout，用 [inColumn] 把通用的排版件写进去，
     * 于是「两栏」只是容器的差别，行高 / 标签 / chips 的写法一套到底。
     *
     * @param leftW 左栏宽度（设计像素，含它自己的右内边）
     * @param block 第一参数 = 左栏，第二参数 = 右栏
     */
    private fun twoColumns(leftW: Int, gap: Int = COLUMN_GAP, block: (LinearLayout, LinearLayout) -> Unit) {
        val wrap = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.TOP
        }
        val left = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        val right = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        wrap.addView(left, LinearLayout.LayoutParams(leftW, -2))
        wrap.addView(right, LinearLayout.LayoutParams(0, -2, 1f).also { it.leftMargin = gap })
        body.addView(wrap, LinearLayout.LayoutParams(-1, -2))
        block(left, right)
    }

    /**
     * 在某一栏里排版：期间 [section] / [row] / [note] / chip 行都写进 `col`，
     * 结束后自动切回整页（异常也会切回，不会把后面的页面带歪）。
     */
    private fun <R> inColumn(col: LinearLayout, block: () -> R): R {
        val prev = columnHost
        columnHost = col
        try {
            return block()
        } finally {
            columnHost = prev
        }
    }

    /**
     * 胶囊标签（画板 s05「已安装 / 未安装 / 兜底来源」、s23 状态位都是这个形态）。
     *
     * 形态：**满圆角 + 同色 12% 软底 + 同色字**，高 [PILL_TAG_H]。
     * 颜色一律由调用方从调色板派生（[Palette.ok] / [Palette.textDim] / [Palette.accent] …），
     * 本文件不出现任何字面色值。
     */
    private fun pillTag(text: String, color: Int): TextView {
        val tv = stext(text, PILL_TAG_TEXT, color).apply {
            gravity = Gravity.CENTER
            setPadding(20, 0, 20, 0)
            background = Ui.round(
                pal.withAlpha(color, PILL_TAG_FILL_ALPHA),
                PILL,
                1f,
                pal.withAlpha(color, PILL_TAG_STROKE_ALPHA),
            )
        }
        tv.layoutParams = LinearLayout.LayoutParams(-2, PILL_TAG_H)
        return tv
    }

    private fun readInt(key: String, def: Int) = prefs.intValue(key, def)

    private fun writeInt(key: String, v: Int) {
        prefs.setIntValue(key, v)
        onApply?.invoke()
    }

    /**
     * 记录一次设置变更。
     *
     * 排障场景：真机上「设置改了没生效」—— 用 `key` + `name` + `from` + `to`
     * 就能确认到底写进了哪个偏好键、旧值和新值是什么，落盘日志里可直接 `grep key=xxx`。
     *
     * @param tag 按键增强相关的用 [LogTags.KEYS]，其余用 [LogTags.SETTING]。
     */
    private fun logSetting(
        key: String,
        name: String,
        from: Any?,
        to: Any?,
        tag: String = LogTags.SETTING,
        vararg extra: Pair<String, Any?>,
    ) {
        val fields = arrayOf<Pair<String, Any?>>(
            "key" to key,
            "name" to name,
            "from" to from,
            "to" to to,
        ) + extra
        Logx.i(tag, "设置变更", *fields)
    }

    /**
     * 记录一次设置变更（滑杆/拖动类高频操作）。
     *
     * 高频刷新的设置项不能打 INFO（会刷爆车机存储），这里只进 Logcat。
     */
    private fun logSettingDebug(key: String, name: String, from: Any?, to: Any?) {
        Logx.d(LogTags.SETTING, "设置变更", "key" to key, "name" to name, "from" to from, "to" to to)
    }

    // ------------------------------------------------------------- 各页

    /** 启动切换。 */
    private fun bootBody() {
        // 第155轮：「自动导航投屏」这一项**删掉了**。
        // 它写的 `start_navi_cast_enabled` 全仓没有任何代码读 —— 开机流程里
        // 没有任何导航投屏动作，这个开关从设下那天起就是纯装饰。
        // 跟「桌面开机启动」「胎压数字字号」不同，那两项现在有实现了（见下），
        // 这一项没有 —— 留着只会继续骗人，所以整行拿掉。
        //
        // 落盘键 `start_navi_cast_enabled` 仍保留在 Prefs.kt，
        // 将来真要做导航投屏时可以直接接回去。
        switchRow("自动切换驾驶模式", prefs.startSwitchEnabled) {
            val from = prefs.startSwitchEnabled
            prefs.startSwitchEnabled = it
            logSetting("start_switch_enabled", "自动切换驾驶模式", from, it)
        }
        // 动态读取本车支持的驾驶模式（无主线程 binder 开销，读不到时回落经济 / 舒适 / 运动）。
        val bootModes = VehicleController.supportedDriveModes()
        val modeLabels = bootModes.map { DriveMode.chipLabel(it) }
        // 画板 s01 的目标驾驶模式是小胶囊（约 52×34、右端 1838）。
        chipRow("目标驾驶模式", modeLabels, driveModeIndex(bootModes, prefs.startSwitchMode), chipH = 34) { idx ->
            val from = prefs.startSwitchMode
            val to = bootModes[idx]
            prefs.startSwitchMode = to
            logSetting("start_switch_mode", "目标驾驶模式", from, to)
        }
    }



    /** 按键增强。 */
    /**
     * 「按键增强」页（画板 `s02-keys.png`）。
     *
     * ## 行高是画板的紧凑档，不是 128
     *
     * 画板这页量出来是 93 / 106 / 112 —— 六行 128 会把 884px 的视口撑爆，
     * 底部那块「按键通路」自检区被面板裁掉半截（验收报告：画板按钮
     * 完整落在 y986..1025，实现里只剩上半截）。
     * 现在逐行收窄（开关行 96、键位行 104、目标驾驶模式那行 110），
     * 再加自检区的高度，合计落在面板内。
     *
     * ## chips 右对齐
     *
     * 画板每个键位的动作胶囊都**右对齐到正文右内边**（x 到 1866）。
     * 这里不用单独处理 —— [chipRowCore] 里的 `fillViewport + gravity=END`
     * 已经把全页的胶囊都推到右边了。
     */
    private fun pageKeys() {
        // 零跑方控接管（P0～P4）与上面的「语音助手 / * 键」是两件事：
        // 上面管**语音键**的三个手势，这里管「原车媒体键（上一首/下一首/播放暂停）由谁执行」。
        // 所以这块单独挂一个容器、单独挂载：不受「启用按键增强」总开关影响 ——
        // 否则用户不开按键增强就看不到这个区块，也就永远打不开接管。
        val leapContent = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }

        fun renderLeapContent() {
            leapContent.removeAllViews()
            val prevLeapHost = columnHost
            columnHost = leapContent
            try {
                section("零跑方控接管")
                switchRow("接管原车媒体键", prefs.leapWheelOn, height = KEY_SWITCH_ROW_H) {
                    val from = prefs.leapWheelOn
                    prefs.leapWheelOn = it
                    logSetting("leap_wheel_on", "零跑方控接管", from, it, LogTags.KEYS)
                    com.cardesk.launcher.core.wheel.TakeoverHub.sync(context)
                    renderLeapContent()
                }
                if (prefs.leapWheelOn) {
                    val modeLabels = listOf("自动", "仅会话", "仅广播", "仅系统")
                    dropdownRow(
                        "投递方式",
                        modeLabels,
                        prefs.leapWheelMode.coerceIn(0, 3),
                        height = KEY_ROW_H,
                    ) { idx ->
                        val from = prefs.leapWheelMode
                        prefs.leapWheelMode = idx
                        logSetting("leap_wheel_mode", "投递方式", from, idx, LogTags.KEYS)
                    }
                    pickerRow(
                        "不流转名单",
                        run {
                            val set = csvSet(prefs.leapWheelBypass)
                            if (set.isEmpty()) "未设置" else "${set.size} 个应用"
                        },
                    ) {
                        showAppPicker("不流转的应用", csvSet(prefs.leapWheelBypass), multi = true) { set ->
                            prefs.leapWheelBypass = set.joinToString(",")
                            renderLeapContent()
                        }
                    }
                    kvRow(
                        "接管状态",
                        com.cardesk.launcher.core.wheel.WheelMediaType.statusText(context),
                        ok = com.cardesk.launcher.core.wheel.WheelMediaType.current == 0xffff,
                    )
                    kvRow(
                        "原值 → 现值",
                        com.cardesk.launcher.core.wheel.WheelMediaType.original.toString() +
                            " → " + com.cardesk.launcher.core.wheel.WheelMediaType.current,
                        ok = com.cardesk.launcher.core.wheel.WheelMediaType.current == 0xffff,
                    )
                    val lastLeap = prefs.stringValue(com.cardesk.launcher.core.wheel.WheelRuntime.KEY_DIAG_LAST, "")
                    kvRow(
                        "最近按键",
                        if (lastLeap.isEmpty()) "还没收到（在车上按一下方控）" else lastLeap,
                        ok = lastLeap.isNotEmpty(),
                    )
                    chipRow(
                        "自测",
                        listOf("上一首", "播放暂停", "下一首"),
                        -1,
                        height = KEY_ROW_H,
                    ) { idx ->
                        val act = when (idx) {
                            0 -> com.cardesk.launcher.core.wheel.WheelProtocol.Act.PREV
                            1 -> com.cardesk.launcher.core.wheel.WheelProtocol.Act.TOGGLE
                            else -> com.cardesk.launcher.core.wheel.WheelProtocol.Act.NEXT
                        }
                        val r = com.cardesk.launcher.core.wheel.WheelRuntime.selfTest(context, act)
                        Logx.event(LogTags.KEYS, "方控接管自测", "act" to act.name, "result" to r)
                        prefs.setStringValue(com.cardesk.launcher.core.wheel.WheelRuntime.KEY_DIAG_LAST, "自测 · $r")
                        renderLeapContent()
                    }
                    noteRaw("打开后原车不再自己切歌，按键改为交给「当前真正在放」的那个播放器。")
                } else {
                    noteRaw("接管后原车媒体键交给我们转发；打不开（或写入失败）时什么都不变，车机照旧。")
                }
            } finally {
                columnHost = prevLeapHost
            }
        }

        val keysContent = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }

        fun renderKeysContent() {
            keysContent.removeAllViews()
            if (!prefs.keysEnhanced) {
                keysContent.visibility = View.GONE
                return
            }
            keysContent.visibility = View.VISIBLE
            val prevHost = columnHost
            columnHost = keysContent
            try {
                // 第三百三十二轮：这一段原来叫「语音助手 / * 键」，是**领克（ECarx）**那套键位：
                // 语音键的三个手势 + 自定义 `*` 键。零跑没有 `*` 键，也不发 ECarx 广播，
                // 它发的是 `com.leapmotor.action.METER.CTRL`（value=1/2/3 + 语音键 0x32/0x33）。
                // ⇒ 换成本车真实存在的四个双击槽位 + 语音键长按。
                section("方控键 · 零跑")
                if (!prefs.leapWheelOn) {
                    noteRaw("双击判定靠车机发来的方控广播，先把下面的「接管原车媒体键」打开，这里配的动作才会生效。")
                }
                fun leapSlotRow(slot: KeyActionResolver.LeapSlot, action: Int, setAction: (Int) -> Unit) {
                    keySlot(
                        slot.label,
                        action,
                        setAction,
                        prefs.keyMode(slot.keyName),
                        { prefs.setKeyMode(slot.keyName, it) },
                        prefs.keyTarget(slot.keyName),
                        { prefs.setKeyTarget(slot.keyName, it) },
                    )
                }
                leapSlotRow(KeyActionResolver.LeapSlot.DBL_PREV, prefs.leapDblPrevAction) {
                    prefs.leapDblPrevAction = it
                }
                leapSlotRow(KeyActionResolver.LeapSlot.DBL_NEXT, prefs.leapDblNextAction) {
                    prefs.leapDblNextAction = it
                }
                leapSlotRow(KeyActionResolver.LeapSlot.DBL_TOGGLE, prefs.leapDblToggleAction) {
                    prefs.leapDblToggleAction = it
                }
                leapSlotRow(KeyActionResolver.LeapSlot.DBL_CUSTOM, prefs.leapDblCustomAction) {
                    prefs.leapDblCustomAction = it
                }
                // 语音键：车机自己判好双击/长按才广播（0x33 / 0x32），我们只照单执行。
                keySlot(
                    "双击 语音键",
                    prefs.voiceDoubleAction,
                    { prefs.voiceDoubleAction = it },
                    prefs.voiceDoubleMode,
                    { prefs.voiceDoubleMode = it },
                    prefs.keyTarget("voice_double"),
                    { prefs.setKeyTarget("voice_double", it) },
                )
                keySlot(
                    "长按 语音键",
                    prefs.voiceLongAction,
                    { prefs.voiceLongAction = it },
                    prefs.voiceLongMode,
                    { prefs.voiceLongMode = it },
                    prefs.keyTarget("voice_long"),
                    { prefs.setKeyTarget("voice_long", it) },
                )
                noteRaw(
                    "上一曲/下一曲/播放暂停这三颗键，车机只发「按了一下」，没有按下与抬起" +
                        "⇒ 判不了长按，只能判双击；长按这一档只有语音键有（车机自己判）。",
                )
                noteRaw(
                    "哪一档配了动作，那一档的**单击**就会等一个双击窗口（380ms）再切歌；" +
                        "都配「无」时零延迟，和以前一样。",
                )
                // 第三百一十五轮：车机方控走**广播**（不是 KeyEvent），真车上又没法用 adb
                // 模拟按键（shell 没权限）。所以这一页自己带一块「按键通路」自检：
                // 显示最近一次收到的按键，并能往执行端灌一次按键，
                // 用来在车上确认「配置 → 手势 → 动作」这条链是通的。
                section("按键通路（车机广播）")
                val lastKey = prefs.stringValue(KeyActionExecutor.KEY_DIAG_LAST, "")
                kvRow(
                    "最近按键",
                    if (lastKey.isEmpty()) "还没收到（在车上按一下方控）" else lastKey,
                    ok = lastKey.isNotEmpty(),
                )
                // 第三百三十二轮：自测改成「真灌广播语义」——
                // 以前灌的是 ECarx 的语音键事件，零跑根本不发那东西，测了也不代表实车能通。
                chipRow("自测 · 单击投递", listOf("上一首", "播放暂停", "下一首"), -1, height = KEY_ROW_H) { idx ->
                    val act = when (idx) {
                        0 -> com.cardesk.launcher.core.wheel.WheelProtocol.Act.PREV
                        1 -> com.cardesk.launcher.core.wheel.WheelProtocol.Act.TOGGLE
                        else -> com.cardesk.launcher.core.wheel.WheelProtocol.Act.NEXT
                    }
                    val r = com.cardesk.launcher.core.wheel.WheelRuntime.selfTest(context, act)
                    Logx.event(LogTags.KEYS, "按键增强自测", "act" to act.name, "result" to r)
                    prefs.setStringValue(com.cardesk.launcher.core.wheel.WheelRuntime.KEY_DIAG_LAST, "自测 · $r")
                    renderKeysContent()
                }
                chipRow(
                    "自测 · 双击",
                    listOf("上一曲", "下一曲", "播放暂停", "自定义"),
                    -1,
                    height = KEY_ROW_H,
                ) { idx ->
                    val slot = when (idx) {
                        0 -> KeyActionResolver.LeapSlot.DBL_PREV
                        1 -> KeyActionResolver.LeapSlot.DBL_NEXT
                        2 -> KeyActionResolver.LeapSlot.DBL_TOGGLE
                        else -> KeyActionResolver.LeapSlot.DBL_CUSTOM
                    }
                    val r = com.cardesk.launcher.core.wheel.WheelRuntime.selfTestDouble(context, slot)
                    Logx.event(LogTags.KEYS, "按键增强双击自测", "slot" to slot.name, "result" to r)
                    prefs.setStringValue(com.cardesk.launcher.core.wheel.WheelRuntime.KEY_DIAG_LAST, "自测 · $r")
                    renderKeysContent()
                }

                // 自定义键：各家固件发的值不同，只能让用户在车上按一下把它记下来。
                section("自定义键")
                val customValue = prefs.leapCustomValue
                kvRow(
                    "已学习",
                    if (customValue < 0) "还没学习" else "value=$customValue",
                    ok = customValue >= 0,
                )
                if (prefs.leapCustomLearning) {
                    kvRow("状态", "正在等你的下一次按键…（按一下方向盘上的自定义键）", ok = false)
                }
                actionButton(if (prefs.leapCustomLearning) "取消学习" else "学习：按下一次自定义键") {
                    prefs.leapCustomLearning = !prefs.leapCustomLearning
                    Logx.event(LogTags.KEYS, "自定义键学习状态", "learning" to prefs.leapCustomLearning)
                    renderKeysContent()
                }
                noteRaw(
                    "学到之后，「双击 自定义键」那一档才会生效；学的过程中按到的第一个" +
                        "不认识的键会被记下来，别按错。",
                )
            } finally {
                columnHost = prevHost
            }
        }

        // 拨开「启用按键增强」后立即原地展开下方配置区，无需切页再切回，
        // 且不重建顶行开关本身，避免开关动画被打断或跳动。
        switchRow("启用按键增强", prefs.keysEnhanced, height = KEY_SWITCH_ROW_H) {
            val from = prefs.keysEnhanced
            prefs.keysEnhanced = it
            logSetting("custom_keys_enabled", "启用按键增强", from, it, LogTags.KEYS)
            renderKeysContent()
        }
        hostCol.addView(keysContent, LinearLayout.LayoutParams(-1, -2))
        renderKeysContent()

        // 方控接管独立挂载（放最后，不打乱原有「按键增强」区的位置与顺序）。
        // 关键：不走 keysContent，所以 keysEnhanced 关掉时它仍然可见、可开。
        hostCol.addView(leapContent, LinearLayout.LayoutParams(-1, -2).also { it.topMargin = 12 })
        renderLeapContent()
    }

    /**
     * 一个键位
     * 一行 = 键位名 + 动作选择；动作需要目标时（切驾驶模式 / 打开应用 / 执行自动任务）
     * 就地追加一行「目标」，切换动作时只重建这一小块，不重建整页。
     *
     * 第三百三十二轮：动作集里加了「打开应用」「执行自动任务」，
     * 所以这里从「只管驾驶模式」扩成「按动作类型挂不同的目标行」。
     */
    private fun keySlot(
        label: String,
        action: Int,
        onAction: (Int) -> Unit,
        mode: Int,
        onMode: (Int) -> Unit,
        target: String = "",
        onTarget: ((String) -> Unit)? = null,
    ) {
        var currentAction = action
        var currentMode = mode
        var currentTarget = target
        val modeBox = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }

        fun renderModeBox() {
            modeBox.removeAllViews()
            val needMode = currentAction == Prefs.ACTION_DRIVE_MODE
            val needTarget = currentAction == Prefs.ACTION_OPEN_APP ||
                currentAction == Prefs.ACTION_AUTOMATION
            if (!needMode && !needTarget) {
                modeBox.visibility = View.GONE
                return
            }
            modeBox.visibility = View.VISIBLE
            val prevHost = columnHost
            columnHost = modeBox
            try {
                if (needTarget) {
                    renderTargetRow(currentAction, currentTarget) { picked ->
                        currentTarget = picked
                        onTarget?.invoke(picked)
                        renderModeBox()
                    }
                }
                if (needMode) renderDriveModeRow(currentMode) { to ->
                    val from = currentMode
                    currentMode = to
                    onMode(to)
                    // 排障场景：切换驾驶模式没切过去 —— 记下目标驾驶模式
                    logSetting(
                        keyModeKey(label),
                        "$label·目标驾驶模式",
                        keyModeName(from),
                        keyModeName(to),
                        LogTags.KEYS,
                        "fromValue" to from,
                        "toValue" to to,
                    )
                }
            } finally {
                columnHost = prevHost
            }
        }

        chipRow(
            label,
            KEY_ACTION_LABELS,
            KEY_ACTION_VALUES.indexOf(currentAction).takeIf { it >= 0 } ?: 0,
            height = KEY_ROW_H,
        ) { idx ->
            val from = currentAction
            val to = KEY_ACTION_VALUES[idx]
            currentAction = to
            onAction(to)
            // 排障场景：方向盘按键改绑后没反应 —— 记下键名与改绑前后的动作
            logSetting(
                keyActionKey(label),
                label,
                keyActionName(from),
                keyActionName(to),
                LogTags.KEYS,
                "fromValue" to from,
                "toValue" to to,
            )
            renderModeBox()
        }
        hostCol.addView(modeBox, LinearLayout.LayoutParams(-1, -2))
        renderModeBox()
    }

    /** 目标驾驶模式那行（原 `keySlot` 内联逻辑，抽出来给多个分支复用）。 */
    private fun renderDriveModeRow(current: Int, onPick: (Int) -> Unit) {
        // 画板 s02：这一行紧跟在键位行下面，标题「目标驾驶模式」+ 副标题
        // 「动作为「切换驾驶模式」时使用」，动态列出本车支持的模式。
        val keyModes = VehicleController.supportedDriveModes()
        chipRow(
            "目标驾驶模式",
            keyModes.map { DriveMode.chipLabel(it) },
            driveModeIndex(keyModes, current),
            height = KEY_MODE_ROW_H,
            subtitle = "动作为「切换驾驶模式」时使用",
            // 画板新加的副标题，白名单里没有 → 不打标记（否则 SettingsCopyTest 误报）。
            subtitleMarked = false,
        ) { idx -> onPick(keyModes[idx]) }
    }

    /**
     * 「打开应用 / 执行自动任务」的目标行（第三百三十二轮）。
     *
     * 两种动作的目标形态完全不同：
     * - 打开应用 ⇒ 包名，用现成的应用选择器（单选）；
     * - 执行自动任务 ⇒ 任务 id，用下拉列出用户已配的任务。
     *
     * 没配目标时行里显示「未选择」，并且**不留空档**：动作选了却没目标，
     * 执行端会拦下来提示，而不是静默什么都不做。
     */
    private fun renderTargetRow(action: Int, target: String, onPick: (String) -> Unit) {
        if (action == Prefs.ACTION_AUTOMATION) {
            val tasks = runCatching { ScheduledTasks.load(prefs) }.getOrDefault(mutableListOf())
            if (tasks.isEmpty()) {
                noteRaw("还没有自动任务。到「自动任务」页配一条，这里就能选它。")
                return
            }
            val index = tasks.indexOfFirst { it.id == target }.takeIf { it >= 0 } ?: 0
            dropdownRow(
                "目标任务",
                tasks.map { taskOptionLabel(it) },
                index,
                height = KEY_ROW_H,
            ) { idx -> onPick(tasks[idx].id) }
            noteRaw("执行的是这条任务里配的动作（不看条件），和任务页的「测试执行」同一条通道。")
            return
        }
        val current = target.trim()
        val shown = if (current.isEmpty()) "未选择" else (appLabelOf(current) ?: current)
        pickerRow("目标应用", shown) {
            showAppPicker(
                "双击要打开的应用",
                if (current.isEmpty()) emptySet() else setOf(current),
                multi = false,
            ) { set ->
                set.firstOrNull()?.let(onPick)
            }
        }
    }

    /** 自动任务选项的显示文字：动作 + 条件一目了然，重名时不至于选错。 */
    private fun taskOptionLabel(task: ScheduledTask): String {
        val action = ScheduledTasks.actionLabel(task)
        val cond = runCatching { ScheduledTasks.conditionLabel(task) }.getOrNull()
        return if (cond.isNullOrBlank()) action else "$action（$cond）"
    }

    /** 按键动作值 → 中文名（日志用，认不出来就回显原值）。 */
    private fun keyActionName(value: Int): String {
        val index = KEY_ACTION_VALUES.indexOf(value)
        return if (index >= 0) KEY_ACTION_LABELS[index] else value.toString()
    }

    /** 驾驶模式值 → 中文名（日志用，认不出来就回显原值）。 */
    private fun keyModeName(value: Int): String =
        if (DriveMode.normalizeModeId(value) != DriveMode.SELECTION_NONE) DriveMode.fullLabel(value) else value.toString()

    /** 键位名 → 持久化键名（按键动作），日志用。 */
    private fun keyActionKey(label: String): String = when (label) {
        "单击" -> "voice_click_action"
        "双击" -> "voice_double_action"
        "长按" -> "voice_long_action"
        else -> "key_action_$label"
    }

    /** 键位名 → 持久化键名（目标驾驶模式），日志用。 */
    private fun keyModeKey(label: String): String = when (label) {
        "单击" -> "voice_click_mode"
        "双击" -> "voice_double_mode"
        "长按" -> "voice_long_mode"
        else -> "key_mode_$label"
    }

    /** 取值 → 动态驾驶模式清单下标（未配置/不在清单内时回落第 0 项）。 */
    private fun driveModeIndex(modes: IntArray, value: Int): Int {
        val norm = DriveMode.normalizeModeId(value)
        val index = modes.indexOf(norm)
        return if (index >= 0) index else 0
    }

    /** 外部增删改自动任务后刷新设置页列表。 */
    fun refreshTasks() {
        if (selectedKey == "tasks") select("tasks")
    }

    /** 外部修改槽位 / 状态栏生效应用 / Dock 快捷应用后刷新「Dock 与导航栏」页。 */
    fun refreshDockPage() {
        if (selectedKey == "dock" || selectedKey == "quickapps") select(selectedKey)
    }

    /** 第323轮：选了地图卡的地图应用后，把「地图卡显示」页的值重画一遍。 */
    fun refreshMapCardPage() {
        if (selectedKey == "dualpip") select("dualpip")
    }

    /** 第328轮：选了仪表遮罩的指定应用后，把这一页的值重画一遍。 */
    fun refreshInstrumentMaskPage() {
        if (selectedKey == "instrumentmask") select("instrumentmask")
    }

    /** 自动任务。 */
    private fun pageTasks() {
        // —— 标题行右侧是「导入示例」「+ 添加」
        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        header.addView(stext("自动任务", 18f, pal.textDim), Ui.linear(0, -2, 1f))
        header.addView(
            stext("导入预置", 18f, pal.textDim).apply {
                gravity = Gravity.CENTER
                setPadding(16, 10, 16, 10)
                Motion.press(this, MotionSpec.PRESS_SCALE_ICON)
                setOnClickListener {
                    val list = ScheduledTasks.load(prefs)
                    val existingIds = list.map { it.id }.toSet()
                    val added = ScheduledTasks.examplePresets().filter { it.id !in existingIds }
                    if (added.isNotEmpty()) {
                        list.addAll(added)
                        ScheduledTasks.save(prefs, list)
                    }
                    select(selectedKey)
                }
            },
            Ui.linear(-2, -2),
        )
        header.addView(
            stext("+ 添加", 18f, pal.accent).apply {
                gravity = Gravity.CENTER
                setPadding(16, 10, 16, 10)
                // 按压反馈：这是个纯文字的小入口，最需要提示「点到了」。
                Motion.press(this, MotionSpec.PRESS_SCALE_ICON)
                setOnClickListener {
                    // 排障场景：点击添加直接进入新建任务编辑器
                    Logx.event(LogTags.TASK, "从设置页直接打开新建任务")
                    onEditTask?.invoke(null)
                }
            },
            Ui.linear(-2, -2),
        )
        hostCol.addView(header, Ui.linear(-1, 44, 0f, 0, 12))
        // 说明：让「测试」两个字自己能解释清楚，否则用户会以为它也在等条件
        hostCol.addView(
            stext("「测试」不看条件，立即执行一次该动作，用来确认车控通道是否可用", 15f, pal.textFaint),
            Ui.linear(-1, -2, 0f, 0, 10),
        )

        val tasks = ScheduledTasks.load(prefs)
        // 排障场景：设置页里的任务列表为空 / 数量不对
        Logx.i(LogTags.TASK, "自动任务页加载", "count" to tasks.size)
        if (tasks.isEmpty()) {
            hostCol.addView(
                stext("暂无自动任务，可点击「导入示例」或「+ 添加」创建规则", 16f, pal.textFaint),
                Ui.linear(-1, -2, 0f, 0, 12),
            )
        }
        for (task in tasks) {
            val toggle = BoardSwitch(context).apply {
                tint = pal.accent
                checked = task.enabled
                setOnClickListener {
                    val from = checked
                    toggle()
                    Motion.bump(this)
                    val enabled = checked
                    val list = ScheduledTasks.load(prefs)
                    val idx = list.indexOfFirst { it.id == task.id }
                    if (idx >= 0) {
                        list[idx] = list[idx].copy(enabled = enabled)
                        ScheduledTasks.save(prefs, list)
                        if (enabled) {
                            com.cardesk.launcher.core.TaskScheduler.schedule(context, list[idx])
                        } else {
                            cancelTask(task.id)
                        }
                    }
                    Logx.event(
                        LogTags.TASK,
                        if (enabled) "从设置页启用自动任务" else "从设置页停用自动任务",
                        "id" to task.id,
                        "from" to from,
                        "to" to enabled,
                    )
                }
            }
            // 「测试」：就地跑一次动作（**不看条件**），用来确认动作这一头通不通。
            // 走的是和自动触发完全相同的通道，所以这里成功就等于真触发时也能发出去。
            val testChip = stext("测试", 16f, pal.text, bold = true).apply {
                gravity = Gravity.CENTER
                setPadding(sc(16), sc(9), sc(16), sc(9))
                // 浅色主题下 surfaceSoft 几乎等于底白，「测试」会看成纯文字 ——
                // 用 surfaceStrong + 可见描边，让它一眼是个能点的按钮。
                background = Ui.round(pal.surfaceStrong, PILL, 1f, Skin.GLASS_STROKE)
                Motion.press(this, MotionSpec.PRESS_SCALE_ICON)
                setOnClickListener {
                    val outcome = com.cardesk.launcher.core.AutomationEngine.testRun(context, task)
                    Toast.makeText(
                        context,
                        outcome.summary(),
                        if (outcome.failed) Toast.LENGTH_LONG else Toast.LENGTH_SHORT,
                    ).show()
                }
            }
            val control = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                addView(testChip, LinearLayout.LayoutParams(-2, -2).apply { rightMargin = sc(10) })
                addView(toggle, LinearLayout.LayoutParams(-2, -2))
            }
            // 行宽是固定的，控件比单个开关宽了 60px 左右 —— 不把让位补上，
            // 长标题的尾巴会钻到「测试」底下（`row()` 的默认让位只按开关算）。
            control.measure(
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
            )
            row(
                control,
                appLabelOf(task.target) ?: ScheduledTasks.actionLabel(task),
                ScheduledTasks.conditionLabel(task),
                onRowClick = {
                    Logx.event(LogTags.TASK, "从设置页编辑自动任务", "id" to task.id)
                    onEditTask?.invoke(task)
                },
                // 默认让位是按 64px 宽的开关算的，多出来的宽度全部补给标题
                extraControlGap = (control.measuredWidth - sc(64)).coerceAtLeast(0),
            )
        }
    }

    private fun cancelTask(taskId: String) {
        runCatching { com.cardesk.launcher.core.TaskScheduler.cancel(context, taskId) }
            .onFailure {
                // 排障场景：任务删了但闹钟没取消掉
                Logx.w(LogTags.TASK, "取消任务调度失败", it, "id" to taskId)
            }
    }

    private fun appLabelOf(pkg: String): String? {
        if (pkg.isBlank()) return null
        val pm = context.packageManager
        return runCatching {
            pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
        }.getOrNull()
    }

    /** 桌面自启（case "autostart"）。 */
    private fun autostartBody() {
        // 第155轮：这个开关**接上实现**了。
        //
        // 之前它写进 `desktop_boot_autostart` 就没人读 —— 但其实**功能一直存在**：
        // BootReceiver 开机时会显式拉一次桌面（兜底那些不主动 re-launch HOME 的车机），
        // 只是没有开关管它。现在由用户决定要不要开：
        // - 开（默认）：开机照旧拉桌面（跟今天一模一样）；
        // - 关：开机不显式拉桌面。
        switchRow("桌面开机启动", prefs.bootAutostart) {
            val from = prefs.bootAutostart
            prefs.bootAutostart = it
            logSetting("desktop_boot_autostart", "桌面开机启动", from, it)
        }
    }

    /**
     * 启动与开机（第149轮：把「桌面自启」并进来）。
     *
     * ## 为什么合并
     *
     * 「桌面开机启动」和「启动后投屏 / 切驾驶模式」讲的是**同一件事**：
     * 开机时桌面要干什么。原先分两页，用户为了改一个开关要来回点。
     *
     * 「桌面开机启动」只有 1 个开关，单开一页太浪费。
     */
    private fun pageBoot() {
        // 画板 s01 只有**一个**「开机自启」组标题（以前「启动后」是正文区上方
        // 额外挂的一个 16px 小字，和组标题重复，本轮已删）。
        section("开机自启")
        autostartBody()
        bootBody()
        // 画板底部有一行风险提示（y≈583），以前实现里缺这一句
        // （验收报告 P1-10「说明缺失」）：
        // 「关闭『桌面开机启动』后，开机停在系统桌面，需要手动打开 CarDesk。」
        //
        // 走 [noteRaw]：它是画板**新加**的一条文案，而「说明文字只能剩白名单里那几类」
        // 的白名单在 `SettingsCopyTest`（本轮禁改的测试文件）里 —— 用 [note] 会
        // 让白名单回归误报「又加回来了」。这里不冒充「说明」标记，
        // 白名单该补哪一条由测试文件的维护者按画板补。
        noteRaw("关闭「桌面开机启动」后，开机停在系统桌面，需要手动打开 CarDesk。")
    }

    /**
     * 「字体大小」页（第三百四十二轮）。
     *
     * ## 为什么单独做一页而不是塞进「布局与显示」的某一行
     *
     * 字号是个**要看着调**的东西：给个滑杆，拖动时界面不会跟着变（这一页是
     * 一次建好、事后不重排的），用户只能「调一下 → 退出 → 再进来」才能看到结果。
     * 所以这里做成**档位胶囊 + 微调**：点一下立刻整页重建，所见即所得。
     */
    private fun pageFont() {
        val cur = prefs.settingsFontScale
        // 档位：1.00 = 画板原样（正文行标题 18px），1.30 = 默认
        val presets = listOf(1.00f, 1.15f, 1.30f, 1.45f, 1.60f)
        val labels = listOf("100%", "115%", "130%", "145%", "160%")

        section("字号缩放")
        note(
            "只改设置界面：桌面卡片、状态栏、车窗外的弹窗一个字都不动。\n" +
                "放大后行高会自动撑开，文字不会被切掉。"
        )

        // ---- 预览：这三行就是页面里真实的行标题 / 说明 / 正文 ----
        val preview = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(sc(24), sc(20), sc(24), sc(20))
            background = Ui.round(pal.surfaceSoft, CARD_RADIUS, 1f, Skin.GLASS_STROKE)
        }
        preview.addView(
            stext("接管原车媒体键", ROW_TITLE, pal.text, bold = true),
            LinearLayout.LayoutParams(-1, -2),
        )
        preview.addView(
            stext("行标题 18 → ${(18 * cur).toInt()}px", ROW_SUB, pal.textDim),
            LinearLayout.LayoutParams(-1, -2).also { it.topMargin = sc(6) },
        )
        preview.addView(
            stext(
                "说明文字：放大以后仍然要在这一行里排得下，不能被截断。",
                16f,
                pal.textDim,
            ).apply { setLineSpacing(fs(10f), 1.25f) },
            LinearLayout.LayoutParams(-1, -2).also { it.topMargin = sc(12) },
        )
        hostCol.addView(preview, LinearLayout.LayoutParams(-1, -2).also { it.topMargin = sc(10) })

        section("档位")
        // 当前值可能被下面的 ±5% 微调成 135% 这种「不在档上」的值 ——
        // 那就一个都不选中，别硬凑到最近的档上骗人。
        val picked = presets.indexOfFirst { kotlin.math.abs(it - cur) < 0.005f }
        chipRow("常用档位", labels, picked) { i ->
            prefs.settingsFontScale = presets[i]
            Logx.event(
                LogTags.SETTING, "设置页字号",
                "from" to cur, "to" to presets[i],
            )
            rebuildKeepScroll()
        }
        note("当前 ${(cur * 100).toInt()}%。100% 是画板原样，1.6 是能保证不压字的极限。")

        section("微调")
        actionPair(
            left = "－ 5%",
            right = "＋ 5%",
            onLeft = {
                prefs.settingsFontScale = cur - 0.05f
                rebuildKeepScroll()
            },
            onRight = {
                prefs.settingsFontScale = cur + 0.05f
                rebuildKeepScroll()
            },
        )
        actionButton("恢复默认（${(Prefs.SETTINGS_FONT_SCALE_DEFAULT * 100).toInt()}%）", full = true) {
            prefs.settingsFontScale = Prefs.SETTINGS_FONT_SCALE_DEFAULT
            rebuildKeepScroll()
        }
    }

    /** 日夜模式。 */
    private fun pageDayNight() {
        switchRow("启用日夜模式同步", prefs.dayNightEnabled) {
            val from = prefs.dayNightEnabled
            prefs.dayNightEnabled = it
            logSetting("daynight_enabled", "启用日夜模式同步", from, it)
        }
        // 画板 s06 在开关行和卡片之间有一行分区标签「同步方式」
        // （验收报告：实现里这三张卡直接贴在开关下面，没有这行标签）。
        section("同步方式")
        // 三个来源**并排**（画板 s06 是三张卡片横着排）。
        // 竖着堆三行的话，选一次要滚过半屏才能比出另外两个的差别。
        val modeRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        cardChoice(
            "跟随安卓", "随系统深色模式",
            prefs.dayNightMode == DayNight.MODE_FOLLOW_SYSTEM, modeRow,
        ) {
            val from = prefs.dayNightMode
            prefs.dayNightMode = DayNight.MODE_FOLLOW_SYSTEM
            logSetting("daynight_mode", "日夜模式来源·跟随安卓", from, DayNight.MODE_FOLLOW_SYSTEM)
        }
        cardChoice(
            "跟随光感", "依据环境光传感器",
            prefs.dayNightMode == DayNight.MODE_FOLLOW_SENSOR, modeRow,
        ) {
            val from = prefs.dayNightMode
            prefs.dayNightMode = DayNight.MODE_FOLLOW_SENSOR
            logSetting("daynight_mode", "日夜模式来源·跟随光感", from, DayNight.MODE_FOLLOW_SENSOR)
        }
        cardChoice(
            "跟随时间", "日出日落自动切换",
            prefs.dayNightMode == DayNight.MODE_FOLLOW_TIME, modeRow,
        ) {
            val from = prefs.dayNightMode
            prefs.dayNightMode = DayNight.MODE_FOLLOW_TIME
            logSetting("daynight_mode", "日夜模式来源·跟随时间", from, DayNight.MODE_FOLLOW_TIME)
        }
        hostCol.addView(modeRow, LinearLayout.LayoutParams(-1, -2).also { it.topMargin = 12 })
        if (prefs.dayNightMode == DayNight.MODE_FOLLOW_TIME) {
            section("切换时间")
            timePickerRow("白天开始", prefs.dayStartMin) { prefs.dayStartMin = it }
            timePickerRow("夜间开始", prefs.nightStartMin) { prefs.nightStartMin = it }
        }
        val night = pal.night
        note(
            "当前：" + (if (night) "夜间（深色）" else "日间（浅色）") + " · " +
                (if (prefs.dayNightEnabled) "已启用同步" else "未启用同步"),
        )
        // 画板 s06 底部是**并排两枚**按钮（立即切换 / 自定义主题色…）。
        actionPair(
            "立即切换",
            "自定义主题色…",
            onLeft = { onToggleDayNight?.invoke() ?: onApply?.invoke() },
            onRight = { onShowAccent?.invoke() },
        )
    }

    /**
     * 一张「卡片选项」：标题 + 副标题，选中时 accent 淡底 + accent 描边。
     *
     * ## 动效
     *
     * - 整张卡片按下有反馈（整行可点，用「行」的缩放幅度）；
     * - 选中的那一项，单选圆点会「鼓一下」——
     *   但这一页随后会**整页重建**（见 [pendingRadioBump]），
     *   所以圆点要先登记、重建完再补那一下。
     *
     * ## [host]：为什么值得多一个参数
     *
     * 画板 s06 的三个来源是**横排**的。要横排就得先有一个横向容器，
     * 而 [cardChoice] 原来是直接往 [body] 里塞行的 ——
     * 所以给它一个可选的「挂到哪」：给了就等分宽度挂在那个容器里，
     * 没给就还是整行挂在 [body] 里（现在的调用只有日夜模式页那一处）。
     */
    private fun cardChoice(
        title: String,
        subtitle: String,
        selected: Boolean,
        host: LinearLayout? = null,
        onPick: () -> Unit,
    ) {
        val holder = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            // 卡片圆角 24（设计令牌：卡片一档）。
            background = Ui.round(
                if (selected) pal.accentSoft else pal.surfaceStrong,
                CARD_RADIUS,
                1f,
                if (selected) pal.accent else Skin.GLASS_STROKE,
            )
            setPadding(20, 16, 20, 16)
            // 按压反馈：整张卡片就是一个按钮。
            Motion.press(this, MotionSpec.PRESS_SCALE_ROW)
            setOnClickListener {
                // 选中变化要「看得见」：圆点鼓一下。
                // 但下面 onPick 改完偏好就会 select() 整页重建 ——
                // 重建前的动画会被连着旧视图一起摘掉，所以先记下来。
                pendingRadioBump = title
                onPick()
                onApply?.invoke()
                select(selectedKey)
            }
        }
        val textBox = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
        }
        textBox.addView(
            stext(title, ROW_TITLE, if (selected) pal.accent else pal.text, bold = true),
            LinearLayout.LayoutParams(-1, -2),
        )
        textBox.addView(
            stext(subtitle, ROW_SUB, pal.textDim),
            LinearLayout.LayoutParams(-1, -2).also { it.topMargin = 4 },
        )
        holder.addView(textBox, LinearLayout.LayoutParams(0, -2, 1f))
        val radio = stext(if (selected) "●" else "○", 18f, if (selected) pal.accent else pal.textFaint)
            .apply { gravity = Gravity.CENTER }
        // 登记圆点：重建之后才知道该给哪一个「鼓一下」。
        cardRadios[title] = radio
        holder.addView(radio, LinearLayout.LayoutParams(32, -2))
        if (host != null) {
            host.addView(holder, LinearLayout.LayoutParams(0, CARD_CHOICE_H, 1f).also {
                // 卡片之间 20 的间隙（画板 s06：456 + 21 + 456 + 21 + 462 ≈ 1416）。
                if (host.childCount > 0) it.leftMargin = CARD_CHOICE_GAP
            })
        } else {
            hostCol.addView(holder, LinearLayout.LayoutParams(-1, CARD_CHOICE_H))
        }
    }

    /** 时/分双滚轮。 */
    private fun timePickerRow(label: String, minutes: Int, onChange: (Int) -> Unit) {
        val value = stext(DayNight.formatMinute(minutes), 18f, pal.text).apply {
            gravity = Gravity.CENTER
            setPadding(24, 12, 24, 12)
            // 值胶囊：与 [pickerRow] / [dropdownRow] 同一款（surfaceSoft + 玻璃描边 + 行圆角）。
            background = Ui.round(pal.surfaceSoft, ROW_RADIUS, 1f, Skin.GLASS_STROKE)
            // 按压反馈：值胶囊是这一行唯一能点的地方。
            Motion.press(this)
            setOnClickListener { showTimePicker(label, minutes, onChange) }
        }
        row(value, label)
    }

    private fun showTimePicker(title: String, minutes: Int, onChange: (Int) -> Unit) {
        // 排障场景：日夜切换时间改不了 —— 记下打开了哪个时间选择器
        Logx.event(LogTags.SETTING, "打开时间选择器", "title" to title, "current" to minutes)
        val overlay = FrameLayout(context)
        val scrim = View(context).apply {
            // 第五十一轮：遮罩跟随主题，不再写死 60% 黑。
            setBackgroundColor(Skin.SCRIM)
            isClickable = true
        }
        overlay.addView(scrim, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        val sheet = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = Skin.glass(28f, true, pal.surface)
            setPadding(28, 24, 28, 28)
        }
        overlay.addView(sheet, LayoutParams(520, -2, Gravity.CENTER))

        /**
         * 关掉时间选择器：**先播退场动画，播完再摘层**。
         *
         * 直接 `removeView` 的话退场动画根本没机会播 ——
         * 视图已经不在树上了，画面是「啪」一下消失。
         */
        fun dismissPicker() {
            Motion.exitSheet(sheet, scrim) { (overlay.parent as? ViewGroup)?.removeView(overlay) }
        }

        scrim.setOnClickListener { dismissPicker() }
        sheet.addView(stext(title, 26f, pal.text, bold = true), LinearLayout.LayoutParams(-1, 44))
        // 第150轮：去掉了原来那句「24 小时制 · 点按箭头调整」的说明文字 ——
        // 滚轮本身的样式已经说明了一切。腾出来的间距补在滚轮上面，别让标题和滚轮贴死。
        val wheels = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        val hourPicker = NumberPicker(context).apply {
            minValue = 0
            maxValue = 23
            value = minutes / 60
            wrapSelectorWheel = false
        }
        val minutePicker = NumberPicker(context).apply {
            minValue = 0
            maxValue = 59
            value = minutes % 60
            wrapSelectorWheel = false
        }
        wheels.addView(hourPicker, LinearLayout.LayoutParams(0, 180, 1f))
        wheels.addView(
            stext(":", 48f, pal.text, bold = true).apply { gravity = Gravity.CENTER },
            LinearLayout.LayoutParams(72, 180),
        )
        wheels.addView(minutePicker, LinearLayout.LayoutParams(0, 180, 1f))
        sheet.addView(wheels, LinearLayout.LayoutParams(-1, 200).also { it.topMargin = 20 })
        val buttons = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        buttons.addView(
            stext("取消", 20f, pal.textDim).apply {
                gravity = Gravity.CENTER
                background = Ui.round(pal.surfaceSoft, 22f, 1f, Skin.CHIP_STROKE)
                // 按压反馈：两个按钮是这一层里唯一能点的东西。
                Motion.press(this)
                setOnClickListener {
                    // 排障场景：时间选择器被取消 —— 记下没改
                    Logx.event(LogTags.SETTING, "取消时间选择器", "title" to title)
                    dismissPicker()
                }
            },
            LinearLayout.LayoutParams(0, 60, 1f).also { it.rightMargin = 12 },
        )
        buttons.addView(
            stext("确认", 20f, pal.accentInk, bold = true).apply {
                gravity = Gravity.CENTER
                background = Ui.round(pal.accent, 22f)
                // 按压反馈：同「取消」。
                Motion.press(this)
                setOnClickListener {
                    val picked = DayNight.minuteOfDay(hourPicker.value, minutePicker.value)
                    val from = minutes
                    onChange(picked)
                    // 排障场景：日夜切换时间改了没生效 —— 记下改前改后的分钟数
                    logSetting(
                        timePickerKey(title),
                        title,
                        from,
                        picked,
                    )
                    Logx.event(
                        LogTags.SETTING,
                        "确认时间选择器",
                        "title" to title,
                        "from" to from,
                        "to" to picked,
                        "text" to DayNight.formatMinute(picked),
                    )
                    dismissPicker()
                    onApply?.invoke()
                    select(selectedKey)
                }
            },
            LinearLayout.LayoutParams(0, 60, 1f),
        )
        sheet.addView(buttons, LinearLayout.LayoutParams(-1, 70).also { it.topMargin = 8 })
        addView(overlay, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
    }

    /** 时间选择器标题 → 持久化键名（日志用）。 */
    private fun timePickerKey(title: String): String = when (title) {
        "白天开始" -> "daynight_day_start_min"
        "夜间开始" -> "daynight_night_start_min"
        else -> "daynight_time_$title"
    }

    /**
     * 壁纸设置（第五十七轮新增页）。
     *
     * 第四十九轮「浮屿」把壁纸压成了纯色底，用户明确要求
     * 「默认壁纸不要用纯色的，用风景、拟物类的」——
     * 这一页就是挑风景的入口：上面一张大预览，下面 9 张缩略图（点一下立刻换）。
     *
     * 缩略图画的是**和桌面上完全一样**的那张壁纸（同一个渲染器、同一套日夜配色），
     * 所以「缩略图里长什么样，桌面上就是什么样」。
     */
    /**
     * 壁纸设置（画板 `s07-wallpaper.png`）：**两栏**。
     *
     * 左栏（598 宽）= 当前壁纸大预览 + 自定义壁纸（空框 / 预览 + 导入 / 使用 / 删除）；
     * 右栏（784 宽）= 9 张预设壁纸的 3×3 网格 + 壁纸轮播 + 视频壁纸。
     *
     * ## 以前是「一整条竖排」
     *
     * 大预览 620×349 占满整行，接着又是一块 620×349 的自定义预览，
     * 9 张预设要滚过整整两屏才看得到，轮播和视频壁纸还在更下面 ——
     * 于是验收在「首屏」只看到「当前壁纸 / 自定义壁纸」，判成「画板上的能力没有实现」。
     * 其实这些能力**一直都在**（本页原来就有），只是被两块大预览压到了折叠线以下。
     * 现在按画板分栏：左边看当前 / 自定义，右边一屏就能看到 9 张预设 + 轮播 + 视频。
     *
     * ## 缩略图尺寸跟着栏宽收
     *
     * 右栏 784 宽放 3 列 ⇒ 每格约 254（画板也是 254）。缩略图高度按画板取 107
     * （原来 172 是整行宽时的比例），三行 + 间距一共 398，右栏才塞得下轮播和视频。
     */
    private fun pageWallpaper() {
        val current = com.cardesk.launcher.core.Wallpapers.normalize(prefs.wallpaper)
        val core = com.cardesk.launcher.core.CustomWallpaper
        val hasDayCustom = core.hasDay(context)
        val hasNightCustom = core.hasNight(context)
        val hasCustom = hasDayCustom || hasNightCustom
        val hasDayVideo = com.cardesk.launcher.core.VideoWallpaper.hasDay(context)
        val hasNightVideo = com.cardesk.launcher.core.VideoWallpaper.hasNight(context)
        val hasAnyVideo = hasDayVideo || hasNightVideo
        val usingVideo = prefs.videoWallpaperEnabled && hasAnyVideo
        val usingCustom = !usingVideo && prefs.wallpaperCustom && hasCustom
        val usingDefaultDayNight = !usingVideo && !usingCustom && prefs.wallpaperDefaultDayNight

        val dayCustomBmp = if (hasDayCustom) (core.cachedBitmap(night = false) ?: core.loadScaled(context, night = false)) else null
        val nightCustomBmp = if (hasNightCustom) (core.cachedBitmap(night = true) ?: core.loadScaled(context, night = true)) else null
        val activeCustomIsNight = hasCustom && core.activeSlotIsNight(context, pal.night)
        val activeCustomBmp = if (activeCustomIsNight) (nightCustomBmp ?: dayCustomBmp) else (dayCustomBmp ?: nightCustomBmp)

        val activeVideoIsNight = hasAnyVideo && com.cardesk.launcher.core.VideoWallpaper.activeSlotIsNight(context, pal.night)
        val dayVideoThumb = if (hasDayVideo) com.cardesk.launcher.core.VideoWallpaper.cachedThumbnail(night = false) else null
        val nightVideoThumb = if (hasNightVideo) com.cardesk.launcher.core.VideoWallpaper.cachedThumbnail(night = true) else null
        val activeVideoThumb = if (activeVideoIsNight) (nightVideoThumb ?: dayVideoThumb) else (dayVideoThumb ?: nightVideoThumb)
        val videoThumbViews = ArrayList<Pair<Boolean, android.widget.ImageView>>()
        val videoThumbPlaceholders = ArrayList<Pair<Boolean, View>>()

        var previewThumb: WallpaperThumbView? = null
        var captionView: TextView? = null
        var defaultCard: com.cardesk.launcher.ui.widget.DayNightWallpaperCardView? = null
        var defaultLabel: TextView? = null
        val thumbs = ArrayList<WallpaperThumbView>()
        val labels = ArrayList<TextView>()

        fun modeBadge(label: String, active: Boolean): TextView =
            stext(
                label,
                12f,
                if (active) pal.accentInk else 0xFFF4F8FC.toInt(),
                bold = true,
            ).apply {
                gravity = Gravity.CENTER
                background = Ui.round(
                    if (active) pal.accent else 0xB8121826.toInt(),
                    com.cardesk.launcher.core.Shape.PILL,
                )
                setPadding(12, 3, 12, 3)
            }

        /** 渲染自定义静态壁纸的单个日/夜预览槽（左日间 / 右夜间）。 */
        fun buildStaticSlot(
            badgeLabel: String,
            bmp: android.graphics.Bitmap?,
            isActiveSlot: Boolean,
            emptyHint: String,
            onTap: () -> Unit,
        ): FrameLayout {
            val slot = FrameLayout(context).apply {
                Motion.press(this, MotionSpec.PRESS_SCALE_ICON)
                setOnClickListener { onTap() }
            }
            if (bmp != null) {
                val iv = android.widget.ImageView(context).apply {
                    scaleType = android.widget.ImageView.ScaleType.CENTER_CROP
                    background = Ui.round(pal.surfaceSoft, com.cardesk.launcher.core.Shape.INNER, 1f, Skin.GLASS_STROKE)
                    clipToOutline = true
                    setImageBitmap(bmp)
                }
                slot.addView(iv, FrameLayout.LayoutParams(-1, -1))
                val border = View(context).apply {
                    background = Ui.round(
                        0x00000000,
                        com.cardesk.launcher.core.Shape.INNER,
                        if (isActiveSlot) 2.5f else 1f,
                        if (isActiveSlot) pal.accent else Skin.GLASS_STROKE,
                    )
                }
                slot.addView(border, FrameLayout.LayoutParams(-1, -1))
            } else {
                val dashed = Ui.round(TRANSPARENT, com.cardesk.launcher.core.Shape.INNER, 1f, Skin.GLASS_STROKE)
                dashed.setStroke(1, Skin.GLASS_STROKE, 10f, 7f)
                slot.background = dashed
                slot.addView(
                    stext(emptyHint, 13f, pal.textDim).apply {
                        gravity = Gravity.CENTER
                        setPadding(12, 24, 12, 8)
                    },
                    FrameLayout.LayoutParams(-1, -1),
                )
            }
            slot.addView(
                modeBadge(badgeLabel, isActiveSlot),
                FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.START).also {
                    it.leftMargin = 10
                    it.topMargin = 10
                },
            )
            return slot
        }

        /** 渲染动态视频壁纸的单个日/夜封面略缩图槽（左日间 / 右夜间，与静态双槽同视觉语言）。 */
        fun buildVideoSlot(
            nightSlot: Boolean,
            badgeLabel: String,
            hasSlot: Boolean,
            sizeText: String,
            cachedBmp: android.graphics.Bitmap?,
            isActiveSlot: Boolean,
            emptyHint: String,
            onTap: () -> Unit,
        ): FrameLayout {
            val slot = FrameLayout(context).apply {
                Motion.press(this, MotionSpec.PRESS_SCALE_ICON)
                setOnClickListener { onTap() }
            }
            if (hasSlot) {
                val iv = android.widget.ImageView(context).apply {
                    scaleType = android.widget.ImageView.ScaleType.CENTER_CROP
                    background = Ui.round(pal.surfaceSoft, com.cardesk.launcher.core.Shape.INNER, 1f, Skin.GLASS_STROKE)
                    clipToOutline = true
                    if (cachedBmp != null) setImageBitmap(cachedBmp)
                }
                slot.addView(iv, FrameLayout.LayoutParams(-1, -1))
                val loadingHint = stext("正在加载封面…", 12f, pal.textDim).apply {
                    gravity = Gravity.CENTER
                    visibility = if (cachedBmp != null) View.GONE else View.VISIBLE
                }
                slot.addView(loadingHint, FrameLayout.LayoutParams(-1, -1))
                if (cachedBmp == null) {
                    videoThumbViews.add(nightSlot to iv)
                    videoThumbPlaceholders.add(nightSlot to loadingHint)
                }
                // 右下角胶囊：播放三角 + 文件体积，清晰区分动态视频与静态图。
                val metaBadge = stext("▶ $sizeText", 11f, 0xFFF4F8FC.toInt(), bold = true).apply {
                    gravity = Gravity.CENTER
                    background = Ui.round(0xB8121826.toInt(), com.cardesk.launcher.core.Shape.PILL)
                    setPadding(10, 2, 10, 2)
                }
                slot.addView(
                    metaBadge,
                    FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.END).also {
                        it.rightMargin = 10
                        it.bottomMargin = 10
                    },
                )
                val border = View(context).apply {
                    background = Ui.round(
                        0x00000000,
                        com.cardesk.launcher.core.Shape.INNER,
                        if (isActiveSlot) 2.5f else 1f,
                        if (isActiveSlot) pal.accent else Skin.GLASS_STROKE,
                    )
                }
                slot.addView(border, FrameLayout.LayoutParams(-1, -1))
            } else {
                val dashed = Ui.round(TRANSPARENT, com.cardesk.launcher.core.Shape.INNER, 1f, Skin.GLASS_STROKE)
                dashed.setStroke(1, Skin.GLASS_STROKE, 10f, 7f)
                slot.background = dashed
                slot.addView(
                    stext(emptyHint, 13f, pal.textDim).apply {
                        gravity = Gravity.CENTER
                        setPadding(12, 24, 12, 8)
                    },
                    FrameLayout.LayoutParams(-1, -1),
                )
            }
            slot.addView(
                modeBadge(badgeLabel, isActiveSlot),
                FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.START).also {
                    it.leftMargin = 10
                    it.topMargin = 10
                },
            )
            return slot
        }

        /** 刷新「当前壁纸」预览 + 选中态（跨两栏）。 */
        fun refresh(index: Int, defaultMode: Boolean = usingDefaultDayNight) {
            val spec = com.cardesk.launcher.core.Wallpapers.spec(index)
            previewThumb?.let { p ->
                p.defaultDayNight = defaultMode
                p.palette = pal
                p.spec = spec
            }
            val customDesc = when {
                hasDayCustom && hasNightCustom ->
                    "日间 ${core.dayCount(context)} 张 · 夜间 ${core.nightCount(context)} 张"
                hasNightCustom -> "只有夜间 ${core.nightCount(context)} 张"
                else -> "日间 ${core.dayCount(context)} 张"
            }
            captionView?.text = when {
                usingVideo -> when {
                    hasDayVideo && hasNightVideo -> "当前：动态视频壁纸（日夜双片 · 自动切换）"
                    hasNightVideo -> "当前：动态视频壁纸（夜间版）"
                    else -> "当前：动态视频壁纸"
                }
                usingCustom -> "当前：自定义壁纸（$customDesc）"
                defaultMode -> "当前：默认日夜壁纸 · 随日夜模式自动切换"
                else -> "当前：${spec.name} · ${spec.desc}"
            }
            defaultCard?.chosen = defaultMode
            defaultLabel?.let { lbl ->
                lbl.setTextColor(if (defaultMode) pal.accent else pal.textDim)
                lbl.typeface = Typeface.create(Typeface.DEFAULT, if (defaultMode) Typeface.BOLD else Typeface.NORMAL)
            }
            thumbs.forEachIndexed { i, t ->
                val on = !defaultMode && !usingCustom && !usingVideo && i == index
                t.chosen = on
                labels[i].setTextColor(if (on) pal.accent else pal.textDim)
                labels[i].typeface = Typeface.create(Typeface.DEFAULT, if (on) Typeface.BOLD else Typeface.NORMAL)
            }
        }

        /** 壁纸页模块化玻璃卡片容器：把逻辑上属于同一组的功能收敛成独立卡片，避免零散堆叠。 */
        fun wpCard(topGap: Int = 14, block: () -> Unit) {
            val card = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                background = Ui.round(pal.surfaceSoft, CARD_RADIUS, 1f, Skin.GLASS_STROKE)
                setPadding(18, 14, 18, 14)
            }
            hostCol.addView(card, LinearLayout.LayoutParams(-1, -2).also {
                it.topMargin = topGap
            })
            inColumn(card) { block() }
        }

        /** 卡片内顶栏：左侧标题 + 可选副标签，右侧可选胶囊按钮或自定义控件。 */
        fun wpCardHeader(
            title: String,
            tagText: String? = null,
            rightView: View? = null,
        ) {
            val header = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            header.addView(
                stext(title, 18f, pal.text, bold = true),
                LinearLayout.LayoutParams(-2, -2),
            )
            if (!tagText.isNullOrEmpty()) {
                header.addView(
                    stext(tagText, 12f, pal.textDim).apply {
                        setPadding(10, 2, 10, 2)
                        background = Ui.round(pal.surfaceStrong, com.cardesk.launcher.core.Shape.PILL)
                    },
                    LinearLayout.LayoutParams(-2, -2).also { it.leftMargin = 10 },
                )
            }
            header.addView(View(context), LinearLayout.LayoutParams(0, 1, 1f))
            if (rightView != null) {
                header.addView(rightView, LinearLayout.LayoutParams(-2, -2))
            }
            hostCol.addView(header, LinearLayout.LayoutParams(-1, -2).also {
                it.bottomMargin = 10
            })
        }

        /** 紧凑胶囊入口（卡片顶栏右侧使用，如「浏览在线壁纸 ›」「使用自定义壁纸」）。 */
        fun wpHeaderPill(label: String, primary: Boolean = true, onClick: () -> Unit): TextView =
            stext(
                label,
                14f,
                if (primary) pal.accentInk else pal.text,
                bold = true,
            ).apply {
                gravity = Gravity.CENTER
                setPadding(16, 7, 16, 7)
                background = if (primary) {
                    Ui.round(pal.accent, com.cardesk.launcher.core.Shape.PILL)
                } else {
                    Ui.round(pal.surfaceStrong, com.cardesk.launcher.core.Shape.PILL, 1f, Skin.GLASS_STROKE)
                }
                Motion.press(this)
                setOnClickListener { onClick() }
            }

        /** 卡片内紧凑操作按钮（普通 / 柔和次级 / 描边危险三档，克制清晰、不再堆大红块）。 */
        fun wpButton(
            label: String,
            subtle: Boolean = false,
            danger: Boolean = false,
            onClick: () -> Unit,
        ): TextView = stext(
            label,
            if (subtle || danger) 14f else 15f,
            when {
                danger -> pal.danger
                subtle -> pal.textDim
                else -> pal.text
            },
            bold = !subtle,
        ).apply {
            gravity = Gravity.CENTER
            setPadding(14, 0, 14, 0)
            tag = ACTION_BUTTON_MARK
            background = when {
                danger -> Ui.round(
                    pal.withAlpha(pal.danger, 0x22),
                    BUTTON_RADIUS,
                    1f,
                    pal.withAlpha(pal.danger, 0x70),
                )
                subtle -> Ui.round(TRANSPARENT, BUTTON_RADIUS, 1f, Skin.GLASS_STROKE)
                else -> Ui.round(pal.surfaceStrong, BUTTON_RADIUS, 1f, Skin.GLASS_STROKE)
            }
            Motion.press(this)
            setOnClickListener { onClick() }
        }

        /** 卡片内水平按钮组（1～2 枚并排均分，高 46/40px，底部留正间距满足按钮规范）。 */
        fun wpButtonRow(
            vararg buttons: TextView,
            height: Int = 46,
            topGap: Int = 10,
            bottomGap: Int = 6,
        ) {
            if (buttons.isEmpty()) return
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            buttons.forEachIndexed { idx, btn ->
                row.addView(btn, LinearLayout.LayoutParams(0, height, 1f).also {
                    it.bottomMargin = bottomGap
                    if (idx > 0) it.leftMargin = 10
                })
            }
            hostCol.addView(row, LinearLayout.LayoutParams(-1, -2).also {
                it.topMargin = topGap
            })
        }

        twoColumns(WALLPAPER_COL_W + 24) { left, right ->
            // ------------------------------------------------------ 左栏：当前壁纸 / 自定义静态 / 壁纸轮播
            inColumn(left) {
                // ① 当前生效壁纸 + 在线壁纸入口
                wpCard(topGap = 4) {
                    wpCardHeader(
                        title = "当前壁纸",
                        rightView = wpHeaderPill("浏览在线壁纸 ›", primary = true) {
                            openOnlineWallpaperDialog()
                        },
                    )
                    val previewHolder = FrameLayout(context)
                    if (usingVideo) {
                        val iv = android.widget.ImageView(context).apply {
                            scaleType = android.widget.ImageView.ScaleType.CENTER_CROP
                            background = Ui.round(pal.surfaceSoft, CARD_RADIUS, 1f, Skin.GLASS_STROKE)
                            clipToOutline = true
                            if (activeVideoThumb != null) setImageBitmap(activeVideoThumb)
                        }
                        previewHolder.addView(iv, FrameLayout.LayoutParams(-1, -1))
                        val loadingHint = stext("动态视频封面加载中…", 13f, pal.textDim).apply {
                            gravity = Gravity.CENTER
                            visibility = if (activeVideoThumb != null) View.GONE else View.VISIBLE
                        }
                        previewHolder.addView(loadingHint, FrameLayout.LayoutParams(-1, -1))
                        if (activeVideoThumb == null) {
                            videoThumbViews.add(activeVideoIsNight to iv)
                            videoThumbPlaceholders.add(activeVideoIsNight to loadingHint)
                        }
                        val videoBadge = stext("▶ 动态视频", 12f, 0xFFF4F8FC.toInt(), bold = true).apply {
                            gravity = Gravity.CENTER
                            background = Ui.round(0xB8121826.toInt(), com.cardesk.launcher.core.Shape.PILL)
                            setPadding(12, 3, 12, 3)
                        }
                        previewHolder.addView(
                            videoBadge,
                            FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.END).also {
                                it.rightMargin = 14
                                it.bottomMargin = 14
                            },
                        )
                        val border = View(context).apply {
                            background = Ui.round(0x00000000, CARD_RADIUS, 2f, pal.accent)
                        }
                        previewHolder.addView(border, FrameLayout.LayoutParams(-1, -1))
                    } else if (usingCustom && activeCustomBmp != null) {
                        val iv = android.widget.ImageView(context).apply {
                            scaleType = android.widget.ImageView.ScaleType.CENTER_CROP
                            background = Ui.round(pal.surfaceSoft, CARD_RADIUS, 1f, Skin.GLASS_STROKE)
                            clipToOutline = true
                            setImageBitmap(activeCustomBmp)
                        }
                        previewHolder.addView(iv, FrameLayout.LayoutParams(-1, -1))
                        val border = View(context).apply {
                            background = Ui.round(0x00000000, CARD_RADIUS, 2f, pal.accent)
                        }
                        previewHolder.addView(border, FrameLayout.LayoutParams(-1, -1))
                    } else {
                        val p = WallpaperThumbView(
                            context,
                            com.cardesk.launcher.core.Wallpapers.spec(current),
                            pal.night,
                            pal.accent,
                        ).apply {
                            defaultDayNight = usingDefaultDayNight
                            palette = pal
                            chosen = true
                        }
                        previewThumb = p
                        previewHolder.addView(p, FrameLayout.LayoutParams(-1, -1))
                    }
                    previewHolder.addView(
                        modeBadge(if (pal.night) "当前 · 夜间模式" else "当前 · 日间模式", active = true),
                        FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.START).also {
                            it.leftMargin = 14
                            it.topMargin = 14
                        },
                    )
                    hostCol.addView(previewHolder, LinearLayout.LayoutParams(-1, 210))

                    val caption = stext(
                        "",
                        ROW_SUB,
                        if (usingCustom || usingVideo || usingDefaultDayNight) pal.accent else pal.textDim,
                    )
                    captionView = caption
                    hostCol.addView(caption, LinearLayout.LayoutParams(-1, -2).also { it.topMargin = 10 })
                }

                // ② 自定义壁纸（2.0.22：**日间 12 张 + 夜间 12 张，两套独立图集**）
                //
                // 2.0.19 做成「12 组、每组配日夜两张」，用户实测后要求改回
                // 「白天一套 12 张、晚上另一套 12 张，互不绑定」。
                // 所以这里拆成两个小节，各 6×2 格；点某一格只改**那一套**的选择。
                wpCard(topGap = 14) {
                    val maxCount = com.cardesk.launcher.core.CustomWallpaper.MAX
                    val dayCount = core.dayCount(context)
                    val nightCount = core.nightCount(context)
                    val dayIdx = core.indexOf(context, false)
                    val nightIdx = core.indexOf(context, true)
                    val modeNight = pal.night
                    wpCardHeader(
                        title = "自定义壁纸",
                        tagText = "日间 $dayCount/$maxCount · 夜间 $nightCount/$maxCount",
                        rightView = if ((dayCount + nightCount) > 0 && !usingCustom) {
                            wpHeaderPill("使用自定义壁纸", primary = true) { onUseCustomWallpaper?.invoke() }
                        } else {
                            null
                        },
                    )

                    // 每张先解一张**小缩略图**（RGB_565 + 4 倍降采样，约 0.5 MB/张），
                    // 不碰 CustomWallpaper 的单张全屏缓存 —— 页面关掉就随 GC 走。
                    fun thumbOf(night: Boolean, index: Int): android.graphics.Bitmap? = runCatching {
                        val f = core.fileAt(context, index, night)
                        if (!f.isFile || f.length() <= 0L) return null
                        val o = android.graphics.BitmapFactory.Options().apply {
                            inSampleSize = 4
                            inPreferredConfig = android.graphics.Bitmap.Config.RGB_565
                        }
                        android.graphics.BitmapFactory.decodeFile(f.absolutePath, o)
                    }.getOrNull()

                    /** 一套图集的 6×2 网格（12 格：已填的显示缩略图 + 序号，下一格是「＋」）。 */
                    fun section(title: String, night: Boolean, count: Int, current: Int) {
                        hostCol.addView(
                            stext(
                                title,
                                ROW_SUB,
                                if (usingCustom && modeNight == night) pal.accent else pal.textDim,
                                bold = true,
                            ),
                            LinearLayout.LayoutParams(-1, -2).also { it.topMargin = 12 },
                        )
                        for (rowIndex in 0 until 2) {
                            val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
                            for (col in 0 until 6) {
                                val index = rowIndex * 6 + col
                                val filled = index < count
                                val isAddCell = index == count
                                val cell = buildStaticSlot(
                                    badgeLabel = if (filled) "${index + 1}" else "",
                                    bmp = if (filled) thumbOf(night, index) else null,
                                    isActiveSlot = usingCustom && modeNight == night && filled && index == current,
                                    emptyHint = if (isAddCell) "＋ 添加" else "",
                                    onTap = {
                                        when {
                                            filled -> onSelectCustomWallpaper?.invoke(index, night)
                                            isAddCell && night -> onImportNightWallpaper?.invoke()
                                            isAddCell -> onImportWallpaper?.invoke()
                                        }
                                    },
                                )
                                row.addView(
                                    cell,
                                    LinearLayout.LayoutParams(0, 58, 1f).also {
                                        if (col > 0) it.leftMargin = 8
                                    },
                                )
                            }
                            hostCol.addView(
                                row,
                                LinearLayout.LayoutParams(-1, -2).also {
                                    if (rowIndex > 0) it.topMargin = 6
                                },
                            )
                        }
                    }

                    section("日间壁纸（白天显示，最多 $maxCount 张）", night = false, count = dayCount, current = dayIdx)
                    section("夜间壁纸（夜间显示，最多 $maxCount 张）", night = true, count = nightCount, current = nightIdx)

                    val hint = stext(
                        when {
                            dayCount == 0 && nightCount == 0 ->
                                "还没有照片。日间、夜间各最多 $maxCount 张，分别导入；点任意「＋」开始。"
                            nightCount == 0 ->
                                "夜间还没有照片：晚上会显示日间同一位置那张并压暗。导入夜间照片后夜里就会换图。"
                            dayCount == 0 ->
                                "日间还没有照片：白天会跳过自定义壁纸。补几张日间照片即可。"
                            modeNight && nightCount > 0 ->
                                "当前夜间模式，显示夜间第 ${nightIdx + 1} 张；双指滑动在夜间这 $nightCount 张里循环。"
                            !modeNight && dayCount > 0 ->
                                "当前日间模式，显示日间第 ${dayIdx + 1} 张；双指滑动在日间这 $dayCount 张里循环。"
                            else -> "日间 $dayCount 张、夜间 $nightCount 张，两套各翻各的。"
                        },
                        ROW_SUB,
                        if (usingCustom) pal.accent else pal.textDim,
                    )
                    hostCol.addView(hint, LinearLayout.LayoutParams(-1, -2).also { it.topMargin = 10 })

                    val addActions = ArrayList<TextView>()
                    if (dayCount < maxCount) {
                        addActions.add(wpButton("＋ 日间照片") { onImportWallpaper?.invoke() })
                    }
                    if (nightCount < maxCount) {
                        addActions.add(wpButton("＋ 夜间照片") { onImportNightWallpaper?.invoke() })
                    }
                    if (addActions.isNotEmpty()) {
                        wpButtonRow(*addActions.toTypedArray(), height = 44, topGap = 12)
                    }

                    if (dayCount + nightCount > 0) {
                        val delActions = ArrayList<TextView>()
                        delActions.add(
                            wpButton("删当前这张", danger = true) { onDeleteCurrentWallpaper?.invoke() },
                        )
                        delActions.add(
                            wpButton("清空全部", danger = true) { onDeleteCustomWallpaper?.invoke() },
                        )
                        wpButtonRow(*delActions.toTypedArray(), height = 44, topGap = 8)
                    }
                }

                // ③ 静态壁纸轮播
                wpCard(topGap = 14) {
                    wpCardHeader(title = "壁纸轮播")
                    switchRow(
                        "自动轮播",
                        prefs.wallpaperCarousel,
                        "每隔一段时间自动换一张静态壁纸",
                        height = 56,
                    ) { on ->
                        prefs.wallpaperCarousel = on
                        logSetting(
                            "design_wallpaper_carousel", "壁纸轮播",
                            !on, on, LogTags.SETTING,
                        )
                        onWallpaperCarouselChange?.invoke(on)
                    }
                    val intervalOptions = com.cardesk.launcher.core.WallpaperCarousel.INTERVAL_SECONDS
                        .map { if (it >= 60) "${it / 60} 分钟" else "$it 秒" }
                    val currentInterval = com.cardesk.launcher.core.WallpaperCarousel
                        .normalizeInterval(prefs.wallpaperCarouselIntervalSec)
                    var selectedIdx = intervalOptions.indexOf(
                        if (currentInterval >= 60) "${currentInterval / 60} 分钟" else "$currentInterval 秒",
                    ).coerceAtLeast(0)
                    val intervalRow = LinearLayout(context).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                    }
                    intervalRow.addView(
                        stext("轮播间隔", 16f, pal.text, bold = true),
                        LinearLayout.LayoutParams(-2, -2),
                    )
                    intervalRow.addView(View(context), LinearLayout.LayoutParams(0, 1, 1f))
                    val pillViews = ArrayList<TextView>()
                    fun paintIntervalPills() {
                        pillViews.forEachIndexed { idx, tv ->
                            val on = idx == selectedIdx
                            tv.setTextColor(if (on) pal.accent else pal.textDim)
                            tv.background = if (on) {
                                Ui.round(pal.accentSoft, PILL, 1f, pal.accent)
                            } else {
                                Ui.round(pal.surfaceStrong, PILL, 1f, Skin.GLASS_STROKE)
                            }
                        }
                    }
                    intervalOptions.forEachIndexed { idx, label ->
                        val tv = stext(label, 13f, pal.textDim, bold = true).apply {
                            gravity = Gravity.CENTER
                            setPadding(14, 0, 14, 0)
                            Motion.press(this)
                            setOnClickListener {
                                if (selectedIdx == idx) return@setOnClickListener
                                selectedIdx = idx
                                paintIntervalPills()
                                val sec = com.cardesk.launcher.core.WallpaperCarousel.INTERVAL_SECONDS[idx]
                                prefs.wallpaperCarouselIntervalSec = sec
                                logSetting(
                                    "design_wallpaper_carousel_interval", "轮播间隔",
                                    currentInterval, sec, LogTags.SETTING,
                                )
                            }
                        }
                        pillViews.add(tv)
                        intervalRow.addView(
                            tv,
                            LinearLayout.LayoutParams(-2, 36).also {
                                if (idx > 0) it.leftMargin = 8
                            },
                        )
                    }
                    paintIntervalPills()
                    hostCol.addView(intervalRow, LinearLayout.LayoutParams(-1, 48).also {
                        it.topMargin = 4
                    })
                }
            }

            // ------------------------------------------------------ 右栏：动态视频壁纸 / 默认与预设风景
            inColumn(right) {
                // ① 动态视频壁纸（首屏即见：顶栏内嵌开关 + 日/夜双封面略缩图 + 紧凑状态与操作）
                wpCard(topGap = 4) {
                    val videoOn = prefs.videoWallpaperEnabled && hasAnyVideo
                    val videoSwitch = BoardSwitch(context).apply {
                        tint = pal.accent
                        checked = videoOn
                        setOnClickListener {
                            val next = !checked
                            if (next && !hasAnyVideo) {
                                com.cardesk.launcher.core.log.LogTools.toast(context, "请先导入视频")
                                select("wallpaper")
                                return@setOnClickListener
                            }
                            checked = next
                            prefs.videoWallpaperEnabled = next
                            logSetting("design_video_wallpaper_enabled", "视频壁纸", !next, next, LogTags.SETTING)
                            onVideoWallpaperChange?.invoke(next)
                        }
                    }
                    val switchWrap = LinearLayout(context).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        setOnClickListener { videoSwitch.performClick() }
                    }
                    switchWrap.addView(
                        stext("启用视频壁纸", 14f, pal.textDim),
                        LinearLayout.LayoutParams(-2, -2).also { it.rightMargin = 10 },
                    )
                    switchWrap.addView(videoSwitch, LinearLayout.LayoutParams(-2, -2))
                    wpCardHeader(
                        title = "动态视频壁纸",
                        tagText = "随日夜切换",
                        rightView = switchWrap,
                    )

                    val dayVideoSizeText = com.cardesk.launcher.core.VideoSpec.formatBytes(
                        com.cardesk.launcher.core.VideoWallpaper.sizeBytes(context),
                    )
                    val nightVideoSizeText = com.cardesk.launcher.core.VideoSpec.formatBytes(
                        com.cardesk.launcher.core.VideoWallpaper.nightSizeBytes(context),
                    )
                    val videoSlotsRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
                    val dayVideoSlot = buildVideoSlot(
                        nightSlot = false,
                        badgeLabel = if (usingVideo && !activeVideoIsNight) "日间 · 生效" else "日间动态",
                        hasSlot = hasDayVideo,
                        sizeText = dayVideoSizeText,
                        cachedBmp = dayVideoThumb,
                        isActiveSlot = usingVideo && !activeVideoIsNight,
                        emptyHint = if (!hasAnyVideo) "还没有导入视频" else "未导入日间视频",
                        onTap = { onPickVideoWallpaper?.invoke() },
                    )
                    val nightVideoSlot = buildVideoSlot(
                        nightSlot = true,
                        badgeLabel = if (usingVideo && activeVideoIsNight) "夜间 · 生效" else "夜间动态",
                        hasSlot = hasNightVideo,
                        sizeText = nightVideoSizeText,
                        cachedBmp = nightVideoThumb,
                        isActiveSlot = usingVideo && activeVideoIsNight,
                        emptyHint = "未导入 · 夜间沿用日间",
                        onTap = { onPickNightVideoWallpaper?.invoke() },
                    )
                    videoSlotsRow.addView(dayVideoSlot, LinearLayout.LayoutParams(0, 148, 1f))
                    videoSlotsRow.addView(
                        nightVideoSlot,
                        LinearLayout.LayoutParams(0, 148, 1f).also { it.leftMargin = 12 },
                    )
                    hostCol.addView(videoSlotsRow, LinearLayout.LayoutParams(-1, -2))

                    // 紧凑一行状态条：左右各对应日间/夜间槽位，省去两行高 kvRow
                    val metaRow = LinearLayout(context).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                    }
                    fun buildMetaHalf(label: String, value: String, active: Boolean): LinearLayout =
                        LinearLayout(context).apply {
                            orientation = LinearLayout.HORIZONTAL
                            gravity = Gravity.CENTER_VERTICAL
                            addView(stext(label, 13f, pal.textDim), LinearLayout.LayoutParams(-2, -2))
                            addView(View(context), LinearLayout.LayoutParams(0, 1, 1f))
                            addView(
                                stext(value, 13f, if (active) pal.accent else pal.textDim, bold = active),
                                LinearLayout.LayoutParams(-2, -2),
                            )
                        }
                    metaRow.addView(
                        buildMetaHalf("日间视频", if (hasDayVideo) dayVideoSizeText else "未导入", hasDayVideo),
                        LinearLayout.LayoutParams(0, -2, 1f),
                    )
                    metaRow.addView(
                        buildMetaHalf(
                            "夜间视频",
                            if (hasNightVideo) nightVideoSizeText else "未导入 · 沿用日间",
                            hasNightVideo,
                        ),
                        LinearLayout.LayoutParams(0, -2, 1f).also { it.leftMargin = 12 },
                    )
                    hostCol.addView(metaRow, LinearLayout.LayoutParams(-1, -2).also { it.topMargin = 10 })

                    wpButtonRow(
                        wpButton(if (hasDayVideo) "更换日间视频…" else "导入日间视频…") {
                            onPickVideoWallpaper?.invoke()
                        },
                        wpButton(if (hasNightVideo) "更换夜间视频…" else "导入夜间视频…") {
                            onPickNightVideoWallpaper?.invoke()
                        },
                        height = 46,
                        topGap = 10,
                    )
                    wpButtonRow(
                        wpButton("系统选择日间视频…", subtle = true) { onImportVideoWallpaper?.invoke() },
                        wpButton("系统选择夜间视频…", subtle = true) { onImportNightVideoWallpaper?.invoke() },
                        height = 38,
                        topGap = 4,
                    )
                    val videoDeletes = ArrayList<TextView>()
                    if (hasAnyVideo) {
                        videoDeletes.add(wpButton("删除视频壁纸", danger = true) { onDeleteVideoWallpaper?.invoke() })
                    }
                    if (hasNightVideo) {
                        videoDeletes.add(wpButton("删除夜间视频", danger = true) { onDeleteNightVideoWallpaper?.invoke() })
                    }
                    if (videoDeletes.isNotEmpty()) {
                        wpButtonRow(*videoDeletes.toTypedArray(), height = 40, topGap = 4)
                    }
                }

                // ② 默认日夜壁纸 + 9 款预设风景
                wpCard(topGap = 14) {
                    wpCardHeader(title = "默认与预设壁纸", tagText = "点选即切换")
                    val dnCard = com.cardesk.launcher.ui.widget.DayNightWallpaperCardView(
                        context,
                        pal.accent,
                    ).apply {
                        chosen = usingDefaultDayNight
                        Motion.press(this, MotionSpec.PRESS_SCALE_ICON)
                        setOnClickListener {
                            if (usingDefaultDayNight) return@setOnClickListener
                            prefs.wallpaperDefaultDayNight = true
                            prefs.wallpaperCustom = false
                            prefs.videoWallpaperEnabled = false
                            prefs.videoWallpaper = false
                            logSetting(
                                "design_wallpaper_default_daynight", "壁纸", "preset/custom", "default_daynight",
                                LogTags.SETTING,
                            )
                            refresh(current, defaultMode = true)
                            onUseDefaultDayNightWallpaper?.invoke()
                            select("wallpaper")
                        }
                    }
                    val dnLbl = stext("默认日夜壁纸 · 自动跟随日间 / 夜间模式", 12f, pal.textDim).apply {
                        gravity = Gravity.CENTER
                    }
                    defaultCard = dnCard
                    defaultLabel = dnLbl
                    hostCol.addView(dnCard, LinearLayout.LayoutParams(-1, 74))
                    hostCol.addView(dnLbl, LinearLayout.LayoutParams(-1, WALLPAPER_THUMB_LABEL_H))

                    for (r in 0 until 3) {
                        val line = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
                        for (c in 0 until 3) {
                            val index = r * 3 + c
                            val spec = com.cardesk.launcher.core.Wallpapers.spec(index)
                            val cell = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
                            val thumb = WallpaperThumbView(context, spec, pal.night, pal.accent).apply {
                                Motion.press(this, MotionSpec.PRESS_SCALE_ICON)
                            }
                            val label = stext(spec.name, 12f, pal.textDim).apply {
                                gravity = Gravity.CENTER
                            }
                            cell.addView(thumb, LinearLayout.LayoutParams(-1, 82))
                            cell.addView(label, LinearLayout.LayoutParams(-1, WALLPAPER_THUMB_LABEL_H))
                            line.addView(cell, LinearLayout.LayoutParams(0, -2, 1f).also {
                                if (c > 0) it.leftMargin = 12
                            })
                            thumbs.add(thumb)
                            labels.add(label)
                        }
                        hostCol.addView(line, LinearLayout.LayoutParams(-1, -2).also {
                            it.topMargin = 10
                        })
                    }

                    thumbs.forEachIndexed { index, thumb ->
                        thumb.setOnClickListener {
                            val from = prefs.wallpaper
                            val next = com.cardesk.launcher.core.Wallpapers.normalize(index)
                            if (next == from && !usingDefaultDayNight && !usingCustom && !usingVideo) return@setOnClickListener
                            prefs.wallpaperDefaultDayNight = false
                            prefs.wallpaper = next
                            logSetting(
                                "design_wallpaper_index", "壁纸", from, next, LogTags.SETTING,
                                "name" to com.cardesk.launcher.core.Wallpapers.name(next),
                            )
                            refresh(next, defaultMode = false)
                            onWallpaperChange?.invoke(next)
                            select("wallpaper")
                        }
                    }
                }
            }
        }

        // 两栏都建完再落一次选中态（网格是右栏建的，必须先有 thumb 才能刷）。
        refresh(current)

        // 后台异步加载尚未进内存缓存的视频封面略缩图，抽帧不阻塞设置页打开。
        if (videoThumbViews.isNotEmpty()) {
            val needDay = videoThumbViews.any { !it.first }
            val needNight = videoThumbViews.any { it.first }
            val appCtx = context.applicationContext ?: context
            Thread({
                val dayBmp = if (needDay) com.cardesk.launcher.core.VideoWallpaper.loadThumbnail(appCtx, night = false) else null
                val nightBmp = if (needNight) com.cardesk.launcher.core.VideoWallpaper.loadThumbnail(appCtx, night = true) else null
                post {
                    for ((isNight, iv) in videoThumbViews) {
                        val bmp = if (isNight) nightBmp else dayBmp
                        if (bmp != null && !bmp.isRecycled) {
                            iv.setImageBitmap(bmp)
                        }
                    }
                    for ((isNight, ph) in videoThumbPlaceholders) {
                        val bmp = if (isNight) nightBmp else dayBmp
                        if (bmp != null && !bmp.isRecycled) {
                            ph.visibility = View.GONE
                        } else if (ph is TextView) {
                            ph.text = "已导入视频"
                        }
                    }
                }
            }, "video-thumb-loader").start()
        }
    }

    /** 打开在线壁纸浏览弹窗（静态与动态壁纸均可在弹窗内直接从 R2 下载应用）。 */
    private fun openOnlineWallpaperDialog() {
        val dlg = com.cardesk.launcher.ui.dialogs.OnlineWallpaperDialog(
            context = context,
            pal = pal,
            onApplied = { kind, night ->
                onOnlineWallpaperApplied?.invoke(kind, night)
            },
        )
        dlg.onClose = {
            dlg.dismissAnimated { removeView(dlg) }
        }
        addView(dlg, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
    }

    /**
     * 卡片风格（第五十八轮新增页）：**透明度 / 颜色 / 圆角**。
     *
     * 这一页改的是**全局 token**：
     * - **透明度** → 卡面 + 卡内两层一起变透明（壁纸透得出来）；
     * - **颜色** → 换掉卡面色，卡内两层按「浮屿」的明度差规则派生；
     * - **圆角** → 卡片圆角可调，内嵌块 / 图标底**等比缩放**。
     *
     * 改动**即时生效**：设置页自己刷新预览，同时通知桌面重算 token 并刷新画面。
     */

    // ------------------------------------------------------------- 桌面卡片（C2）

    /**
     * 桌面卡片布局（第九十五轮 C2）：每张卡的宽度档位与显隐。
     *
     * 顺序拖拽仍在桌面上长按拖动；这里只调整宽度和显隐，改完立即落盘并重排。
     */
    /**
     * 桌面卡片（第149轮：把「卡片风格」并进来）。
     *
     * ## 为什么合并
     *
     * 「卡片风格」（透明度 / 颜色 / 圆角）和「桌面卡片」（摆哪些卡、宽度、显隐）
     * 改的都是**同一批卡片的外观** —— 先定样式、再摆布局，本就是一件事的两步。
     *
     * 顺序：样式在前（上面），布局在后（下面）。
     */
    /**
     * 「桌面卡片」页（画板 `s08-cards.png`）：**两栏固定版式**。
     *
     * 左栏（541 宽）= 预览 + 卡片透明度 + 卡片圆角 + 卡片颜色 + 「恢复跟随主题颜色」；
     * 右栏（841 宽）= 每张卡一行的宽度档位 / 显示开关 + 卡片库 + 「恢复默认布局」。
     *
     * 以前是**一整条竖排**：预览 → 透明度 → 颜色 → 恢复 → 圆角 → 卡片宽度 …
     * 想同时看「预览」和「某张卡的档位」得来回滚，而画板是并排的。
     * 现在按画板分栏，两栏各自成列（[twoColumns]），互不影响。
     */
    private fun pageCards() {
        twoColumns(CARD_STYLE_COL_W) { left, right ->
            inColumn(left) { cardStyleBody() }
            inColumn(right) { cardsBody() }
        }
    }

    /**
     * 右栏：桌面卡片的尺寸档位 / 显隐 + 卡片库 + 恢复默认。
     *
     * 画板顺序：`桌面卡片` → 车况 / 音乐卡（纯开关两行）→ 6 张底部卡（档位 + 显示）
     * → `卡片库` → `恢复默认布局`。
     *
     * 车况卡与音乐卡封面各只有一个开关，没有宽度档位（车况卡是右侧固定卡、
     * 音乐卡封面是绘制开关），所以它们排在最前面、跟底部卡片行分开。
     */
    private fun cardsBody() {
        val store = com.cardesk.launcher.core.CardLayout.PrefsStore(prefs)
        // 第179轮：胎压卡已从桌面下线（CardLayout.REMOVED），设置页也不再列它。
        val layout = com.cardesk.launcher.core.CardLayout.active(
            com.cardesk.launcher.core.CardLayout.normalize(
                store.load() ?: com.cardesk.launcher.core.CardLayout.DEFAULT,
            ),
        )

        section("桌面卡片")

        // ① 车况卡（右侧固定卡，车门 / 车窗 / 引擎盖 / 后备箱俯视车模）。
        // 它**不在底部卡片行里**，所以只有「显示」一个开关，没有宽度档位。
        switchRow("车况 · 显示这张卡", prefs.carStatusCardVisible, height = CARD_SLOT_ROW_H) { on ->
            val from = prefs.carStatusCardVisible
            prefs.carStatusCardVisible = on
            logSetting("scene_car_status_card_visible", "车况卡", from, on)
        }
        switchRow("车况 · 小尺寸样式", prefs.carStatusCardCompact, height = CARD_SLOT_ROW_H) { on ->
            val from = prefs.carStatusCardCompact
            prefs.carStatusCardCompact = on
            logSetting("scene_car_status_card_compact", "车况卡小尺寸", from, on)
            onCardLayoutChanged?.invoke()
        }

        // ①b 导航行程卡（高德引导信息：转向 / 剩余里程 / 到达时间 / 红绿灯）。
        // 它画在场景页左上，只有导航时才出现，所以没有宽度档位、也不进卡片库。
        switchRow("导航行程卡 · 显示", prefs.navGuideCardVisible, height = CARD_SLOT_ROW_H) { on ->
            val from = prefs.navGuideCardVisible
            prefs.navGuideCardVisible = on
            logSetting("scene_nav_guide_card_visible", "导航行程卡", from, on)
            onCardLayoutChanged?.invoke()
        }

        // ② 音乐卡封面开关。它和「点封面图」是**同一个键**
        // （`prefs.navCoverBackdropEnabled`）—— 设置页是发现入口，状态只有一份。
        switchRow("音乐卡 · 封面作背景", prefs.navCoverBackdropEnabled, height = CARD_SLOT_ROW_H) { on ->
            val from = prefs.navCoverBackdropEnabled
            prefs.navCoverBackdropEnabled = on
            logSetting("nav_cover_backdrop_enabled", "音乐卡封面背景", from, on)
        }

        // ③ 底部卡片行：一张卡一行（宽度档位 + 显示开关），与画板右列一一对应。
        val sizeLabels = com.cardesk.launcher.core.CardLayout.Size.entries.map { it.label }
        for (slot in layout) {
            val title = com.cardesk.launcher.core.CardLayout.title(slot.id)
            cardSlotRow(
                title = title,
                sizeLabels = sizeLabels,
                sizeLabel = slot.size.label,
                visible = slot.visible,
                onSize = { label ->
                    val size = com.cardesk.launcher.core.CardLayout.Size.entries.first { it.label == label }
                    val next = com.cardesk.launcher.core.CardLayout.withSize(layout, slot.id, size)
                    store.save(next)
                    onCardLayoutChanged?.invoke()
                    select(selectedKey)
                },
                onVisible = { on ->
                    val next = com.cardesk.launcher.core.CardLayout.withVisible(layout, slot.id, on)
                    if (next != layout) {
                        store.save(next)
                        onCardLayoutChanged?.invoke()
                    }
                    // 显隐会影响「卡片库」里有没有它 —— 重建这一页。
                    select(selectedKey)
                },
            )
        }

        // 卡片库：**只列没上桌的卡**（画板口径：显示=关的卡才在这里）。
        // 已显示的卡不会重复出现在这里 —— `hidden = layout.filter { !it.visible }`
        // 就是这条规则的唯一实现，别改成遍历全量再用 visible 判断。
        val hidden = layout.filter { !it.visible }
        if (hidden.isNotEmpty()) {
            section("卡片库")
            // 画板把「添加…」做成两颗**并排的窄按钮**（不是整行大按钮）。
            val libRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
            for (slot in hidden) {
                val btn = makeButton(
                    "添加「${com.cardesk.launcher.core.CardLayout.title(slot.id)}」卡",
                    primary = false,
                    danger = false,
                    full = false,
                )
                btn.setOnClickListener {
                    val next = com.cardesk.launcher.core.CardLayout.withVisible(layout, slot.id, true)
                    store.save(next)
                    onCardLayoutChanged?.invoke()
                    select(selectedKey)
                }
                libRow.addView(btn, LinearLayout.LayoutParams(-2, CARD_LIB_BTN_H).also {
                    it.topMargin = 8
                    // 按钮**必须**有下外边距：SettingsDropdownTest 的
                    // 「每一页的按钮底下都有间距」递归检查每个按钮的 bottomMargin。
                    it.bottomMargin = 12
                    if (libRow.childCount > 0) it.leftMargin = BUTTON_GAP
                })
            }
            hostCol.addView(libRow, LinearLayout.LayoutParams(-1, -2))
            // 画板这一行说明不是白名单文案（[note] 会被 SettingsCopyTest 数进去），走 noteRaw。
            noteRaw("卡片库仅列出未上桌（显示=关）的卡片；快捷应用、车门车窗默认收起。")
        }
        actionButton("配置快捷应用卡…", full = true) {
            Logx.event(LogTags.SETTING, "打开桌面快捷应用配置")
            onShowSceneQuickApps?.invoke()
        }
        // 2.0.18：「所有应用」抽屉（快捷应用卡右上角那个九宫格按钮的同一个东西）。
        // 放在这里是因为用户找「所有应用」时先想到的是「桌面卡片」。
        actionButton("打开所有应用（管理显示的系统应用）", full = true) {
            Logx.event(LogTags.SETTING, "打开所有应用抽屉（设置入口）")
            onOpenAllApps?.invoke()
        }
        actionButton("配置快捷车控卡…", full = true) {
            Logx.event(LogTags.SETTING, "打开桌面快捷车控配置")
            onShowSceneQuickControls?.invoke()
        }
        actionButton("恢复默认布局", full = true) {
            store.save(com.cardesk.launcher.core.CardLayout.DEFAULT)
            prefs.carStatusCardPosX = -1f
            prefs.carStatusCardPosY = -1f
            prefs.carStatusInBottomRow = false
            prefs.carStatusBottomIndex = -1
            prefs.cardFreePositions = emptyMap()
            onCardLayoutChanged?.invoke()
            select(selectedKey)
        }
    }

    /**
     * 画板 s08 右列的一行：标题 + 宽度档位胶囊 + 「显示」+ 开关。
     *
     * 和 [chipRow] / [switchRow] 都不同：这一行右边同时有**两组**控件
     * （互斥的档位 + 布尔开关），所以单独拼一个 `FrameLayout` 行。
     */
    private fun cardSlotRow(
        title: String,
        sizeLabels: List<String>,
        sizeLabel: String,
        visible: Boolean,
        onSize: (String) -> Unit,
        onVisible: (Boolean) -> Unit,
    ) {
        val holder = FrameLayout(context)
        holder.addView(
            rowTitleText(title, ROW_TITLE, pal.text, bold = true),
            FrameLayout.LayoutParams(-2, -1, Gravity.START or Gravity.CENTER_VERTICAL),
        )
        val right = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
        }
        right.addView(
            buildSegment(sizeLabels, sizeLabels.indexOf(sizeLabel), compact = true) { index ->
                onSize(sizeLabels[index])
            },
            LinearLayout.LayoutParams(-2, -2),
        )
        right.addView(
            stext("显示", ROW_SUB, pal.textDim),
            LinearLayout.LayoutParams(-2, -2).also { it.leftMargin = 16 },
        )
        val toggle = BoardSwitch(context)
        toggle.tint = pal.accent
        toggle.checked = visible
        toggle.setOnClickListener {
            toggle.toggle()
            Motion.bump(toggle)
            onVisible(toggle.checked)
        }
        right.addView(toggle, LinearLayout.LayoutParams(-2, -2).also { it.leftMargin = 12 })
        holder.addView(
            right,
            FrameLayout.LayoutParams(-2, -1, Gravity.END or Gravity.CENTER_VERTICAL),
        )
        hostCol.addView(holder, LinearLayout.LayoutParams(-1, CARD_SLOT_ROW_H))
        hairline()
    }

    /**
     * 左栏：卡片风格（预览 + 透明度 + 圆角 + 颜色 + 恢复主题色）。
     *
     * 顺序对齐画板 `s08-cards.png` 左列：**预览 → 透明度 → 圆角 → 颜色 → 恢复**。
     * 以前是「透明度 → 颜色 → 恢复 → 圆角」，圆角被挤到最底下；
     * 画板把两个滑杆挨在一起（都是「形状」参数），颜色与恢复在下面。
     *
     * ⚠️ 顺序不能随意动：`CardStyleSettingsTest` 用索引取滑块 ——
     * `bars[0]` 必须是透明度、`bars[1]` 必须是圆角，且整页只能有 2 个 SeekBar。
     */
    private fun cardStyleBody() {
        section("预览")
        val preview = CardStylePreviewView(context)
        hostCol.addView(preview, LinearLayout.LayoutParams(-1, 260).also { it.topMargin = 10 })

        /** 把当前偏好算成生效的配色 + 圆角：刷新预览，并通知桌面全局生效。 */
        fun push() {
            val effective = com.cardesk.launcher.core.CardStyle.apply(
                basePal,
                prefs.cardColor,
                prefs.cardOpacity,
                prefs.cardRadius,
            )
            preview.palette = effective
            preview.radius = com.cardesk.launcher.core.CardStyle.clampRadius(prefs.cardRadius).toFloat()
            preview.wallpaperIndex = prefs.wallpaper
            preview.refresh()
            onCardStyleChange?.invoke()
        }
        push()

        sliderRow(
            "卡片透明度",
            prefs.cardOpacity,
            com.cardesk.launcher.core.CardStyle.MIN_OPACITY,
            com.cardesk.launcher.core.CardStyle.MAX_OPACITY,
            "%",
            5,
        ) { v ->
            val from = prefs.cardOpacity
            prefs.cardOpacity = v
            logSetting("card_opacity", "卡片透明度", from, v)
            push()
        }

        sliderRow(
            "卡片圆角",
            prefs.cardRadius,
            com.cardesk.launcher.core.CardStyle.MIN_RADIUS,
            com.cardesk.launcher.core.CardStyle.MAX_RADIUS,
            " px",
            2,
        ) { v ->
            val from = prefs.cardRadius
            prefs.cardRadius = v
            logSetting("card_radius", "卡片圆角", from, v)
            push()
        }

        pickerRow("卡片颜色", cardColorLabel()) { onShowCardColor?.invoke() }
        actionButton("恢复跟随主题颜色", full = true) {
            val from = prefs.cardColor
            prefs.cardColor = 0
            logSetting("card_color", "卡片颜色", from, 0)
            push()
        }
    }
    /** 卡片颜色的当前取值文案。 */
    private fun cardColorLabel(): String {
        val c = prefs.cardColor
        return if (c == 0) "跟随主题" else String.format("#%06X", c and 0xFFFFFF)
    }

    /**
     * 地图卡（原名「双画中画」）。
     *
     * 第335轮按用户要求删除内嵌地图这条路径 —— 现在只用悬浮：地图应用把自己的悬浮窗
     * 按卡片矩形贴上来，Z 序在桌面之上。设置页不再有「显示方式」下拉、也不锁应用，
     * 只留「地图应用」选择器：高德 / 百度 / 其他已装地图都能选。
     */
    private fun pageDualPip() {
        section("地图卡")
        // 第337轮：显示方式补一行只读状态（内嵌已删，固定悬浮）—— 以前这行下拉被删后
        // 整页只剩说明文字，用户以为「地图卡显示」坏了。
        kvRow("显示方式", "悬浮地图", true)
        note("地图应用把自己的悬浮窗按卡片矩形贴上来，浮在桌面之上；不需要 ADB。点卡片空白处会拉起地图应用并立刻回桌面。")
        note("地图应用不限于高德：百度地图、车机版、悬浮版……已装的地图都能在下面选。")
        note("认 showmap 悬浮协议、能贴到卡片上的：高德系、百度车机导航悬浮版（20.13.2，com.baidu.naviauto）、百度 CarLife 车机版（设置里打开「悬浮(配合桌面使用)」并给「显示悬浮窗」权限）；普通手机百度地图没有这套桥。")
        // 这一行只是「地图应用」本身，点开是已装应用列表，高德 / 百度 / 其他地图都能选。
        pickerRow("地图应用", pipPickerValue(prefs.pipApp)) {
            // 排障场景：地图应用选不了 / 选错 —— 记下打开了选择器
            Logx.event(LogTags.SETTING, "打开地图应用选择器", "current" to prefs.pipApp, "mode" to "float")
            (onShowMapAppPicker ?: { onShowPipPicker?.invoke(false) })()
        }
    }

    /**
     * 仪表遮罩（第328轮）—— 参考车友 LeapTool2 的仪表遮盖罩。
     * 在仪表屏最右侧 720×720 贴一张渐变遮罩图，日夜各选一张。
     */
    private fun pageInstrumentMask() {
        section("仪表遮罩")
        note("在仪表屏右侧 720×720 贴一张渐变遮罩图，盖住投到仪表应用的硬边、做平滑过渡。")
        note("参考车友 LeapTool2 的遮盖罩方案；需要悬浮窗权限，且仪表屏已连上。")

        switchRow(
            label = "启用仪表遮罩",
            initial = prefs.instrumentMaskEnabled,
            subtitle = "关掉后遮罩立刻收起，服务也会停",
        ) { on ->
            prefs.instrumentMaskEnabled = on
            logSetting("desk_instrument_mask", "仪表遮罩", !on, on)
            com.cardesk.launcher.cluster.InstrumentMaskService.let { svc ->
                if (on) svc.start(context) else svc.stop(context)
            }
            onApply?.invoke()
        }

        note("只在下面这些应用处于前台时显示遮罩；一个都不选 = 只要有应用投到仪表就显示。")
        val apps = prefs.instrumentMaskApps.split(',').map { it.trim() }.filter { it.isNotEmpty() }
        val appsValue = if (apps.isEmpty()) {
            "全部应用"
        } else {
            apps.joinToString("、") { pkg -> appLabelShort(pkg) }
        }
        pickerRow("指定应用", appsValue) {
            Logx.event(LogTags.SETTING, "打开仪表遮罩应用选择器", "current" to prefs.instrumentMaskApps)
            onShowInstrumentMaskApps?.invoke()
        }

        note("日间 / 夜间各选一张 PNG（建议 720×720、带透明通道）。APP 不内置图片，选好后保存在桌面 App 里，重启仍生效。")
        val dayLabel = prefs.instrumentMaskDayLabel
        val nightLabel = prefs.instrumentMaskNightLabel
        pickerRow(
            "日间 PNG",
            if (dayLabel.isBlank()) "点这里选择 PNG" else "已选：$dayLabel",
        ) {
            Logx.event(LogTags.SETTING, "打开日间遮罩 PNG 选择器", "current" to dayLabel)
            onPickInstrumentMaskDay?.invoke()
        }
        pickerRow(
            "夜间 PNG",
            if (nightLabel.isBlank()) "点这里选择 PNG" else "已选：$nightLabel",
        ) {
            Logx.event(LogTags.SETTING, "打开夜间遮罩 PNG 选择器", "current" to nightLabel)
            onPickInstrumentMaskNight?.invoke()
        }
        if (dayLabel.isNotBlank() || nightLabel.isNotBlank()) {
            pickerRow("清除已选 PNG", "日间 + 夜间一起清掉") {
                onClearInstrumentMaskPng?.invoke()
                select(selectedKey)
            }
        }

        // 目标屏：默认跟随歌词投射那块屏（-1）；要单独指定就在这里选。
        val dm = context.getSystemService(Context.DISPLAY_SERVICE) as? android.hardware.display.DisplayManager
        val displays = dm?.getDisplays()?.filter { it.displayId > 0 } .orEmpty()
        val displayOptions = listOf("跟随歌词投射") + displays.map { "${it.name} (ID ${it.displayId})" }
        val currentIdx = if (prefs.instrumentMaskDisplayId < 0) {
            0
        } else {
            displays.indexOfFirst { it.displayId == prefs.instrumentMaskDisplayId }.let { if (it >= 0) it + 1 else 0 }
        }
        dropdownRow(
            label = "目标屏",
            options = displayOptions,
            selectedIndex = currentIdx,
        ) { idx ->
            val picked = if (idx == 0) -1 else displays.getOrNull(idx - 1)?.displayId ?: -1
            val from = prefs.instrumentMaskDisplayId
            prefs.instrumentMaskDisplayId = picked
            logSetting("desk_instrument_mask_display", "仪表遮罩目标屏", from, picked)
            onApply?.invoke()
            select(selectedKey)
        }

        // 悬浮窗权限入口（跟「弹窗与浮层」页那一项同一套动作）。
        if (!runCatching {
                android.provider.Settings.canDrawOverlays(context)
            }.getOrDefault(false)) {
            note("⚠ 还没给悬浮窗权限，遮罩贴不出来。点下面去开启。")
            pickerRow("开启悬浮窗权限", "去设置") { ensureGlobalDockPermission() }
        }
    }

    private fun appLabelShort(pkg: String): String = runCatching {
        val pm = context.packageManager
        val app = pm.getApplicationInfo(pkg, 0)
        pm.getApplicationLabel(app).toString()
    }.getOrDefault(pkg)

    /** 车机上装了百度 CarLife 没有（设置页选它之前先确认，免得选了之后卡片空着）。 */
    private fun carLifeInstalled(): Boolean = installedPkg(MapTargets.CARLIFE_PKG)

    private fun installedPkg(pkg: String): Boolean =
        runCatching { context.packageManager.getPackageInfo(pkg, 0) }.isSuccess

    /**
     * 画中画选择器右侧的当前值
     * 显示**应用名**，没设置时显示「未设置」。
     */
    private fun pipPickerValue(pkg: String): String =
        if (pkg.isBlank()) "未设置" else (appLabelOf(pkg) ?: pkg)

    /**
     * Dock 快捷应用（第五十四轮）。
     *
     * Dock 最右边是一段快捷应用槽位（默认 3 个），这里进配置面板挑应用；
     * 也可以直接**长按 Dock 上的某个槽位**进同一个面板。
     */
    private fun quickAppsBody() {
        section("Dock 快捷应用")
        val assigned = prefs.dockQuickApps.filter { it.isNotEmpty() }
        // 画板 s11 只有「0 / 2 个」这一种写法。
        // 以前空集时把**值**写成「未配置」，于是行上并排出现「已配置 | 未配置」——
        // 两个状态互相矛盾（验收报告点名的 s11 问题之一）。现在永远给「N / M 个」。
        kvRow(
            "已配置",
            "${assigned.size} / ${com.cardesk.launcher.core.DockQuickApps.SLOTS} 个",
            assigned.isNotEmpty(),
        )
        actionButton("配置 Dock 快捷应用…", primary = true, full = true) {
            Logx.event(
                LogTags.SETTING,
                "打开 Dock 快捷应用配置",
                "current" to prefs.dockQuickApps.joinToString(","),
            )
            onShowDockQuickApps?.invoke()
        }
    }


    /** 自动热点（case "hotspot"）。 */
    private fun pageHotspot() {
        val statusBox = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }

        fun renderStatus() {
            statusBox.removeAllViews()
            val prevHost = columnHost
            columnHost = statusBox
            try {
                val apState = com.cardesk.launcher.core.HotspotController.getApState(context)
                val active = com.cardesk.launcher.core.HotspotController.isActiveState(apState)
                val ssid = com.cardesk.launcher.core.HotspotController.readSsid(context)
                val stateText = buildString {
                    append(com.cardesk.launcher.core.HotspotController.stateLabel(apState))
                    if (!ssid.isNullOrEmpty()) append(" · ").append(ssid)
                }
                kvRow("当前热点状态", stateText, ok = active)
                val lastResult = prefs.stringValue(com.cardesk.launcher.core.HotspotController.KEY_AUTO_LAST_RESULT, "")
                kvRow(
                    "最近自动执行",
                    if (lastResult.isEmpty()) "尚未执行" else lastResult,
                    ok = lastResult.contains("已开启"),
                )
            } finally {
                columnHost = prevHost
            }
        }

        switchRow("自动热点", ScheduledTasks.isHotspotAutoEnabled(prefs)) {
            val from = ScheduledTasks.isHotspotAutoEnabled(prefs)
            ScheduledTasks.setHotspotAutoEnabled(prefs, it)
            logSetting(ScheduledTasks.KEY_HOTSPOT_AUTO, "自动热点", from, it)
        }
        section("当前状态")
        hostCol.addView(statusBox, LinearLayout.LayoutParams(-1, -2))
        renderStatus()
        section("手动控制")
        chipRow("立即操作", listOf("开启热点", "关闭热点"), -1) { idx ->
            val enable = idx == 0
            com.cardesk.launcher.core.HotspotController.setEnabledAsync(context, enable, "设置页手动操作") { res ->
                Toast.makeText(context, res.message, Toast.LENGTH_SHORT).show()
                renderStatus()
            }
        }
    }

    /**
     * ADB 调试页（第五十五轮）。
     *
     * 原来这一页只有一个「自动 ADB」开关（写 `adb_enabled` 一个键）。
     * 这一轮把「领克 05 调试工具 2.0」逆出来的**完整无线 ADB 链路**整合进来
     *
     * - **状态**：身份 / 开发者选项 / USB 调试 / 开发者页面 / ADB 服务 /
     *   无线端口 / 本机 5555 / 本机 IPv4 / 恢复记录 / 前置检查；
     * - **自动开关**：开机自动开调试开关、开机自动开无线端口；
     * - **操作**：开启 USB 调试 / 开启无线 ADB(5555) / 关闭无线并恢复端口 /
     *   恢复 USB 接口 / 恢复调试开关 / **恢复全部设置** / 打开原生开发者选项；
     * - **诊断**：属性清单 + USB 功能 + SELinux 上下文 + 崩溃日志，可复制。
     *
     * 「恢复全部设置」是**安全出口**：无线 ADB 开着的时候同网段任何设备都能连上车机，
     * 所以它必须显眼、好找，而且失败要如实报。
     */
    private fun pageAdb() {
        val runtime = com.cardesk.launcher.core.AdbBridge.AdbRuntime
        val controller = runtime.controller(context)
        var state = runtime.state(context)
        var support = runtime.support(context)

        // 状态行绑定：操作完成后**原地刷新**取值，不重建页面（免得滚动位置被重置）。
        val bindings = ArrayList<Pair<TextView, () -> Pair<String, Boolean>>>()

        fun live(label: String, provider: () -> Pair<String, Boolean>) {
            val (value, ok) = provider()
            bindings += kvRow(label, value, ok) to provider
        }

        fun refreshState() {
            state = runtime.state(context)
            support = runtime.support(context)
            for ((view, provider) in bindings) {
                val (value, ok) = provider()
                view.text = value
                view.setTextColor(if (ok) pal.ok else pal.textDim)
            }
        }

        // 画板 s20 是**两栏**：左「当前状态 / 自动开关」，右「操作 / 诊断」。
        // 单列排下来的实测后果（终验 B-1）：「操作」标题落到 y=984，
        // 第一个按钮被面板底裁得只剩 2px —— 首屏一个可点的按钮都没有。
        twoColumns(ADB_LEFT_W, ADB_COL_GAP) { left, right ->
            inColumn(left) {
        section("当前状态")
        live("身份") {
            val identity = "uid ${state.uid}" + if (state.platformSigned) " · 平台签名" else " · 非平台签名"
            identity to (state.uid == 1000)
        }
        live("开发者选项") { AdbDiagnostics.settingLabel(state.devSetting) to (state.devSetting == "1") }
        live("USB 调试") { AdbDiagnostics.settingLabel(state.adbSetting) to (state.adbSetting == "1") }
        live("开发者页面") {
            AdbDiagnostics.componentLabel(state.componentState) to state.componentEnabled
        }
        live("ADB 服务") {
            (if (state.adbdService.isEmpty()) "<空>" else state.adbdService) to (state.adbdService == "running")
        }
        live("无线端口") {
            (if (state.wirelessPort.isEmpty()) "未配置" else state.wirelessPort) to
                (state.wirelessPort == AdbDebug.WIRELESS_PORT)
        }
        live("本机 5555") { (if (state.portOpen) "接受连接" else "未接受连接") to state.portOpen }
        live("静默 ADB") {
            val lk = com.cardesk.launcher.vehicle.leap.LeapLink
            val same = lk.connected() && lk.detail.contains("已连接")
            (if (lk.connected()) "已连接（uid ${lk.shellUid}）" else lk.detail) to same
        }
        live("本机 IPv4") { state.localIp to true }
        live("恢复记录") {
            state.restoreSummary to (state.hasDebugSnapshot || state.hasUsbSnapshot || state.hasPortSnapshot)
        }
        live("前置检查") { support.reason to support.ok }

        section("自动开关")
        switchRow("自动 ADB", prefs.adbAuto) {
            val from = prefs.adbAuto
            prefs.adbAuto = it
            logSetting("adb_boot_auto", "自动 ADB", from, it)
            if (it) {
                // 立刻生效一次（开机自启由 BootReceiver 负责）
                runAdbAction("自动 ADB") { controller.enableDebug() }
            }
        }
        switchRow("无线 ADB 自启", prefs.adbWirelessAuto) {
            val from = prefs.adbWirelessAuto
            prefs.adbWirelessAuto = it
            logSetting("adb_wireless_boot_auto", "无线 ADB 自启", from, it)
            if (it) {
                runAdbAction("无线 ADB 自启") { controller.enableWirelessSession() }
            }
        }
            }
            inColumn(right) {

        section("操作")
        // 第320轮：静默 ADB 一次授权（只在首次需要时弹「允许 USB 调试」）。
        // 授权成功后公钥写进 /data/misc/adb/adb_keys，以后开机自动静默连接，不再弹窗。
        actionButton("连接并授权（仅首次弹框）", primary = true, full = true) {
            val main = android.os.Handler(android.os.Looper.getMainLooper())
            Toast.makeText(context, "正在连接静默 ADB…", Toast.LENGTH_SHORT).show()
            com.cardesk.launcher.vehicle.leap.LeapLink.authorizeOnce(
                context,
                onProgress = { msg ->
                    main.post { Toast.makeText(context, msg, Toast.LENGTH_SHORT).show() }
                },
            ) { ok, msg ->
                main.post {
                    Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
                    refreshState()
                }
            }
        }
        actionButton("开启 USB 调试", primary = true, full = true) {
            runAdbAction("开启 USB 调试") { controller.enableUsbSession() }
        }
        actionButton("开启无线 ADB（5555）", primary = true, full = true) {
            runAdbAction("开启无线 ADB") { controller.enableWirelessSession() }
        }
        // 2.0.25：车控「点了没反应」的另一个根因是普通 App 写不了 Settings.Global。
        // 这里借已经连上的 shell 给**自己**补一次 WRITE_SECURE_SETTINGS / READ_LOGS，
        // 补上之后车控走直连，不再依赖 ADB 每次都在线（锁车后 adbd 会断）。
        actionButton("补授权（写设置 / 读日志）", primary = true, full = true) {
            Toast.makeText(context, "正在补授权…", Toast.LENGTH_SHORT).show()
            Thread {
                val ok = com.cardesk.launcher.vehicle.leap.LeapIo.grantNow()
                android.os.Handler(android.os.Looper.getMainLooper()).post {
                    Toast.makeText(
                        context,
                        if (ok) "已补授权，车控改走直连"
                        else "补授权失败：先在 ADB 调试页点「连接并授权」",
                        Toast.LENGTH_LONG,
                    ).show()
                }
            }.start()
        }
        actionButton("关闭无线并恢复端口", full = true) {
            runAdbAction("关闭无线并恢复端口") { controller.restoreWirelessSession() }
        }
        actionButton("恢复 USB 接口", full = true) {
            runAdbAction("恢复 USB 接口") { controller.restoreUsb() }
        }
        actionButton("恢复调试开关", full = true) {
            runAdbAction("恢复调试开关") { controller.restoreDebug() }
        }
        actionButton("恢复全部设置", danger = true, full = true) {
            runAdbAction("恢复全部设置") { controller.restoreAll() }
        }
        actionButton("打开原生开发者选项", full = true) {
            Logx.event(LogTags.SETTING, "打开原生开发者选项")
            val ok = runtime.openDevSettings(context)
            if (!ok) {
                Logx.w(LogTags.SYS, "打开原生开发者选项失败", "component" to AdbDebug.COMPONENT_ACTIVITY)
                Toast.makeText(context, "打不开原生开发者选项页", Toast.LENGTH_SHORT).show()
            }
        }

        section("诊断")
        // 画板 s20：**折叠态只有一条「展开诊断详情」**。
        // 结果文本、属性清单、刷新/复制都只在展开后出现 ——
        // 折叠着还摆一排按钮的话，这页看着像「诊断工具」，
        // 而它其实是 ADB 调试开关页；诊断只是补充信息。
        val collapsed = if (adbDiagnosticsExpanded) View.VISIBLE else View.GONE
        val resultView = stext(adbLastAction, 16f, pal.text).apply {
            setLineSpacing(8f, 1f)
            setTextIsSelectable(true)
            visibility = collapsed
        }
        hostCol.addView(resultView, LinearLayout.LayoutParams(-1, -2).also { it.topMargin = 10 })
        // 诊断详情默认**收起**：整页属性清单 + 崩溃日志有几十行，
        // 摊开会把这一页糊成一堵字墙（APK 也是默认收起、点一下才展开）。
        val diagView = stext(adbDiagnostics, 14f, pal.textDim).apply {
            setLineSpacing(6f, 1f)
            setTextIsSelectable(true)
            typeface = Typeface.MONOSPACE
            visibility = collapsed
        }
        hostCol.addView(diagView, LinearLayout.LayoutParams(-1, -2).also { it.topMargin = 12 })
        // 刷新 / 复制：跟着详情一起显隐（折叠态整组不占空间）。
        val refreshBtn = actionButton("刷新诊断", full = true) {
            adbDiagnostics = runtime.diagnostics(context)
            diagView.text = adbDiagnostics
            refreshState()
            Toast.makeText(context, "诊断已刷新", Toast.LENGTH_SHORT).show()
        }
        val copyBtn = actionButton("复制诊断", full = true) {
            val report = runtime.report(context, adbLastAction)
            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager
            if (clipboard != null) {
                clipboard.setPrimaryClip(android.content.ClipData.newPlainText("CarDesk ADB 诊断", report))
                Toast.makeText(context, "诊断已复制到剪贴板", Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(context, "拿不到剪贴板服务", Toast.LENGTH_SHORT).show()
            }
        }
        refreshBtn.visibility = collapsed
        copyBtn.visibility = collapsed
        actionButton(
            if (adbDiagnosticsExpanded) "收起诊断详情" else "展开诊断详情",
            full = true,
        ) {
            adbDiagnosticsExpanded = !adbDiagnosticsExpanded
            val v = if (adbDiagnosticsExpanded) View.VISIBLE else View.GONE
            diagView.visibility = v
            resultView.visibility = v
            refreshBtn.visibility = v
            copyBtn.visibility = v
            select(selectedKey)
        }

        // 操作完成后回调：原地刷新状态行 + 结果文本 + 诊断文本（不重建页面，滚动位置不跳）
        adbOnResult = { outcome ->
            adbLastAction = if (outcome.detail.isEmpty()) {
                outcome.title
            } else {
                "${outcome.title}\n${outcome.detail}"
            }
            adbDiagnostics = runtime.diagnostics(context)
            resultView.text = adbLastAction
            diagView.text = adbDiagnostics
            refreshState()
        }
            }
        }
    }

    /**
     * 在后台线程跑一次 ADB 操作，结束后回主线程刷新状态。
     *
     * 为什么必须放后台：写系统设置、切 USB 功能位、重启 adbd、等端口，
     * 任何一步都可能卡住几百毫秒到一秒多，堵在主线程上会让整页假死。
     */
    private fun runAdbAction(label: String, block: () -> AdbOutcome) {
        Logx.event(LogTags.SETTING, "ADB 操作", "action" to label)
        Thread {
            val outcome = runCatching(block).getOrElse {
                AdbOutcome(false, "操作未完成", AdbDiagnostics.describe(it))
            }
            com.cardesk.launcher.core.AdbBridge.AdbRuntime.logOutcome(label, outcome)
            post {
                adbOnResult?.invoke(outcome)
                Toast.makeText(context, outcome.title, Toast.LENGTH_LONG).show()
            }
        }.apply {
            name = "adb-action"
            isDaemon = true
        }.start()
    }

    /** 仪表歌词 + 桌面歌词字号 + 胎压。 */
    /**
     * 桌面歌词（case "desktoplyric"）。
     *
     * ## 为什么单独开一页（第一百三十七轮）
     *
     * 以前这些设置和仪表歌词、壁纸、胎压、车模挤在同一个页面里
     * （当时那个页面的导航名字叫「仪表歌词」，内容却大半是桌面歌词），
     * 仪表歌词的真正入口还藏在页面最底下那个「打开布局参数对话框…」按钮里 ——
     * **入口名字和内容对不上**，用户根本不知道去哪找。
     *
     * 第一百三十七轮起拆成三页，各归各位：
     * - 「桌面歌词」= 这一页（桌面**自己**屏幕上显示的歌词）；
     * - 「仪表歌词」= [pageClusterLyric]（**投到副屏**的歌词）；
     * - 「车辆信息」= [pageCarInfo]（胎压 / 车模 / 数据源）。
     */
    /**
     * 歌词设置页（均衡等宽双栏卡片布局）：
     * - 左栏：① 首页中央歌词（总开关 / 布局 / 实时预览 / 字号缩放） + ② 仪表歌词投射（总开关 / 目标屏 / 投射状态）；
     * - 右栏：③ 仪表歌词位置与布局（水平/垂直位置、行数、样式、宽度） + ④ 仪表歌词字号与样式（字号、背景透明、描边、颜色）。
     *
     * 左右两栏等宽（1:1 weight）且垂直内容量接近，消除原有「左轻右重」失衡感。
     */
    private fun pageLyric() {
        fun lyricCard(topGap: Int = 16, block: () -> Unit) {
            val card = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                background = Ui.round(pal.surfaceSoft, CARD_RADIUS, 1f, Skin.GLASS_STROKE)
                setPadding(20, 16, 20, 16)
            }
            hostCol.addView(card, LinearLayout.LayoutParams(-1, -2).also {
                it.topMargin = topGap
            })
            inColumn(card) { block() }
        }

        fun lyricCardHeader(title: String, tagText: String? = null) {
            val header = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            header.addView(
                stext(title, 18f, pal.text, bold = true),
                LinearLayout.LayoutParams(-2, -2),
            )
            if (!tagText.isNullOrEmpty()) {
                header.addView(
                    stext(tagText, 12f, pal.textDim).apply {
                        setPadding(10, 2, 10, 2)
                        background = Ui.round(pal.surfaceStrong, com.cardesk.launcher.core.Shape.PILL)
                    },
                    LinearLayout.LayoutParams(-2, -2).also { it.leftMargin = 10 },
                )
            }
            hostCol.addView(header, LinearLayout.LayoutParams(-1, -2).also {
                it.bottomMargin = 8
            })
        }

        fun lyricBtn(label: String, onClick: () -> Unit): TextView =
            stext(label, 15f, pal.text, bold = true).apply {
                gravity = Gravity.CENTER
                setPadding(14, 0, 14, 0)
                tag = ACTION_BUTTON_MARK
                background = Ui.round(pal.surfaceStrong, BUTTON_RADIUS, 1f, Skin.GLASS_STROKE)
                Motion.press(this)
                setOnClickListener { onClick() }
            }

        fun lyricButtonRow(vararg buttons: TextView, topGap: Int = 10) {
            if (buttons.isEmpty()) return
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            buttons.forEachIndexed { idx, btn ->
                row.addView(btn, LinearLayout.LayoutParams(0, 48, 1f).also {
                    it.bottomMargin = 6
                    if (idx > 0) it.leftMargin = 10
                })
            }
            hostCol.addView(row, LinearLayout.LayoutParams(-1, -2).also {
                it.topMargin = topGap
            })
        }

        val wrap = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.TOP
        }
        val left = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        val right = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        wrap.addView(left, LinearLayout.LayoutParams(0, -2, 1f))
        wrap.addView(right, LinearLayout.LayoutParams(0, -2, 1f).also { it.leftMargin = LYRIC_COL_GAP })
        body.addView(wrap, LinearLayout.LayoutParams(-1, -2))

        // ------------------------------------------------------------ 左栏：首页中央歌词 + 仪表歌词投射
        inColumn(left) {
            // ① 首页中央歌词
            lyricCard(topGap = 0) {
                lyricCardHeader("首页中央歌词", "桌面大字")
                val layoutOptions = com.cardesk.launcher.core.media.LyricLayout.values().toList()
                var preview: com.cardesk.launcher.ui.widget.LyricScalePreviewView? = null
                lateinit var hintView: TextView
                lateinit var positionNoteView: TextView

                switchRow("显示首页大字歌词", prefs.sceneLyricEnabled) { on ->
                    val from = prefs.sceneLyricEnabled
                    prefs.sceneLyricEnabled = on
                    logSetting("scene_lyric_enabled", "显示首页大字歌词", from, on)
                    preview?.alpha = if (on) 1f else 0.35f
                    onSceneLyricChanged?.invoke()
                }

                chipRow(
                    "歌词布局",
                    layoutOptions.map { it.label },
                    layoutOptions.indexOfFirst { it.key == prefs.sceneLyricLayout }.coerceAtLeast(0),
                ) { idx ->
                    val from = prefs.sceneLyricLayout
                    val to = layoutOptions[idx].key
                    prefs.sceneLyricLayout = to
                    logSettingDebug("scene_lyric_layout", "首页中央歌词布局", from, to)
                    preview?.let { p ->
                        p.layout = layoutOptions[idx]
                        p.lyricLines = lyricPreviewLines?.invoke(layoutOptions[idx])
                            ?: com.cardesk.launcher.ui.widget.LyricScalePreviewView.defaultLines(layoutOptions[idx])
                    }
                    hintView.text = layoutOptions[idx].hint
                    positionNoteView.text = layoutOptions[idx].positionHint
                    onSceneLyricChanged?.invoke()
                }
                hintView = note(layoutOptions.firstOrNull { it.key == prefs.sceneLyricLayout }?.hint ?: "")

                val curLayout = com.cardesk.launcher.core.media.LyricLayout.fromKey(prefs.sceneLyricLayout)
                preview = com.cardesk.launcher.ui.widget.LyricScalePreviewView(context).apply {
                    layout = curLayout
                    scale = prefs.sceneLyricScalePct / 100f
                    lineGapScale = prefs.sceneLyricLineGapPct / 100f
                    alpha = if (prefs.sceneLyricEnabled) 1f else 0.35f
                    lyricLines = lyricPreviewLines?.invoke(curLayout)
                        ?: com.cardesk.launcher.ui.widget.LyricScalePreviewView.defaultLines(curLayout)
                }
                hostCol.addView(preview, LinearLayout.LayoutParams(-1, LYRIC_PREVIEW_H).also { it.topMargin = 10 })

                sliderRow("字号缩放", prefs.sceneLyricScalePct, 70, 140, "%", step = 5) { v ->
                    val from = prefs.sceneLyricScalePct
                    prefs.sceneLyricScalePct = v
                    logSettingDebug("scene_lyric_scale_pct", "首页中央歌词字号", from, v)
                    preview?.scale = v / 100f
                    onSceneLyricChanged?.invoke()
                }
                sliderRow("行间距", prefs.sceneLyricLineGapPct, 50, 200, "%", step = 10) { v ->
                    val from = prefs.sceneLyricLineGapPct
                    prefs.sceneLyricLineGapPct = v
                    logSettingDebug("scene_lyric_line_gap_pct", "首页中央歌词行间距", from, v)
                    preview?.lineGapScale = v / 100f
                    onSceneLyricChanged?.invoke()
                }
                // 第138轮：位置调整（水平 / 垂直偏移，设计 px）。
                //
                // 为什么用**设计像素**而不是百分比：歌词的位置是「相对整块留白」的，
                // 用户想挪的是「往左 60 个像素」这种绝对量；而且整层会按
                // `Design.scaleFor` 等比缩放，设计像素在不同分辨率上比例一致。
                sliderRow(
                    "水平位置",
                    prefs.sceneLyricOffsetX,
                    -300,
                    300,
                    "px",
                    step = 10,
                    format = { v -> if (v > 0) "右 $v" else if (v < 0) "左 ${-v}" else "居中" },
                ) { v ->
                    val from = prefs.sceneLyricOffsetX
                    prefs.sceneLyricOffsetX = v
                    logSettingDebug("scene_lyric_offset_x", "首页中央歌词水平位置", from, v)
                    onSceneLyricChanged?.invoke()
                }
                sliderRow(
                    "垂直位置",
                    prefs.sceneLyricOffsetY,
                    -300,
                    300,
                    "px",
                    step = 10,
                    format = { v -> if (v > 0) "下 $v" else if (v < 0) "上 ${-v}" else "原位" },
                ) { v ->
                    val from = prefs.sceneLyricOffsetY
                    prefs.sceneLyricOffsetY = v
                    logSettingDebug("scene_lyric_offset_y", "首页中央歌词垂直位置", from, v)
                    onSceneLyricChanged?.invoke()
                }
                // 复位：滑杆拖久了容易跑偏，给一个一键回到设计原位的出口。
                chipRow("位置复位", listOf("回到原位"), 0) { _ ->
                    val fromX = prefs.sceneLyricOffsetX
                    val fromY = prefs.sceneLyricOffsetY
                    prefs.sceneLyricOffsetX = 0
                    prefs.sceneLyricOffsetY = 0
                    logSettingDebug("scene_lyric_offset_x", "首页中央歌词水平位置", fromX, 0)
                    logSettingDebug("scene_lyric_offset_y", "首页中央歌词垂直位置", fromY, 0)
                    onSceneLyricChanged?.invoke()
                    // 第138轮：重建本页，让两个滑杆的读数与滑块回到 0。
                    refreshLyricPage()
                }
                // BUG-20261205-01：歌词时间偏移微调，适配不同蓝牙/车机音频通路延迟。
                sliderRow(
                    "歌词时间微调",
                    prefs.lyricTimeOffsetMs,
                    -3000,
                    3000,
                    "ms",
                    step = 100,
                    format = { v ->
                        when {
                            v > 0 -> "提前 ${v}ms"
                            v < 0 -> "延后 ${-v}ms"
                            else -> "原速"
                        }
                    },
                ) { v ->
                    val from = prefs.lyricTimeOffsetMs
                    prefs.lyricTimeOffsetMs = v
                    com.cardesk.launcher.core.media.MusicController.get().setLyricTimeOffsetMs(v)
                    logSettingDebug("lyric_time_offset_ms", "歌词时间微调", from, v)
                }
                positionNoteView = note(
                    layoutOptions.firstOrNull { it.key == prefs.sceneLyricLayout }?.positionHint ?: "",
                )
            }

            // ② 仪表歌词投射（开关 + 目标屏 + 实时状态）
            lyricCard(topGap = 16) {
                lyricCardHeader("仪表歌词投射", "副屏 Overlay")
                switchRow("仪表 Overlay 歌词", prefs.clusterOverlayEnabled) {
                    val from = prefs.clusterOverlayEnabled
                    prefs.clusterOverlayEnabled = it
                    logSetting("desk_cluster_overlay", "仪表 Overlay 歌词", from, it)
                    ClusterLyricsService.apply(context)
                    refreshClusterStatus()
                    if (it && ClusterLyricsService.displays(context).isEmpty()) {
                        Toast.makeText(
                            context,
                            "这台车机没有向应用暴露副屏，歌词无处可投",
                            Toast.LENGTH_LONG,
                        ).show()
                    }
                }
                note("投射到哪块屏：")
                val list = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
                hostCol.addView(list, LinearLayout.LayoutParams(-1, -2).also { it.topMargin = 8 })
                clusterDisplayList = list
                rebuildClusterDisplayList()

                note("当前投射状态：")
                val statusText = stext("", 20f, pal.textDim)
                hostCol.addView(statusText, LinearLayout.LayoutParams(-1, -2).also { it.topMargin = 6 })
                clusterStatusText = statusText

                lyricButtonRow(
                    lyricBtn("刷新屏幕列表") {
                        rebuildClusterDisplayList()
                        refreshClusterStatus()
                    },
                    lyricBtn("刷新状态") { refreshClusterStatus() },
                    topGap = 12,
                )
            }
        }

        // ------------------------------------------------------------ 右栏：仪表歌词位置布局 + 字号颜色样式
        inColumn(right) {
            // ③ 仪表歌词位置与布局
            lyricCard(topGap = 0) {
                lyricCardHeader("仪表歌词位置与布局", "坐标与形态")
                sliderRow("水平位置", prefs.overlayXPct, 0, 100, "%") {
                    val from = prefs.overlayXPct
                    prefs.overlayXPct = it
                    logSettingDebug("desk_overlay_x", "水平位置", from, it)
                    liveClusterRefresh()
                }
                sliderRow("垂直位置", prefs.overlayYPct, 0, 100, "%") {
                    val from = prefs.overlayYPct
                    prefs.overlayYPct = it
                    logSettingDebug("desk_overlay_y", "垂直位置", from, it)
                    liveClusterRefresh()
                }
                sliderRow("显示行数", prefs.clusterRows, 1, 3, " 行") {
                    val from = prefs.clusterRows
                    prefs.clusterRows = it
                    logSettingDebug("desk_cluster_rows", "显示行数", from, it)
                    liveClusterRefresh()
                }
                chipRow(
                    "面板样式",
                    com.cardesk.launcher.cluster.ClusterLyricStyles.OPTIONS.map { it.first },
                    com.cardesk.launcher.cluster.ClusterLyricStyles.indexOf(prefs.clusterStyle),
                ) { index ->
                    val from = prefs.clusterStyle
                    val to = com.cardesk.launcher.cluster.ClusterLyricStyles.OPTIONS[index].second
                    prefs.clusterStyle = to
                    logSetting("desk_cluster_style", "面板样式", from, to)
                    liveClusterRefresh()
                }
                sliderRow("模块宽度", prefs.overlayWidthPct, 10, 100, "%") {
                    val from = prefs.overlayWidthPct
                    prefs.overlayWidthPct = it
                    logSettingDebug("desk_overlay_w", "模块宽度", from, it)
                    liveClusterRefresh()
                }
            }

            // ④ 仪表歌词字号与样式
            lyricCard(topGap = 16) {
                lyricCardHeader("仪表歌词字号与样式", "外观与配色")
                sliderRow("主歌词字号", prefs.overlayMainSp, 12, 72, " px") {
                    val from = prefs.overlayMainSp
                    prefs.overlayMainSp = it
                    logSettingDebug("desk_overlay_main_sp", "主歌词字号", from, it)
                    liveClusterRefresh()
                }
                sliderRow("副歌词字号", prefs.overlaySubSp, 8, 48, " px") {
                    val from = prefs.overlaySubSp
                    prefs.overlaySubSp = it
                    logSettingDebug("desk_overlay_sub_sp", "副歌词字号", from, it)
                    liveClusterRefresh()
                }
                sliderRow("仪表背景透明度", prefs.overlayBgAlpha, 0, 100, "%") {
                    val from = prefs.overlayBgAlpha
                    prefs.overlayBgAlpha = it
                    logSettingDebug("desk_overlay_bg_alpha", "仪表背景透明度", from, it)
                    liveClusterRefresh()
                }
                switchRow("文字描边", prefs.clusterHalo) { next ->
                    val from = prefs.clusterHalo
                    prefs.clusterHalo = next
                    logSetting("desk_cluster_halo", "文字描边", from, next)
                    liveClusterRefresh()
                }
                pickerRow("主歌词颜色", clusterLyricColorLabel(0)) { onShowClusterLyricColor?.invoke(0) }
                pickerRow("副歌词颜色", clusterLyricColorLabel(1)) { onShowClusterLyricColor?.invoke(1) }
                lyricButtonRow(
                    lyricBtn("恢复跟随日夜") {
                        val fromMain = prefs.clusterLyricMainColor
                        val fromSub = prefs.clusterLyricSubColor
                        prefs.clusterLyricMainColor = 0
                        prefs.clusterLyricSubColor = 0
                        logSetting("desk_cluster_lyric_main_color", "主歌词颜色", fromMain, 0)
                        logSetting("desk_cluster_lyric_sub_color", "副歌词颜色", fromSub, 0)
                        liveClusterRefresh()
                        select("lyric")
                    },
                    topGap = 12,
                )
            }
        }

        // 首次进入歌词页时立刻显示当前投射状态，不再空白等待点「刷新状态」。
        refreshClusterStatus()
    }

    /**
     * 重建「投射目标」的屏幕列表（第一百三十七轮）。
     *
     * 列表项就是这台车机**真正暴露给应用**的屏 ——
     * 不是「车机物理上有几块屏」，而是「Android 侧能看到几块」。
     * 这个差别很关键：仪表常常由独立 SoC / 总线驱动，
     * 对系统而言它压根不是一块 `Display`，那就**画不上去**。
     */
    private fun rebuildClusterDisplayList() {
        val list = clusterDisplayList ?: return
        list.removeAllViews()
        val rows = ClusterLyricsService.displays(context)
        if (rows.isEmpty()) {
            list.addView(
                stext(
                    "这台车机没有向应用暴露副屏。\n" +
                        "如果仪表由独立 SoC / 总线驱动，第三方窗口画不上去 —— 这不是设置问题。",
                    20f,
                    pal.textFaint,
                ),
                LinearLayout.LayoutParams(-1, -2),
            )
            return
        }
        rows.forEach { r ->
            val selected = r.id == prefs.clusterDisplayId ||
                (
                    prefs.clusterDisplayId <= 0 && r.name.isNotEmpty() &&
                        r.name.equals(prefs.clusterDisplayName, ignoreCase = true)
                    )
            val line = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                isClickable = true
                // 按压反馈：整行可选，用「行」的缩放幅度。
                Motion.press(this, MotionSpec.PRESS_SCALE_ROW)
            }
            line.addView(
                stext(
                    (if (selected) "● " else "○ ") + r.label,
                    24f,
                    // 选中态用强调色（不是 accentInk —— 那是压在强调色**底**上的字色，
                    // 这里行底是透明的，用它会变成深底深字）。
                    if (selected) pal.accent else pal.text,
                    bold = selected,
                ),
                LinearLayout.LayoutParams(0, -2, 1f),
            )
            if (r.presentation) {
                line.addView(
                    stext("副屏", 20f, pal.textFaint),
                    LinearLayout.LayoutParams(-2, -2).also { it.rightMargin = 18 },
                )
            }
            line.setOnClickListener {
                val from = prefs.clusterDisplayId
                prefs.clusterDisplayId = r.id
                prefs.clusterDisplayName = r.name
                logSetting("desk_cluster_display_id", "投射目标屏", from, r.id)
                // 选完就生效：不用等「应用」。
                ClusterLyricsService.refresh(context)
                rebuildClusterDisplayList()
                refreshClusterStatus()
            }
            list.addView(line, LinearLayout.LayoutParams(-1, 72))
        }
    }

    /** 就地刷新（不改窗口连接）。 */
    private fun liveClusterRefresh() {
        ClusterLyricsService.refresh(context)
        refreshClusterStatus()
    }

    /** 刷新「投射状态」那段文字。 */
    private fun refreshClusterStatus() {
        val tv = clusterStatusText ?: return
        val status = ClusterLyricsService.status(context)
        val report = status["report"] as? String ?: "未启用"
        val target = status["displayName"] as? String ?: ""
        val track = status["track"] as? String ?: ""
        val artist = status["artist"] as? String ?: ""
        val lines = status["lyricLines"] as? Int ?: 0
        tv.text = buildString {
            append("状态：").append(report)
            append('\n')
            append("目标屏：").append(if (target.isEmpty()) "未选择" else target)
            append('\n')
            append("曲目：").append(if (track.isEmpty()) "—" else "$track / $artist")
            append('\n')
            append("歌词：").append(if (lines > 0) "$lines 行" else "无")
        }
    }

    /**
     * 歌词颜色那一行的取值文案（第一百三十七轮）。
     *
     * 没挑过颜色（`0`）时显示「跟随日夜 · #xxxxxx」——
     * 把**当前这套日夜会用的实际色值**一起写出来。
     * 光写「跟随日夜」四个字，用户点进去之前不知道到底会是什么颜色；
     * 而这一页要解决的正是「日间看不清」，色值透明比「跟随」两个字有用得多。
     */
    private fun clusterLyricColorLabel(slot: Int): String {
        val c = if (slot == 0) prefs.clusterLyricMainColor else prefs.clusterLyricSubColor
        if (c != 0) return String.format("#%06X", c and 0xFFFFFF)
        // 用**投射服务同一个解析器**算当前是白天还是晚上 ——
        // 否则这里显示的色值和实际投到仪表上的可能对不上（第一百三十七轮）。
        val night = com.cardesk.launcher.core.NightResolver.resolve(prefs, context)
        val effective = if (slot == 0) ClusterLyricColors.main(night) else ClusterLyricColors.sub(night)
        return "跟随日夜 · " + String.format("#%06X", effective and 0xFFFFFF)
    }

    /**
     * 取色器选完颜色后刷新「歌词颜色」两行的标签（第一百三十七轮）。
     *
     * 取色器是**另一个弹层**（桌面那边开的），选完回到设置页时
     * 这两行的标签还是旧的色值，得主动刷一遍。
     */
    fun refreshClusterLyricColorLabels() {
        select("clusterlyric")
    }

    /**
     * 车辆信息（case "carinfo"）。
     *
     * ## 为什么从「仪表歌词」页里搬出来
     *
     * 胎压数字字号、车模编号、车辆数据源这三项**都不是歌词**，
     * 它们管的是桌面上那块车况卡片（第134~136轮做的车门提醒 / 续航分级配色
     * 也都落在同一块卡片上）。它们混在「仪表歌词」页里，
     * 是这一页名字与内容对不上的根源之一 —— 搬到这里归位。
     */
    /**
     * 「零跑账号」页 —— 云端电量 / 油量的登录入口。
     *
     * 整条链路来自「车机工具箱」那套，唯一改动是砍掉了极验滑块兜底（零跑登录只有
     * 手机号 + 短信验证码，服务端回 risk_type 时只给文字提示）：
     *
     * ```
     * LoginDialog（手机号 + 短信验证码 / 退出确认）
     *   → LmSession（凭证，SharedPreferences `leap-session`）
     *   → EnergyCloud（前台每 30 秒轮询，后台停）
     *   → ShellStatusBar 的电量组 / 油量组
     * ```
     *
     * 这一页只负责**摆状态 + 给入口**：表单、验证码倒计时、退出确认
     * 全在 `LoginDialog` 里，不在这里重复实现一遍。
     *
     * 为什么要有「刷新本页状态」：登录是异步的（首次还要初始化设备指纹，
     * 可能十几秒），而这一页是静态构建的视图，登录完成后不会自己变。
     * 与其加一堆状态监听去猜什么时候重绘，不如给一个明确的手动重建入口。
     */
    private fun pageLeapAccount() {
        // 原版 Ui 按 1920×1080 设计像素排版，先让它按当前屏幕算一次缩放系数。
        // 幂等 —— 重复调用只是重算同一个值，不会叠加。
        runCatching { com.cardesk.launcher.energy.Ui.init(context) }

        val session = runCatching {
            com.cardesk.launcher.energy.LmSession.load(context)
        }.getOrNull()
        val logged = session?.isLoggedIn() == true
        val phone = session?.maskedPhone() ?: ""
        val vin = session?.vin ?: ""
        val carType = session?.carType ?: ""
        val snap = com.cardesk.launcher.energy.EnergyCloud.last()

        section(if (logged) "已登录零跑账号" else "尚未登录")

        if (!logged) {
            note(
                "状态栏的电量与油量目前读车机本地信号。登录后改读零跑官方云端，" +
                    "数值与手机 App 一致 —— 本地通道读不到油量，只有云端有这一项。"
            )
        } else {
            note("电量与油量从零跑服务器读取，前台每 30 秒同步一次，退到后台即停。")
            kvRow("账号", phone.ifEmpty { "—" }, phone.isNotEmpty())
            kvRow("车辆", vin.ifEmpty { "未同步" }, vin.isNotEmpty())
            if (carType.isNotEmpty()) kvRow("车型", carType, true)
            val whenText = if (snap.ts > 0) {
                java.text.SimpleDateFormat("M月d日 HH:mm:ss", java.util.Locale.CHINA)
                    .format(java.util.Date(snap.ts)) + if (snap.stale) "（旧值）" else ""
            } else {
                "—"
            }
            kvRow("上次同步", whenText, snap.ts > 0 && !snap.stale)
        }

        // 云端读数：登录到底有没有生效，看这块最直接
        if (logged) {
            section("云端读数")
            val noteText = snap.note ?: ""
            if (snap.hasData) {
                if (snap.soc >= 0) kvRow("电量", "${snap.soc}%", true)
                if (snap.fuel >= 0) kvRow("油量", "${snap.fuel}%", true)
                if (snap.rangeEv >= 0) kvRow("纯电续航", "${snap.rangeEv} km", true)
                if (snap.fuelKm >= 0) kvRow("燃油续航", "${snap.fuelKm} km", true)
                if (noteText.isNotEmpty()) kvRow("提示", noteText, false)
            } else {
                kvRow("结果", noteText.ifEmpty { "等待首次同步" }, false)
            }
        }

        actionButton(
            if (logged) "账号信息 / 退出登录" else "登录零跑账号",
            primary = true,
            full = true,
        ) {
            val act = activityOf(context)
            if (act == null) {
                Toast.makeText(context, "需要在桌面界面里操作", Toast.LENGTH_SHORT).show()
            } else {
                // LoginDialog 自己判断：未登录出表单，已登录出账号面板
                runCatching { com.cardesk.launcher.energy.LoginDialog.show(act) }
                    .onFailure {
                        Toast.makeText(context, "打开登录窗口失败：" + it.message, Toast.LENGTH_LONG).show()
                    }
            }
        }

        if (logged) {
            actionButton("立即刷新", full = true) {
                com.cardesk.launcher.energy.EnergyCloud.refreshNow()
                Toast.makeText(context, "正在从服务器拉取…", Toast.LENGTH_SHORT).show()
            }
        }

        actionButton("刷新本页状态", full = true) { select("leapaccount") }

        note("登录成功后回到这一页点「刷新本页状态」，账号与读数就会显示出来。")
    }

    /**
     * 从任意 Context 里找出宿主 Activity。
     *
     * `AlertDialog` 必须有 Activity 的窗口 token，用 applicationContext 构造会抛
     * `BadTokenException`。设置层拿到的 `context` 正常就是 MainActivity，
     * 这里沿 `ContextWrapper.baseContext` 往上兜一层，顺便挡住自引用的死循环。
     */
    private fun activityOf(ctx: Context): Activity? {
        var c: Context? = ctx
        var guard = 0
        while (c != null && guard++ < 8) {
            if (c is Activity) return c
            c = (c as? android.content.ContextWrapper)?.baseContext
        }
        return null
    }

    private fun pageCarInfo() {
        // ------------------------------------------------------------------
        // 车控与车辆数据（一次性授权）
        // ------------------------------------------------------------------
        // 这两件事在这台车机上都要「系统级」权限：
        //   写车控（温度/风量/座椅…）= WRITE_SECURE_SETTINGS
        //   读车辆数据（电量/车速/胎压…）= READ_LOGS
        // 两者都带 development 标记，可以 pm grant 授给普通应用 ——
        // 授一次就永久有效，之后**完全不需要 ADB**，也就不会再弹 USB 授权框。
        section("权限自查与启动检查")
        val permSnap = com.cardesk.launcher.core.perm.PermissionCenter.lastSnapshot
        val permSummary = if (permSnap.isEmpty()) {
            "点下方按钮立即检查并一键授权（车控/存储/悬浮窗/定位/通知/无障碍）"
        } else {
            com.cardesk.launcher.core.perm.PermCatalog.summary(permSnap) +
                "  上次检查：" + java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US).format(permSnap.let { java.util.Date(com.cardesk.launcher.core.perm.PermissionCenter.lastCheckedAtMs) })
        }
        val permOk = permSnap.isNotEmpty() &&
            !com.cardesk.launcher.core.perm.PermCatalog.shouldPromptStartupDialog(permSnap)
        kvRow("权限总览", permSummary, permOk)
        switchRow(
            "启动时自动检查并提示缺失权限",
            com.cardesk.launcher.core.perm.PermissionCenter.isAutoCheckEnabled(context),
        ) { enabled ->
            com.cardesk.launcher.core.perm.PermissionCenter.setAutoCheckEnabled(context, enabled)
        }
        kvRow("检查策略", "缺必需弹授权面板，缺推荐仅轻提示（不再强行切去系统通知设置页）", true)
        actionButton("权限自查与一键授权", primary = true, full = true) {
            com.cardesk.launcher.MainActivity.openPermissionCenter()
        }

        section("车控与车辆数据（一次授权）")
        val missing = com.cardesk.launcher.vehicle.leap.PermGrant.missing(context)
        if (missing.isEmpty()) {
            note("已授权：车控写入与车辆数据都走直连，不再需要 ADB。")
        } else {
            note("还差「" + missing.joinToString("、") + "」。点下面授一次，以后开机不会再弹 USB 授权。")
            // 2026-12-11：这里必须说实话 —— 没授到权限 ≠ 车控不能用。
            // 没授权时写 `strCar*` 会借已连的静默 ADB shell 代劳，一样能生效。
            if (com.cardesk.launcher.vehicle.leap.LeapLink.connected()) {
                note("注意：静默 ADB 已连接，写车控设置现在由 shell 代劳 —— 车控是可用的，授权只是让它不依赖 ADB。")
            }
            actionButton("一次性授权", primary = true, full = true) {
                Toast.makeText(context, "正在授权并补权限（首次会在车机弹一次「允许 USB 调试」）…", Toast.LENGTH_LONG).show()
                com.cardesk.launcher.vehicle.leap.PermGrant.grantAsync(
                    context,
                    onProgress = { msg ->
                        post { Toast.makeText(context, msg, Toast.LENGTH_SHORT).show() }
                    },
                ) { ok, msg ->
                    post {
                        Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
                        if (ok) {
                            // 授权成功后按新通道重新连一次车控，不用等下次开机
                            runCatching { com.cardesk.launcher.vehicle.leap.LeapIo.refreshChannelLocks() }
                            select("carinfo")
                        }
                    }
                }
            }
            note(
                "授权过程只走一次：静默 ADB 未连接时会先弹一次「允许 USB 调试」（勾「始终允许」），" +
                    "之后执行 pm grant 并回读确认；公钥写进 adb_keys 后以后开机静默自连、不再弹框。"
            )
        }
        note(com.cardesk.launcher.vehicle.leap.LeapIo.statusLine())

        // ------------------------------------------------------------------
        // 车辆数据（实时）—— **诊断用**，不是设置项
        // ------------------------------------------------------------------
        // 2.0.33：用户实车反馈「续航与电量百分比一直是 --」。这两项是低频事件
        // （只在变化时推一次），400 行的常规窗口根本等不到；改法是深挖大窗口。
        // 但「到底是没有字段还是没解析到」必须能一眼看出来，所以这里把
        // 当前快照和「深挖一次」的结果摆出来 —— 走 [kvRow] / [noteRaw]，
        // 它们是**原始数据**不是说明文案（不打 NOTE_MARK）。
        section("车辆数据（实时）")
        val carState = com.cardesk.launcher.vehicle.leap.LeapmotorGateway.lastState
        val socShown = carState.socPercent ?: carState.socUds
        kvRow("续航", carState.rangeKm?.let { "$it km" } ?: "未读到", carState.rangeKm != null)
        kvRow("电量", socShown?.let { "$it%" } ?: "未读到", socShown != null)
        kvRow("油量（增程）", carState.fuelPercent?.let { "$it%" } ?: "未读到", carState.fuelPercent != null)
        kvRow("车速", carState.speedKmh?.let { "${it.toInt()} km/h" } ?: "未读到", carState.speedKmh != null)
        val deepShown = com.cardesk.launcher.vehicle.leap.LeapIo.lastDeepScan
        if (deepShown.isNotEmpty()) noteRaw(deepShown)
        actionButton("深挖一次车辆信号", full = true) {
            Toast.makeText(context, "正在抓取…", Toast.LENGTH_SHORT).show()
            runCatching {
                Thread({
                    runCatching { com.cardesk.launcher.vehicle.leap.LeapIo.deepScanSummary() }
                    post { runCatching { select("carinfo") } }
                }, "deep-scan").apply { isDaemon = true }.start()
            }
        }

        section("胎压")
        // 第155轮：这个滑杆**接上实现**了 —— `prefs.deskTpmsValueSp` 现在真的
        // 喂给第一页胎压卡的渲染（`ScenePage.drawTireCard` → `scenePage.tpmsValueSp`），
        // 拖动时桌面上的胎压数字会实时变大变小。
        //
        // 之前它是写进偏好就没人读（第154轮审计标成「暂不可用」）。
        sliderRow("胎压数字字号", prefs.deskTpmsValueSp, 10, 48, " px") {
            val from = prefs.deskTpmsValueSp
            prefs.deskTpmsValueSp = it
            logSettingDebug("desk_tpms_value_sp", "胎压数字字号", from, it)
        }
    }

    /** Dock 状态栏（case "dock"）+ 增强导航栏 / 槽位。 */
    /**
     * Dock 与导航栏（第149轮：把「Dock 快捷应用」并进来）。
     *
     * ## 为什么合并
     *
     * 「Dock 快捷应用」讲的是 Dock 上的**槽位里放什么**，
     * 「Dock 状态栏」讲的是 Dock **本身怎么显示** —— 同一块区域的两种设置。
     *
     * 快捷应用只有 4 项（已配置 / 说明 / 一个按钮），单开一页太浪费。
     */
    /**
     * 「Dock 与导航栏」页（画板 `s11-dock.png`）：**两栏**。
     *
     * 左栏（570 宽）是「原车 Dock / 状态栏」那几个开关 + Dock 圆角 + 状态栏生效应用；
     * 右栏（800 宽）是「全局 Dock / 增强导航栏 / 下移 Dock / 导航栏样式 / 槽位 /
     * Dock 快捷应用」。画板这样分，是因为左右两栏是**两套东西**：
     * 左边调「挡住原车的东西」，右边调「CarDesk 自己的 Dock 怎么长」。
     *
     * 以前是**一整条竖排**（快捷应用在最上面，然后一路往下），
     * 一屏只看得见前四个开关，「全局 Dock / 槽位 / 快捷应用」全在折叠线以下。
     *
     * ⚠️ 已知代价：`SettingsDropdownTest.按钮底边到下一项要真的有空隙_不是零距离`
     * 断言「配置 Dock 快捷应用…」是 `body` 的**直接子 view**、且下一个兄弟是
     * 「沉浸系统导航栏」那一行 —— 那是**单列**版式才成立的写法。
     * 分栏后按钮落在右栏容器里，这条断言会抛 `NoSuchElementException`。
     * 版式按画板优先（验收口径），测试需要同步改成「按视图树递归找 + 取兄弟的行位置」。
     */
    /**
     * 滑动与手势（第三百二十六轮）。
     *
     * 只放**用户真的会调**的三个开关；其它手势（三指 / 右缘）保持原样，列出来备查。
     */
    private fun pageGesture() {
        section("单指")
        switchRow("单指左滑 → 内嵌地图音乐页", prefs.gestureSwipeToMap) { on ->
            val from = prefs.gestureSwipeToMap
            prefs.gestureSwipeToMap = on
            logSetting("gesture_single_to_map", "单指左滑进地图页", from, on)
        }
        note("首页从右往左划直接进地图音乐页；在地图画面从左往右划回首页（右栏音乐卡不接管）。Dock 区、首页音乐卡（它自己横滑切歌）都不参与。")

        // ---------------------------------------------------------------- 下滑快捷面板（第 277 轮）
        //
        // 设计稿 v2 §5.3 的兜底入口，**必须**有：手势一旦被别的窗口抢走
        // （全局 Dock、第三方手势 App、车机自己的边缘区），下滑弹不出面板，
        // 用户就再也没有任何地方能把这个功能关掉 —— 所以开关放在「滑动与手势」页。
        //
        // 「恢复默认」也要放这里：面板的四组内容（车控 / 胶囊 / 信息 / 滑杆）
        // 现在只有 P0 的默认值，改坏了（CSV 解析虽然全走回落）也要有一条干净的退路。
        switchRow("单指下滑 → 快捷车控面板", quickPanelStore.enabled) { on ->
            val from = quickPanelStore.enabled
            quickPanelStore.enabled = on
            logSetting(QuickPanelStore.KEY_ENABLED, "下滑快捷面板", from, on)
            // 关掉就要立刻撤掉已经挂着的那个面板，不然它还会留在屏幕上。
            onQuickPanelChanged?.invoke()
        }
        note(
            if (quickPanelStore.enabled) {
                "首页状态栏下方单指下滑约 60px 弹出：4×2 车控 / 屏幕亮度 + 媒体音量两张滑杆 / 6 个快捷胶囊 / 车辆信息。" +
                    "长按右侧车模可换成自己的图片（PNG / JPG，8MB 内）。返回键、点面板外、再下滑一次都能收起。"
            } else {
                "已关闭：首页单指下滑不再弹面板。"
            },
        )

        // 两张滑杆的实际可控程度是**探出来的**，不是写死的：
        // 平台签名下亮度可写 `Settings.System`，普通包可能只读；音量正常可写但可能被功放接管。
        // 用户在这里看不到滑杆时会以为坏了，所以把探测结果直接写出来。
        section("滑杆可控性")
        val brightnessState = com.cardesk.launcher.core.display.BrightnessControl(context).capability()
        val volumeState = com.cardesk.launcher.core.media.VolumeControl(context).capability()
        kvRow(
            "屏幕亮度",
            when (brightnessState) {
                com.cardesk.launcher.core.display.BrightnessControl.Capability.OK -> "可调"
                com.cardesk.launcher.core.display.BrightnessControl.Capability.READONLY -> "只读（点滑杆跳系统显示设置）"
                com.cardesk.launcher.core.display.BrightnessControl.Capability.MISSING -> "本机读不到"
            },
            ok = brightnessState == com.cardesk.launcher.core.display.BrightnessControl.Capability.OK,
        )
        kvRow(
            "媒体音量",
            when (volumeState) {
                com.cardesk.launcher.core.media.VolumeControl.Capability.OK -> "可调"
                com.cardesk.launcher.core.media.VolumeControl.Capability.READONLY -> "只读（点滑杆跳系统声音设置）"
                com.cardesk.launcher.core.media.VolumeControl.Capability.MISSING -> "本机读不到"
            },
            ok = volumeState == com.cardesk.launcher.core.media.VolumeControl.Capability.OK,
        )

        section("桌面设置入口")
        switchRow("长按壁纸空白 / 单击中间分隔条 → 弹设置按钮", prefs.quickSettingsEntry) { on ->
            val from = prefs.quickSettingsEntry
            prefs.quickSettingsEntry = on
            logSetting("quick_settings_entry", "快捷设置入口", from, on)
        }
        note(
            // 第三百五十四轮：状态栏左上角的设置齿轮去掉了，这里就是**唯一**入口，
            // 所以不再要求「用原车的状态栏与 Dock」。
            if (prefs.quickSettingsEntry) {
                "首页壁纸空白处长按 0.55 秒弹「桌面设置」；地图页单击地图与音乐之间的分隔条，弹「桌面设置 / 全屏地图」。按钮 8 秒后自动收起。"
            } else {
                "已关闭：桌面不再监听这两个手势（状态栏左上角已无设置按钮，关掉后只能从系统应用列表进桌面设置）。"
            },
        )

        section("双指")
        switchRow("双指左右滑 → 切换壁纸", prefs.gestureTwoFingerWallpaper) { on ->
            val from = prefs.gestureTwoFingerWallpaper
            prefs.gestureTwoFingerWallpaper = on
            logSetting("gesture_two_finger_wallpaper", "双指横滑换壁纸", from, on)
        }
        note(
            if (prefs.gestureTwoFingerWallpaper) {
                "顺序：默认日夜壁纸 → 9 张预设 → 自定义壁纸（导入过才进循环），首尾环绕。"
            } else {
                "已关闭：双指横滑恢复为「翻页」。"
            },
        )

        section("其它保留手势")
        kvRow("三指横滑", "翻页（首页 / 地图页）", ok = true)
        kvRow("右缘竖滑", "屏幕最右 120px 上下滑翻页", ok = true)
        kvRow("Dock 媒体卡横滑", "切歌", ok = true)
        note("这三条是桌面原有手势，不随本页开关变化。")

        // ------------------------------------------------------------------
        // 侧边手势（车友「多鱼桌面」那套，2026-12 移植）
        //
        // 挂在桌面自己的无障碍服务上：无障碍一开就能用，不用再单独要悬浮窗权限；
        // 无障碍关掉时窗口跟着撤，不会留下点不动的空壳。
        // ------------------------------------------------------------------

        section("侧边手势")
        switchRow("左侧边缘划入手势", prefs.edgeGestureOn) { on ->
            val from = prefs.edgeGestureOn
            prefs.edgeGestureOn = on
            logSetting("edge_gesture_on", "侧边手势", from, on)
            applyOverlaysSoon()
        }
        note(
            if (!com.cardesk.launcher.core.a11y.LeapA11y.enabled(context)) {
                "需要先开启「CarDesk」无障碍服务。"
            } else if (prefs.edgeGestureOn) {
                "只占用屏幕左侧边缘（跨应用生效，需先开无障碍）：左侧竖滑或向里划一小段 = 返回，划一大段（约四分之一屏）= 回主页；上滑最近任务、长按分屏。右侧边缘不受影响。"
            } else {
                "关闭时不拦截屏幕边缘的任何触摸。"
            },
        )
    }

    /**
     * 悬浮球 / 侧边手势开关变更 → 让无障碍服务重建浮层。
     *
     * 用 200ms 防抖：滑杆拖一次会连发几十个 onChange，每个都重建视图会明显掉帧。
     * 无障碍没开时只提示一次，不反复弹。
     */
    private fun applyOverlaysSoon() {
        overlayRefreshHandler.removeCallbacks(overlayRefreshTick)
        overlayRefreshHandler.postDelayed(overlayRefreshTick, 200L)
    }

    private val overlayRefreshHandler = android.os.Handler(android.os.Looper.getMainLooper())

    private val overlayRefreshTick = Runnable {
        val ok = com.cardesk.launcher.core.a11y.LeapA11y.refreshOverlays()
        if (!ok && prefs.edgeGestureOn) {
            Toast.makeText(
                context,
                "无障碍服务未连接：请到系统设置里开启「CarDesk」无障碍",
                Toast.LENGTH_LONG,
            ).show()
        }
    }

    private fun pageDock() {
        // 左右等宽卡片分区：左栏管「底部 Dock 栏」，右栏管「顶部状态栏」，层次清晰且高度均衡。
        twoColumns(690) { left, right ->
            inColumn(left) { dockLeftColumn() }
            inColumn(right) { dockRightColumn() }
        }
    }

    private fun dockCard(topGap: Int = 16, block: () -> Unit) {
        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = Ui.round(pal.surfaceSoft, CARD_RADIUS, 1f, Skin.GLASS_STROKE)
            setPadding(20, 16, 20, 16)
        }
        hostCol.addView(card, LinearLayout.LayoutParams(-1, -2).also {
            it.topMargin = topGap
        })
        inColumn(card) { block() }
    }

    private fun dockCardHeader(title: String, tagText: String? = null) {
        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        header.addView(
            stext(title, 18f, pal.text, bold = true),
            LinearLayout.LayoutParams(-2, -2),
        )
        if (!tagText.isNullOrEmpty()) {
            header.addView(
                stext(tagText, 12f, pal.textDim).apply {
                    setPadding(10, 2, 10, 2)
                    background = Ui.round(pal.surfaceStrong, com.cardesk.launcher.core.Shape.PILL)
                },
                LinearLayout.LayoutParams(-2, -2).also { it.leftMargin = 10 },
            )
        }
        hostCol.addView(header, LinearLayout.LayoutParams(-1, -2).also { it.bottomMargin = 8 })
    }

    /** 左栏：底部 Dock 外观、按钮自定义与原车接管。 */
    private fun dockLeftColumn() {
        // ① Dock 外观与按钮（高频调节放最上面）
        dockCard(topGap = 0) {
            dockCardHeader("Dock 外观与按钮", "样式 · 圆角 · 顺序")
            chipRow(
                "Dock 样式",
                listOf("经典玻璃", "通透极简"),
                if (prefs.dockStyle == com.cardesk.launcher.core.Prefs.DOCK_STYLE_MINIMAL) 1 else 0,
            ) { idx ->
                val from = prefs.dockStyle
                val to = if (idx == 1) {
                    com.cardesk.launcher.core.Prefs.DOCK_STYLE_MINIMAL
                } else {
                    com.cardesk.launcher.core.Prefs.DOCK_STYLE_CLASSIC
                }
                prefs.dockStyle = to
                com.cardesk.launcher.ui.shell.DockBarView.refreshAll(context)
                com.cardesk.launcher.core.dock.GlobalDockService.refreshVisibility()
                logSetting(com.cardesk.launcher.core.Prefs.KEY_DOCK_STYLE, "Dock 样式", from, to)
            }
            sliderRow("Dock 圆角", prefs.dockCornerRadius, 0, 52, " px") {
                val from = prefs.dockCornerRadius
                prefs.dockCornerRadius = it
                com.cardesk.launcher.ui.shell.DockBarView.refreshAll(context)
                logSettingDebug("dock_corner_radius", "Dock 圆角", from, it)
            }
            sliderRow(
                "Dock 透明度",
                prefs.dockOpacity,
                com.cardesk.launcher.core.CardStyle.MIN_OPACITY,
                com.cardesk.launcher.core.CardStyle.MAX_OPACITY,
                "%",
                5,
            ) { v ->
                val from = prefs.dockOpacity
                prefs.dockOpacity = v
                logSetting("dock_opacity", "Dock 透明度", from, v)
                onDockStyleChange?.invoke() ?: run {
                    com.cardesk.launcher.ui.shell.DockBarView.invalidateAll()
                    com.cardesk.launcher.ui.shell.NavSlotBarView.invalidateAll()
                }
            }
            quickAppsBody()
            actionButton("调整 Dock 按钮顺序…", full = true) {
                Logx.event(LogTags.SETTING, "进入 Dock 拖动排序模式")
                onReorderDock?.invoke()
            }
        }

        // ② 全局 Dock 与原车接管
        dockCard(topGap = 16) {
            dockCardHeader("全局 Dock 与原车接管", "跨应用显示 · 隐藏原车栏")
            // 第三百二十六轮：一键「用原车状态栏 + 原车 Dock」。
            // 这一项置顶，因为它和下面几个开关是**互斥**的两种形态：
            // 开着它就等于「我们的栏全撤、原车的栏全回来」。
            switchRow("用原车的状态栏与 Dock", prefs.oemBars, "隐藏桌面自绘的顶部状态栏和底部 Dock") {
                val from = prefs.oemBars
                prefs.oemBars = it
                logSetting("desk_oem_bars", "用原车状态栏与 Dock", from, it)
                // 把全局 Dock 一起收掉 / 拉起（ensureStarted 内部读 oemBars）。
                com.cardesk.launcher.core.dock.GlobalDockService.ensureStarted(context.applicationContext)
                select("dock")
            }
            if (prefs.oemBars) {
                note("已切到原车栏：桌面状态栏与 Dock 收掉，原车状态栏 / Dock 露出来；下面的全局 Dock、隐藏原车栏开关暂停生效。")
                // 第三百二十七轮：原车状态栏是浮层，内容要让开它 —— 让多少由这里定。
                // 默认按系统实测（这台车 78px），出现「地图顶边被切」或「上面空一条」时手调。
                val measured = com.cardesk.launcher.core.OemStatusBar.measuredPx(context)
                sliderRow(
                    "原车状态栏高度",
                    prefs.oemStatusBarPx,
                    0,
                    160,
                    "",
                    1,
                    format = { if (it == 0) "自动 $measured" else "$it px" },
                ) { v ->
                    val from = prefs.oemStatusBarPx
                    if (from != v) {
                        prefs.oemStatusBarPx = v
                        logSetting("oem_status_bar_px", "原车状态栏高度", from, v)
                        onApply?.invoke()
                    }
                }
                note("地图卡片顶边被切一条 → 往大调；内容上面空出一条 → 往小调。改完回桌面看效果，不用重启。")
            } else {
                switchRow("全局 Dock 栏（其他应用也显示）", prefs.globalDockEnabled) {
                    val from = prefs.globalDockEnabled
                    prefs.globalDockEnabled = it
                    logSetting(com.cardesk.launcher.core.Prefs.KEY_GLOBAL_DOCK, "全局 Dock 栏", from, it)
                    if (it) ensureGlobalDockPermission()
                    com.cardesk.launcher.core.dock.GlobalDockService.ensureStarted(context.applicationContext)
                    select("dock")
                }
                if (prefs.globalDockEnabled && !runCatching {
                        com.cardesk.launcher.core.dock.NavInsets.applied(context)
                    }.getOrDefault(false)
                ) {
                    note("预留区未启用：其它应用底部可能被 Dock 遮挡（平台签名版会自动启用）。")
                }
                switchRow("隐藏桌面 Dock", prefs.hideHomeDock) {
                    val from = prefs.hideHomeDock
                    prefs.hideHomeDock = it
                    logSetting("home_dock_hidden", "隐藏桌面 Dock", from, it)
                    com.cardesk.launcher.core.dock.GlobalDockService.refreshVisibility()
                }
                switchRow("隐藏原车 Dock", prefs.hideDock, "按下方「Dock 栏生效应用」名单生效") {
                    val from = prefs.hideDock
                    prefs.hideDock = it
                    logSetting("dockbar_hide_dock", "隐藏原车 Dock", from, it)
                }
                switchRow("隐藏原车状态栏", prefs.hideStatus) {
                    val from = prefs.hideStatus
                    prefs.hideStatus = it
                    logSetting("dockbar_hide_status", "隐藏原车状态栏", from, it)
                }
                pickerRow("状态栏生效应用", dockAppSummary(prefs.hideStatusApps)) {
                    Logx.event(
                        LogTags.SETTING,
                        "打开状态栏生效应用选择器",
                        "current" to prefs.hideStatusApps.joinToString(","),
                    )
                    onShowStatusApps?.invoke()
                }
                // 第三百零七轮：勾选 = 该应用隐藏原车 Dock（全局 Dock 接管）；
                // 取消勾选 = 该应用显示原车 Dock 栏（全局 Dock 自动让位）。
                pickerRow("Dock 栏生效应用", dockAppSummary(prefs.hideDockApps)) {
                    Logx.event(
                        LogTags.SETTING,
                        "打开 Dock 栏生效应用选择器",
                        "current" to prefs.hideDockApps.joinToString(","),
                    )
                    onShowDockApps?.invoke()
                }
            }
        }
    }

    /** 右栏：顶部状态栏自定义显示项。 */
    private fun dockRightColumn() {
        dockCard(topGap = 0) {
            dockCardHeader("顶部状态栏显示项", "按需隐藏重复信息与图标")
            switchRow("显示时间", prefs.statusShowClock) { on ->
                val from = prefs.statusShowClock
                prefs.statusShowClock = on
                com.cardesk.launcher.ui.shell.ShellStatusBar.refreshAll(context)
                logSetting("status_show_clock", "状态栏显示时间", from, on)
            }
            switchRow("显示天气", prefs.statusShowWeather) { on ->
                val from = prefs.statusShowWeather
                prefs.statusShowWeather = on
                com.cardesk.launcher.ui.shell.ShellStatusBar.refreshAll(context)
                logSetting("status_show_weather", "状态栏显示天气", from, on)
            }
            switchRow("显示位置", prefs.statusShowLocation) { on ->
                val from = prefs.statusShowLocation
                prefs.statusShowLocation = on
                com.cardesk.launcher.ui.shell.ShellStatusBar.refreshAll(context)
                logSetting("status_show_location", "状态栏显示位置", from, on)
            }
            switchRow(
                "显示油量",
                prefs.statusShowFuel,
                "状态栏左侧、电量旁边；纯电车型没有油箱，可关闭",
            ) { on ->
                val from = prefs.statusShowFuel
                prefs.statusShowFuel = on
                com.cardesk.launcher.ui.shell.ShellStatusBar.refreshAll(context)
                logSetting("status_show_fuel", "状态栏显示油量", from, on)
            }
            switchRow("显示蓝牙图标", prefs.statusShowBluetooth) { on ->
                val from = prefs.statusShowBluetooth
                prefs.statusShowBluetooth = on
                com.cardesk.launcher.ui.shell.ShellStatusBar.refreshAll(context)
                logSetting("status_show_bluetooth", "状态栏显示蓝牙图标", from, on)
            }
            switchRow("显示 WiFi / 热点图标", prefs.statusShowWifi) { on ->
                val from = prefs.statusShowWifi
                prefs.statusShowWifi = on
                com.cardesk.launcher.ui.shell.ShellStatusBar.refreshAll(context)
                logSetting("status_show_wifi", "状态栏显示 WiFi / 热点图标", from, on)
            }
            switchRow("显示蜂窝信号图标", prefs.statusShowCellular) { on ->
                val from = prefs.statusShowCellular
                prefs.statusShowCellular = on
                com.cardesk.launcher.ui.shell.ShellStatusBar.refreshAll(context)
                logSetting("status_show_cellular", "状态栏显示蜂窝信号图标", from, on)
            }
        }
    }

    /**
     * 弹窗与浮层透明度：按实际功能与区域拆分，与桌面卡片、Dock 相互独立。
     */
    private fun pageOverlays() {
        section("车控弹窗")
        sliderRow(
            "空调弹窗透明度",
            prefs.climateOpacity,
            com.cardesk.launcher.core.CardStyle.MIN_OPACITY,
            com.cardesk.launcher.core.CardStyle.MAX_OPACITY,
            "%",
            5,
        ) { v ->
            val from = prefs.climateOpacity
            prefs.climateOpacity = v
            logSetting("climate_opacity", "空调弹窗透明度", from, v)
            onOverlayOpacityChange?.invoke()
        }

        section("桌面浮层")
        sliderRow(
            "应用抽屉透明度",
            prefs.drawerOpacity,
            com.cardesk.launcher.core.CardStyle.MIN_OPACITY,
            com.cardesk.launcher.core.CardStyle.MAX_OPACITY,
            "%",
            5,
        ) { v ->
            val from = prefs.drawerOpacity
            prefs.drawerOpacity = v
            logSetting("drawer_opacity", "应用抽屉透明度", from, v)
            onOverlayOpacityChange?.invoke()
        }
        sliderRow(
            "最近任务与悬浮窗透明度",
            prefs.floatOpacity,
            com.cardesk.launcher.core.CardStyle.MIN_OPACITY,
            com.cardesk.launcher.core.CardStyle.MAX_OPACITY,
            "%",
            5,
        ) { v ->
            val from = prefs.floatOpacity
            prefs.floatOpacity = v
            logSetting("float_opacity", "最近任务与悬浮窗透明度", from, v)
            onOverlayOpacityChange?.invoke()
        }

        section("系统弹窗")
        sliderRow(
            "设置与通用弹窗透明度",
            prefs.dialogOpacity,
            com.cardesk.launcher.core.CardStyle.MIN_OPACITY,
            com.cardesk.launcher.core.CardStyle.MAX_OPACITY,
            "%",
            5,
        ) { v ->
            val from = prefs.dialogOpacity
            prefs.dialogOpacity = v
            logSetting("dialog_opacity", "设置与通用弹窗透明度", from, v)
            refreshOpacity(com.cardesk.launcher.core.CardStyle.applySurfaceOpacity(basePal, v))
            onOverlayOpacityChange?.invoke()
        }

        actionButton("恢复全部浮层默认透明度", full = true) {
            val def = com.cardesk.launcher.core.CardStyle.DEFAULT_OPACITY
            prefs.climateOpacity = def
            prefs.drawerOpacity = def
            prefs.floatOpacity = def
            prefs.dialogOpacity = def
            logSetting("overlay_opacity_reset", "恢复全部浮层默认透明度", 0, def)
            refreshOpacity(com.cardesk.launcher.core.CardStyle.applySurfaceOpacity(basePal, def))
            onOverlayOpacityChange?.invoke()
            select("overlays")
        }
    }

    /**
     * 全局 Dock 的悬浮窗授权引导（第八十七轮）。
     *
     * ## 为什么要跳系统页而不是直接 `requestPermissions`
     *
     * `SYSTEM_ALERT_WINDOW` 不是运行时权限，没有系统弹窗，只能让用户去
     * 「显示在其他应用上层」页手动开。带 `package:` 的 Uri 能直接落到本应用
     * 那一项（`Settings.ACTION_MANAGE_OVERLAY_PERMISSION`），少让用户找两屏。
     *
     * ## 为什么授完权不用在这等
     *
     * 授权页返回时 Activity 会 `onResume`，`MainActivity.onResume` 里已经
     * 重新 `ensureStarted` + 重算 policy —— 这里只要负责把人送过去。
     *
     * 已经能接管导航栏（`NavInsets.supported()`）时不引导：那条路径不需要悬浮窗。
     */
    private fun ensureGlobalDockPermission() {
        val app = context.applicationContext
        if (runCatching { Settings.canDrawOverlays(context) }.getOrDefault(false)) return
        if (runCatching {
                com.cardesk.launcher.core.dock.NavInsets.supported(app)
            }.getOrDefault(false)
        ) {
            return
        }
        Logx.event(LogTags.SETTING, "全局 Dock 缺少悬浮窗权限，跳系统授权页")
        val intent = Intent(
            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
            Uri.parse("package:" + app.packageName),
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val opened = runCatching { context.startActivity(intent) }.isSuccess
        Toast.makeText(
            context,
            if (opened) {
                "请允许「显示在其他应用上层」，返回桌面后全局 Dock 会自动生效"
            } else {
                "请在系统设置中允许「显示在其他应用上层」"
            },
            Toast.LENGTH_LONG,
        ).show()
        Logx.i(LogTags.SETTING, "全局 Dock 授权引导结束", "opened" to opened)
    }

    /** 已选应用数（不含「一个都不隐藏」的哨兵）。 */

    /**
     * 「生效应用」摘要
     * 空集 = 全部应用；含哨兵 = 未选择应用；否则列出前两个应用名。
     */
    private fun dockAppSummary(apps: Set<String>): String {
        if (apps.isEmpty()) return "全部应用"
        if (apps.contains(OemDockPolicy.NO_APPS)) return "未选择应用"
        val all = launcherApps().map { it.first }
        if (all.isNotEmpty() && all.all { apps.contains(it) }) return "全部应用"
        val names = apps.mapNotNull { appLabelOf(it) ?: it }.take(2)
        val joined = names.joinToString("、")
        return if (apps.size <= names.size) joined else "$joined 等${apps.size}个"
    }

    private fun launcherApps(): List<Pair<String, String>> {
        val pm = context.packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        return runCatching { pm.queryIntentActivities(intent, PackageManager.MATCH_ALL) }
            .getOrElse { emptyList() }
            .mapNotNull { info ->
                val pkg = info.activityInfo?.packageName ?: return@mapNotNull null
                pkg to info.loadLabel(pm).toString()
            }
            .distinctBy { it.first }
            .sortedBy { it.second }
    }

    /**
     * 「Dock / 状态栏生效应用」面板由共享的 `AppPickerDialog` 承担
     * 标题区分 Dock / 状态栏
     * 预勾选规则同、「全选 / 清空」按钮 + 「已选择 N/M」、勾选后立即生效。
     */

    /**
     * 原厂设置目录（case "oemsettings"，第九十五轮 C4）。
     *
     * 「默认设置」只打开 Android 系统设置；这一页把**车机原厂的设置页**也列出来：
     * 驾驶模式、蓝牙、热点、显示/声音等都在 `com.ecarx.settings` 里，没有统一 action，
     * 所以用 [com.cardesk.launcher.core.SystemSettingsCatalog] 按 action/组件名实时解析。
     */
    private fun pageOemSettings() {
        com.cardesk.launcher.core.SystemSettingsCatalog.warmAsync(context)
        val catalog = com.cardesk.launcher.core.SystemSettingsCatalog.entries()
        if (catalog.isEmpty()) {
            if (com.cardesk.launcher.core.SystemSettingsCatalog.isWarmed()) {
                note("这台车机没有解析到原厂设置入口（原厂设置包可能未安装或被禁用）。")
            } else {
                note("正在扫描原厂设置入口…")
                // 后台扫描完成后重画这一页（每次扫描最多重画一次，见 warmAsync 的 TTL）
                postDelayed({
                    if (selectedKey == "oemsettings") select(selectedKey)
                }, 600L)
            }
        } else {
            section("原厂设置入口")
            for (entry in catalog) {
                oemSettingRow(entry)
            }
        }
        section("兜底入口")
        actionButton("打开 Android 系统设置", primary = true, full = true) {
            // 排障场景：原厂目录为空时至少还能进 Android 设置
            Logx.event(LogTags.SETTING, "打开 Android 系统设置（原厂设置页兜底）")
            val intents = listOf(
                Intent(Settings.ACTION_SETTINGS),
                Intent(Settings.ACTION_SETTINGS).setPackage("com.android.settings"),
            )
            for (intent in intents) {
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                try {
                    context.startActivity(intent)
                    return@actionButton
                } catch (e: Exception) {
                    Logx.w(LogTags.SETTING, "打开 Android 系统设置失败", e,"action" to intent.action)
                }
            }
            Toast.makeText(context, "打不开系统设置", Toast.LENGTH_SHORT).show()
        }
        actionButton("重新扫描原厂设置", full = true) {
            com.cardesk.launcher.core.SystemSettingsCatalog.invalidate()
            com.cardesk.launcher.core.SystemSettingsCatalog.warmAsync(context)
            Logx.event(LogTags.SETTING, "重新扫描原厂设置目录")
            select(selectedKey)
        }
    }

    /** 一行原厂设置入口：主标题 + 来源副标题 + 可点打开。 */
    private fun oemSettingRow(entry: com.cardesk.launcher.core.SystemSettingsCatalog.Entry) {
        val holder = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(18, 0, 18, 0)
            isClickable = true
            pressFeedback()
            setOnClickListener {
                Logx.event(LogTags.SETTING, "打开原厂设置入口", "id" to entry.id, "label" to entry.label)
                if (!com.cardesk.launcher.core.SystemSettingsCatalog.open(context, entry)) {
                    Toast.makeText(context, "打不开：${entry.label}", Toast.LENGTH_SHORT).show()
                }
            }
        }
        holder.addView(
            stext(entry.label, 26f, pal.text, bold = true),
            LinearLayout.LayoutParams(-1, -2),
        )
        holder.addView(
            stext(entry.source, 19f, pal.textDim),
            LinearLayout.LayoutParams(-1, -2).also { it.topMargin = 4 },
        )
        hostCol.addView(holder, LinearLayout.LayoutParams(-1, 96))
        hostCol.addView(
            View(context).apply { setBackgroundColor(Skin.NAV_STROKE) },
            LinearLayout.LayoutParams(-1, 1),
        )
    }

    /** 默认设置（case "native"）。 */
    private fun pageNativeSettings() {
        nativeSettingRow("系统默认桌面", "打开系统默认桌面设置", primary = true) {
            // 排障场景：系统默认桌面页打不开 —— 记下尝试了哪个 Intent
            Logx.event(LogTags.SETTING, "打开系统默认桌面设置")
            val intents = listOf(
                Intent(Settings.ACTION_HOME_SETTINGS),
                Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS),
                Intent(Settings.ACTION_SETTINGS),
            )
            for (intent in intents) {
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                try {
                    context.startActivity(intent)
                    Logx.i(LogTags.SETTING, "已打开系统设置页", "action" to intent.action)
                    return@nativeSettingRow
                } catch (e: Exception) {
                    // 排障场景：某些车机没有这个系统页
                    Logx.w(LogTags.SETTING, "打开系统设置页失败", e, "action" to intent.action)
                }
            }
            Toast.makeText(context, "本机没有可打开的系统设置页", Toast.LENGTH_SHORT).show()
        }
        nativeSettingRow("系统设置", "打开系统设置", primary = false) {
            Logx.event(LogTags.SETTING, "打开系统设置")
            try {
                context.startActivity(Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            } catch (e: Exception) {
                // 排障场景：系统设置打不开
                Logx.w(LogTags.SETTING, "打开系统设置失败", e)
                Toast.makeText(context, "打不开系统设置", Toast.LENGTH_SHORT).show()
            }
        }
    }

    /**
     * 画板 `s22-native.png` 的一行：左边分区标签（系统默认桌面 / 系统设置），
     * 右边一颗**窄按钮**贴右内边。
     *
     * 旧版是两条满宽大按钮上下一摞 —— 画板上按钮只有 ~190 宽，而且和标签同一行。
     */
    private fun nativeSettingRow(title: String, buttonText: String, primary: Boolean, onClick: () -> Unit) {
        val holder = FrameLayout(context)
        holder.addView(
            rowTitleText(title, ROW_TITLE, pal.text),
            FrameLayout.LayoutParams(-2, -1, Gravity.START or Gravity.CENTER_VERTICAL),
        )
        val btn = makeButton(buttonText, primary = primary, danger = false, full = false)
        btn.setOnClickListener { onClick() }
        holder.addView(
            btn,
            // 高度只到 [S22_BTN_H]（不铺满行），父容器的 CENTER_VERTICAL 才是真的居中。
            // 上下各留 12：只给底边距的话，居中会被往上顶 6px，和左边标签的基线差一截
            // （`SettingsDropdownTest` 又要求按钮底边距 > 0，所以不能干脆去掉）；
            // 上下对称就等于没偏心，同时还留住了「按钮别贴着下一行」的间距。
            FrameLayout.LayoutParams(-2, S22_BTN_H, Gravity.END or Gravity.CENTER_VERTICAL).apply {
                topMargin = 12
                bottomMargin = 12
            },
        )
        hostCol.addView(holder, LinearLayout.LayoutParams(-1, S22_ROW_H))
        hairline()
    }

    /** 系统诊断+ 平台与兼容 + 媒体来源。 */
    private fun pageDiagnostics() {
        // ---------------------------------------------------------------- 接管权限（P4）
        //
        // 五块接管能力各自要什么权限，全都摆在一处：
        // 「哪一项没就绪 → 点一键跳转 / 复制 adb 命令」。
        // 之所以放诊断页而不是各功能页：用户排障时第一反应是进这里看「到底缺什么」。
        section("接管所需权限")
        actionButton("打开统一权限自查面板（一键检查与索要全部权限）", primary = true, full = true) {
            com.cardesk.launcher.MainActivity.openPermissionCenter()
        }
        kvRow(
            "写系统设置（方控接管）",
            com.cardesk.launcher.vehicle.leap.LeapIo.statusLine(),
            com.cardesk.launcher.vehicle.leap.LeapLink.connected(),
        )
        kvRow(
            "读系统日志（语音原文）",
            com.cardesk.launcher.core.voice.VoiceRuntime.logState,
            com.cardesk.launcher.core.voice.VoiceRuntime.logState == "已连",
        )
        kvRow(
            "无障碍（界面点歌 / 拦截）",
            com.cardesk.launcher.core.a11y.LeapA11y.statusText(context),
            com.cardesk.launcher.core.a11y.LeapA11y.enabled(context),
        )
        kvRow(
            "通知使用权（媒体会话）",
            if (com.cardesk.launcher.core.media.NotificationAccess.isGranted(context)) "已授予" else "未授予",
            com.cardesk.launcher.core.media.NotificationAccess.isGranted(context),
        )
        actionPair("复制 adb 命令", "打开无障碍设置", leftPrimary = false, onLeft = {
            val cmds = "adb shell pm grant ${context.packageName} android.permission.READ_LOGS\n" +
                "adb shell settings put global LAST_PLAY_MEDIA_TYPE 65535"
            runCatching {
                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                cm.setPrimaryClip(android.content.ClipData.newPlainText("cardesk", cmds))
            }
            kvRow("已复制", "粘贴到电脑的命令行执行", ok = true)
        }, onRight = {
            com.cardesk.launcher.core.a11y.LeapA11y.openSettings(context)
        })

        section("设备与分支")
        val metrics = context.resources.displayMetrics
        kvRow("系统", "Android ${android.os.Build.VERSION.RELEASE} · API ${android.os.Build.VERSION.SDK_INT}", true)
        kvRow("屏幕", "${metrics.widthPixels}×${metrics.heightPixels} · ${metrics.densityDpi} dpi", true)
        section("平台识别")
        val profile = com.cardesk.launcher.vehicle.VehicleController.platformProfile
            ?: com.cardesk.launcher.core.Platforms.detect(context, prefs.platformOverride)
        note(profile.summary())
        chipRow("平台判定", listOf("自动识别", "强制 E03", "强制 820A"), prefs.platformOverride) { idx ->
            val from = prefs.platformOverride
            prefs.platformOverride = idx
            logSetting("platform_override", "平台判定", from, idx)
            com.cardesk.launcher.vehicle.VehicleController.reconnect(context, prefs)
            select(selectedKey)
        }
        section("车控通道状态")
        val vc = com.cardesk.launcher.vehicle.VehicleController
        val gw = if (vc.initialized) runCatching { vc.gateway }.getOrNull() else null
        kvRow("当前生效通道", vc.sourceLabel, !vc.isMockFallback)
        kvRow("通道连接", if (gw?.isConnected() == true) "已连接" else "未连接", gw?.isConnected() == true)
        kvRow("车机服务", if (gw?.isServiceConnected() == true) "已连上" else "未连上", gw?.isServiceConnected() == true)
        kvRow(
            "最近一次写入",
            when {
                vc.lastWriteAt == 0L -> "尚未写入"
                vc.lastWriteOk -> "成功"
                else -> "失败"
            },
            vc.lastWriteOk,
        )
        vc.lastWriteError?.let { kvRow("失败原因", it, false) }
        section("系统能力")
        val caps = com.cardesk.launcher.core.SystemOps.capabilityReport(context)
        for ((cap, ok) in caps) {
            // 画板 s23：能力状态右侧是**胶囊**（绿「可用」/ 灰「不可用」），不是一行彩色文字。
            val capRow = FrameLayout(context)
            capRow.addView(
                rowTitleText(cap.label, ROW_TITLE, pal.text),
                FrameLayout.LayoutParams(-2, -1, Gravity.START or Gravity.CENTER_VERTICAL),
            )
            capRow.addView(
                pillTag(if (ok) "可用" else "不可用", if (ok) pal.ok else pal.textDim),
                FrameLayout.LayoutParams(-2, PILL_TAG_H, Gravity.END or Gravity.CENTER_VERTICAL),
            )
            hostCol.addView(capRow, LinearLayout.LayoutParams(-1, S23_CAP_ROW_H))
            hairline()
        }
        // 排障场景：系统能力（静默安装/系统设置写入等）到底哪几项可用
        Logx.i(
            LogTags.SYS,
            "系统能力报告",
            "caps" to caps.joinToString(",") { "${it.first.label}=${if (it.second) "可用" else "不可用"}" },
        )
        actionButton("重新探测平台与通道", primary = true, full = true) {
            com.cardesk.launcher.vehicle.VehicleController.reconnect(context, prefs)
            select(selectedKey)
        }
    }

    /**
     * 媒体源（第149轮：从「系统诊断」页里**独立出来**）。
     *
     * ## 为什么从系统诊断页搬出来
     *
     * 「默认用哪个音乐 App」是**天天要碰**的设置，
     * 之前塞在「系统诊断」页里 —— 那一页是给排障用的
     * （平台判定、车控通道状态、系统能力签名…），
     * 想找「默认音乐 App」得先知道「系统诊断」这个地名。
     *
     * 独立成一页之后，它和「开机自启」「桌面卡片」这些常用项是平级的。
     *
     * ## 内容
     *
     * - 「默认来源」：桌面启动时锁定哪个 App（第125轮就有；**第151轮改成下拉**）；
     * - 「启动后自动播放」：**第149轮新增** —— 桌面起来后把它拉起来并播放；
     * - 「媒体来源（固定 9 个）」：这 9 个分别装没装（纯状态展示）。
     */
    private fun pageMedia() {        // 第151轮：「默认来源」从 **chip 行**改成**下拉**。
        //
        // 为什么：9 个选项挤在一排 chip 里，选中项（默认是「通用音乐」）在**中间**，
        // 打开设置页根本看不出当前选的是谁 —— 得横向滚动去找那个高亮的。
        // 改成一个下拉行：收起时当前值就写在行上，展开时 9 个选项一次列全。
        val sources = com.cardesk.launcher.core.media.MediaSources.LIST
        // 条件提示的引用要在下拉**之前**声明：下拉的回调里要能把它收起来
        // （选了具体的 App，这条提示就没意义了）。
        var genericNote: TextView? = null
        // 画板 s05 的纵向节奏（实测：默认媒体源中心 208 / 启动后 328 / 说明 415 /
        // 媒体来源标题 462 / 首行 498）；旧实现整体高 30~90px，这里用三段定高占位补齐。
        hostCol.addView(View(context), LinearLayout.LayoutParams(1, 30))
        // 画板 s05 这一行是**紧凑行（62）**、标签直接叫「默认媒体源」，
        // 上面不再套一层同名 section —— 第 2 轮验收实测多出来的 127px 就是那层标题 + 128 行高。
        mediaPopupRow(
            "默认媒体源",
            sources,
            // 兜底：prefs 里存了不认识的 id 时退回「通用音乐」，
            // 与旧 chip 行的行为一致（找不到就显示 GENERIC_LABEL）。
            sources.indexOfFirst { it.id == prefs.defaultMusicSource }
                .let { if (it >= 0) it else sources.indexOfFirst { s -> s.id == com.cardesk.launcher.core.media.MediaSources.GENERIC_ID } },
            height = MEDIA_DEFAULT_ROW_H,
        ) { index ->
            val src = sources[index]
            prefs.defaultMusicSource = src.id
            genericNote?.visibility =
                if (src.id == com.cardesk.launcher.core.media.MediaSources.GENERIC_ID) View.VISIBLE else View.GONE
            onDefaultMediaSource?.invoke(src.id)
        }

        // 第149轮：桌面启动完成后唤起默认媒体源 App 并让它播放。
        //
        // 默认**关** —— 开机弹出一个音乐 App 挺打扰，而且默认源是「通用音乐」时
        // 根本没有对应的 App 可拉（`MediaAppLauncher.shouldLaunch` 会挡住）。
        // 画板 s05 这两行都是**紧凑行**（默认媒体源 62 / 启动后自动播放 62），
        // 不是其它页 128 的整块行 —— 否则「媒体来源」这一段会被推到 y≈490。
        hostCol.addView(View(context), LinearLayout.LayoutParams(1, 25))
        switchRow("启动后自动播放", prefs.autoLaunchMediaApp) { on ->
            val from = prefs.autoLaunchMediaApp
            prefs.autoLaunchMediaApp = on
            logSetting("auto_launch_media_app", "启动后自动播放", from, on)
        }
        genericNote = note(
            "要先在上面把默认来源选成具体的 App ——「通用音乐」是跟随系统当前会话，没有对应的 App 可拉。",
        ).apply {
            visibility =
                if (prefs.defaultMusicSource == com.cardesk.launcher.core.media.MediaSources.GENERIC_ID) {
                    View.VISIBLE
                } else {
                    View.GONE
                }
        }

        // 画板 s05：9 个来源排成**两列**（左 5 / 右 4，按列从上往下填），
        // 每张卡右侧是一个**胶囊状态标签**，且**不显示包名**
        // （画板只写「已安装 / 未安装 / 兜底来源」；包名对驾驶员没意义，
        //  真要查候选包，诊断包里已经有了）。
        // 画板 s05：说明（415..428）之后直接是「媒体来源（固定 9 个）」（462..473），
        // 中间不再插 40px 占位 —— 那会让整段下移。
        hostCol.addView(View(context), LinearLayout.LayoutParams(1, 30))
        section("媒体来源（固定 9 个）")
        // 先把每张卡的「名字 + 胶囊文案 + 胶囊色」算好，两列共用同一份。
        val statuses = sources.map { source ->
            val candidates = com.cardesk.launcher.core.media.MediaSources.packageCandidates(source.label)
            if (candidates.isEmpty()) {
                // 兜底来源：没有候选包（通用音乐 / 多媒体 / 蓝牙 / USB），
                // 由系统当前活跃的媒体会话接管。画板给它蓝色 —— 调色板里没有
                // info 蓝，这里用项目既有的蓝色 accent（Palettes.ACCENT）。
                Triple(source.label, "兜底来源", Palettes.ACCENT)
            } else {
                val installed = candidates.firstOrNull { pkg ->
                    runCatching { context.packageManager.getPackageInfo(pkg, 0) != null }.getOrDefault(false)
                }
                if (installed != null) {
                    Triple(source.label, "已安装", pal.ok)
                } else {
                    Triple(source.label, "未安装", pal.textDim)
                }
            }
        }

        // 画板 s05 每行右侧是「选取来源」胶囊（点了就把默认源切过去）——
        // 之前只有状态胶囊、没有这个入口，验收判了「功能缺失」。
        fun mediaSourceRow(src: com.cardesk.launcher.core.media.MediaSources.Source) {
            val candidates = com.cardesk.launcher.core.media.MediaSources.packageCandidates(src.label)
            val badge: String
            val color: Int
            if (candidates.isEmpty()) {
                badge = "兜底来源"
                color = Palettes.ACCENT
            } else if (candidates.any { pkg ->
                    runCatching { context.packageManager.getPackageInfo(pkg, 0) != null }.getOrDefault(false)
                }
            ) {
                badge = "已安装"
                color = pal.ok
            } else {
                badge = "未安装"
                color = pal.textDim
            }
            val holder = FrameLayout(context)
            holder.addView(
                rowTitleText(src.label, ROW_TITLE, pal.text),
                FrameLayout.LayoutParams(-2, -1, Gravity.START or Gravity.CENTER_VERTICAL),
            )
            // 画板 s05 每行右侧**只有**状态胶囊（已安装 / 未安装 / 兜底来源），
            // 没有「选取来源」按钮 —— 选默认源走上方的「默认媒体源」下拉。
            // （我上一轮加过一个「选取来源」胶囊，属自造控件，第 3 轮复核点名，已删。）
            holder.addView(
                pillTag(badge, color),
                FrameLayout.LayoutParams(-2, PILL_TAG_H, Gravity.END or Gravity.CENTER_VERTICAL),
            )
            hostCol.addView(holder, LinearLayout.LayoutParams(-1, MEDIA_ROW_H))
            hairline()
        }

        val half = (sources.size + 1) / 2
        twoColumns(MEDIA_COL_W) { left, right ->
            inColumn(left) { for (item in sources.take(half)) mediaSourceRow(item) }
            inColumn(right) { for (item in sources.drop(half)) mediaSourceRow(item) }
        }

        // ---------------------------------------------------------------- 语音点歌（P2）
        // 说完「播放 七里香」之后，把歌名交给某个音乐 App。
        hostCol.addView(View(context), LinearLayout.LayoutParams(1, 30))
        section("语音点歌")
        switchRow("开启语音点歌", prefs.leapVoiceSong) {
            prefs.leapVoiceSong = it
            logSetting("leap_voice_song", "语音点歌", !it, it, LogTags.KEYS)
            com.cardesk.launcher.core.wheel.TakeoverHub.sync(context)
            select(selectedKey)
        }
        if (prefs.leapVoiceSong) {
            chipRow("点歌通道", listOf("自动", "接口", "界面搜索"), prefs.leapVoiceSongChannel.coerceIn(0, 2)) { idx ->
                val from = prefs.leapVoiceSongChannel
                prefs.leapVoiceSongChannel = idx
                logSetting("leap_voice_song_channel", "点歌通道", from, idx, LogTags.KEYS)
            }
            pickerRow("目标音乐软件", if (prefs.leapVoiceMusicPkg.isEmpty()) "跟随默认媒体源" else appLabelOf(prefs.leapVoiceMusicPkg) ?: prefs.leapVoiceMusicPkg) {
                showAppPicker("选择点歌用的音乐软件", setOf(prefs.leapVoiceMusicPkg).filter { it.isNotEmpty() }.toSet(), multi = false) { set ->
                    prefs.leapVoiceMusicPkg = set.firstOrNull().orEmpty()
                    select(selectedKey)
                }
            }
            textRow("音乐引导词", prefs.leapVoiceSongGuide, "播放,我想听,放一首") { v ->
                prefs.leapVoiceSongGuide = v.ifEmpty { com.cardesk.launcher.core.Prefs.DEFAULT_SONG_GUIDE }
            }
            textRow("点歌测试", "", "歌名，例如 七里香") { v ->
                if (v.isEmpty()) return@textRow
                val r = com.cardesk.launcher.core.voice.LeapSongSearch.search(context, prefs, v)
                kvRow("测试结果", r, ok = !r.contains("失败") && !r.contains("不可用"))
            }
            kvRow("通道自检", com.cardesk.launcher.core.voice.LeapSongSearch.probe(context, prefs), ok = true)
            noteRaw("接口：酷我车机版的搜索广播、系统的媒体搜索；界面搜索：靠无障碍，替你在 App 里点一遍。")
        }
    }

    /**
     * 「语音接管」（P2 + P4，两栏）。
     *
     * ## 为什么单独成页
     *
     * 这一块有十几个开关（流转 / 导航 / 点歌 / 助手 / 唤醒 / 拦截 / 日志通道），
     * 塞进「按键增强」或「媒体源」都会把那两页撑爆。
     *
     * ## 左栏 / 右栏分什么
     *
     * - 左：**输入**（广播怎么收、日志通道怎么开、说一句话试运行）；
     * - 右：**输出**（导航交给谁、助手怎么叫、拦截谁）。
     */
    private fun pageVoice() {
        twoColumns(VOICE_LEFT_W) { left, right ->
            inColumn(left) {
                section("语音输入")
                switchRow("语音流转总开关", prefs.leapVoiceOn) {
                    val from = prefs.leapVoiceOn
                    prefs.leapVoiceOn = it
                    logSetting("leap_voice_on", "语音流转总开关", from, it, LogTags.KEYS)
                    if (it) {
                        com.cardesk.launcher.core.voice.VoiceRuntime.install(context)
                    } else {
                        com.cardesk.launcher.core.voice.VoiceRuntime.syncLog()
                    }
                    select(selectedKey)
                }
                if (!prefs.leapVoiceOn) {
                    noteRaw("打开后接住零听（讯飞）的语音结果，把「导航去 X / 播放 X / 下一首」交给第三方地图和音乐。")
                } else {
                    kvRow("广播通道", if (com.cardesk.launcher.core.voice.VoiceRuntime.rxCount >= 0) "已注册" else "—", ok = true)
                    kvRow("最近一条", com.cardesk.launcher.core.voice.VoiceRuntime.lastText.ifEmpty { "还没收到" }, ok = com.cardesk.launcher.core.voice.VoiceRuntime.lastText.isNotEmpty())
                    kvRow("处理结果", com.cardesk.launcher.core.voice.VoiceRuntime.lastResult, ok = true)
                    switchRow("启用日志兜底通道", prefs.leapVoiceLog) {
                        prefs.leapVoiceLog = it
                        logSetting("leap_voice_log", "日志通道", !it, it, LogTags.KEYS)
                        com.cardesk.launcher.core.voice.VoiceRuntime.syncLog()
                        select(selectedKey)
                    }
                    kvRow(
                        "日志通道",
                        com.cardesk.launcher.core.voice.VoiceRuntime.logState,
                        ok = com.cardesk.launcher.core.voice.VoiceRuntime.logState == "已连",
                    )
                    textRow("自定义提取正则", prefs.leapVoiceRegex, "留空 = 只用内置四条") { v ->
                        prefs.leapVoiceRegex = v
                    }
                    actionButton("授权日志通道（ADB）") {
                        grantReadLogs()
                    }
                    noteRaw("日志通道要 READ_LOGS：点上面那枚按钮会走本机 ADB 自动 grant；失败时可在电脑上执行 " +
                        "adb shell pm grant " + (context.packageName) + " android.permission.READ_LOGS")
                    textRow("试运行一句话", "", "例如 导航去人民广场") { v ->
                        if (v.isEmpty()) return@textRow
                        val r = com.cardesk.launcher.core.voice.VoiceRuntime.test(context, v)
                        kvRow("试运行结果", r, ok = !r.contains("未处理"))
                    }
                }
            }

            inColumn(right) {
                section("语音导航")
                switchRow("导航交给第三方地图", prefs.leapVoiceNav) {
                    val from = prefs.leapVoiceNav
                    prefs.leapVoiceNav = it
                    logSetting("leap_voice_nav", "语音导航", from, it, LogTags.NAV_UI)
                }
                if (prefs.leapVoiceNav) {
                    pickerRow(
                        "目标地图",
                        if (prefs.leapVoiceMapPkg.isEmpty()) "自动（优先高德车机版）" else appLabelOf(prefs.leapVoiceMapPkg) ?: prefs.leapVoiceMapPkg,
                    ) {
                        showAppPicker("选择导航用的地图", setOf(prefs.leapVoiceMapPkg).filter { it.isNotEmpty() }.toSet(), multi = false) { set ->
                            prefs.leapVoiceMapPkg = set.firstOrNull().orEmpty()
                            select(selectedKey)
                        }
                    }
                    textRow("导航引导词", prefs.leapVoiceNavGuide, "导航,导航去,带我去") { v ->
                        prefs.leapVoiceNavGuide = v.ifEmpty { com.cardesk.launcher.core.Prefs.DEFAULT_NAV_GUIDE }
                    }
                    textRow("测试目的地", "", "例如 人民广场") { v ->
                        if (v.isEmpty()) return@textRow
                        val r = com.cardesk.launcher.core.voice.LeapMap.go(context, v, prefs)
                        kvRow("本次通道", r, ok = !r.contains("失败"))
                    }
                    actionPair("退出导航", "刷新状态", leftPrimary = false, onLeft = {
                        val ok = com.cardesk.launcher.core.voice.LeapMap.exitStockNav(context)
                        kvRow("退出导航", if (ok) "已让原车导航静音" else "失败", ok = ok)
                    }, onRight = {
                        select(selectedKey)
                    })
                    kvRow("最近目的地", com.cardesk.launcher.core.voice.VoiceRuntime.lastDest.ifEmpty { "还没有" }, ok = true)
                }

                section("语音助手")
                switchRow("启用内置助手（识别服务）", prefs.leapAssistOn) {
                    prefs.leapAssistOn = it
                    logSetting("leap_assist_on", "语音助手", !it, it, LogTags.KEYS)
                    com.cardesk.launcher.core.wheel.TakeoverHub.syncAssist(context)
                    select(selectedKey)
                }
                if (prefs.leapAssistOn) {
                    kvRow("助手通道", com.cardesk.launcher.core.voice.LeapAssist.statusText(), ok = com.cardesk.launcher.core.voice.LeapAssist.statusText().contains("已连接"))
                    kvRow("唤醒词", com.cardesk.launcher.core.voice.LeapWake.statusText(), ok = com.cardesk.launcher.core.voice.LeapWake.statusText().contains("已注册"))
                    switchRow("方控语音键叫醒助手", prefs.leapAssistWheel) {
                        prefs.leapAssistWheel = it
                        logSetting("leap_assist_wheel", "方控语音键叫醒助手", !it, it, LogTags.KEYS)
                    }
                    textRow("唤醒词", prefs.leapAssistWord, "小方小方") { v ->
                        prefs.leapAssistWord = v.ifEmpty { "小方小方" }
                        com.cardesk.launcher.core.wheel.TakeoverHub.syncAssist(context)
                    }
                    actionButton("现在叫一次 / 试一句话") {
                        val ok = com.cardesk.launcher.core.voice.LeapAssist.start(context, "设置页")
                        kvRow("助手", if (ok) "已开麦，请说话" else com.cardesk.launcher.core.voice.LeapAssist.statusText(), ok = ok)
                    }
                }

                section("拦截原车应用（无障碍）")
                switchRow("说完话后退回原车音乐/地图", prefs.leapShieldOn) {
                    prefs.leapShieldOn = it
                    logSetting("leap_shield_on", "拦截原车应用", !it, it, LogTags.KEYS)
                }
                if (prefs.leapShieldOn) {
                    kvRow("无障碍服务", com.cardesk.launcher.core.a11y.LeapA11y.statusText(context), ok = com.cardesk.launcher.core.a11y.LeapA11y.enabled(context))
                    pickerRow("拦截名单", run {
                        val set = csvSet(prefs.leapShieldMusic)
                        if (set.isEmpty()) "未设置" else set.joinToString("、")
                    }) {
                        showAppPicker("选择要拦截的应用", csvSet(prefs.leapShieldMusic), multi = true) { set ->
                            prefs.leapShieldMusic = set.joinToString(",")
                            select(selectedKey)
                        }
                    }
                    chipRow("拦截窗口", listOf("10 秒", "20 秒", "40 秒"), when (prefs.leapShieldWindowSec) {
                        10 -> 0
                        40 -> 2
                        else -> 1
                    }) { idx ->
                        prefs.leapShieldWindowSec = when (idx) {
                            0 -> 10
                            2 -> 40
                            else -> 20
                        }
                    }
                    actionButton("打开无障碍设置") {
                        com.cardesk.launcher.core.a11y.LeapA11y.openSettings(context)
                    }
                    noteRaw("没有 root，只能「拉起来再按返回退回去」，所以会闪一下。")
                }
            }
        }
    }

    /**
     * 「盲区补盲」（乐盯补盲助手）。
     *
     * 车友公开分享的 APK 已实测好用，桌面**直接复用**：随包附带安装包、一键安装/更新、
     * 一键打开对方主界面，并展示本机取流方案（[com.cardesk.launcher.blind.BlindSourcePlan]）
     * 与安装状态。转向灯联动、鱼眼矫正、窗口位置等参数都在乐盯自己的主页里设置，
     * 这里不重复造开关（避免出现写了没人读的假设置项）。
     *
     * 文案统一走 [noteRaw]：说明文字不在 `SettingsCopyTest` 白名单里。
     */
    private fun pageBlind() {
        val blind = com.cardesk.launcher.blind.BlindAssistant
        val fused = blind.isFused(context)
        val status = blind.status(context)
        val bundled = blind.hasBundledApk(context)
        // 打开本页时后台补跑一次自动准备：
        // - 普通包：没装/版本旧（例如首启时静默通道尚未就绪）→ 补静默安装 + 代授权；
        // - 融合包：不需要安装，只在有 shell 通道时补授一次本应用权限。
        if (fused) {
            blind.ensureProvisionedAsync(context, "blind-page")
        } else if (bundled && com.cardesk.launcher.blind.BlindAssistantPolicy.needsInstall(status.installed, status.versionCode)) {
            blind.ensureProvisionedAsync(context, "blind-page")
        }

        section("乐盯补盲助手")
        if (fused) {
            // dex 融合包：乐盯代码已在本 APK 内，不再有「安装状态 / 版本号 / 安装更新」
            kvRow("接入方式", "已内置（dex 融合，随桌面同包运行）", ok = true)
            actionButton("打开乐盯补盲助手", primary = true, full = true) {
                val opened = blind.open(context)
                blindActionText = if (opened) "已打开乐盯补盲助手" else "打开失败：内置乐盯模块不可用（请使用融合包）"
                Logx.event(
                    LogTags.CAM360,
                    "盲区补盲：打开乐盯补盲助手",
                    "opened" to opened,
                    "fused" to true,
                )
                if (!opened) {
                    Toast.makeText(context, "内置乐盯模块未能启动，请确认安装的是 dex 融合包", Toast.LENGTH_SHORT).show()
                }
                select(selectedKey)
            }
        } else {
            kvRow("安装状态", status.summary, ok = status.installed)
            kvRow(
                "版本号",
                if (status.installed) "${status.versionName.ifEmpty { "?" }}（${status.versionCode}）" else "—",
                ok = status.installed,
            )
            kvRow("内置安装包", if (bundled) "已内置 · ${blind.BUNDLED_LABEL}" else "未内置", ok = bundled)
            actionPair(
                "打开乐盯补盲助手",
                "安装 / 更新",
                leftPrimary = true,
                onLeft = {
                    val opened = blind.open(context)
                    blindActionText = if (opened) "已打开乐盯补盲助手" else "打开失败：请先安装乐盯补盲助手"
                    Logx.event(
                        LogTags.CAM360,
                        "盲区补盲：打开乐盯补盲助手",
                        "opened" to opened,
                        "installed" to status.installed,
                    )
                    if (!opened) {
                        Toast.makeText(context, "请先点「安装 / 更新」装上乐盯补盲助手", Toast.LENGTH_SHORT).show()
                    }
                    select(selectedKey)
                },
                onRight = {
                    if (!bundled) {
                        Toast.makeText(context, "当前桌面包里没有内置乐盯安装包", Toast.LENGTH_SHORT).show()
                        return@actionPair
                    }
                    blindActionText = "正在安装乐盯补盲助手…"
                    select(selectedKey)
                    Thread({
                        val msg = blind.describeInstallResult(blind.installBundled(context.applicationContext))
                        Logx.i(LogTags.CAM360, "盲区补盲：安装乐盯补盲助手", "result" to msg)
                        post {
                            blindActionText = msg
                            Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
                            if (selectedKey == "blind") select("blind")
                        }
                    }, "blind-install").apply { isDaemon = true }.start()
                },
            )
        }
        if (blindActionText.isNotEmpty()) {
            val bad = blindActionText.contains("失败") || blindActionText.contains("不可用") ||
                blindActionText.contains("未跑完") || blindActionText.contains("未完成")
            kvRow("最近操作", blindActionText, ok = !bad)
        }

        section("权限与授权")
        val a11yComponent = if (fused) {
            com.cardesk.launcher.blind.BlindAssistantPolicy.a11yComponent(context.packageName)
        } else {
            com.cardesk.launcher.blind.BlindAssistantPolicy.A11Y_COMPONENT
        }
        val a11yOn = runCatching {
            val cur = android.provider.Settings.Secure.getString(
                context.contentResolver,
                android.provider.Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
            )
            com.cardesk.launcher.blind.BlindAssistantPolicy.isA11yEnabled(cur, a11yComponent)
        }.getOrDefault(false)
        kvRow("无障碍服务", if (a11yOn) "已开启" else "未开启", ok = a11yOn)
        if (!fused) {
            kvRow("内置版本", "${com.cardesk.launcher.blind.BlindAssistantPolicy.BUNDLED_VERSION_NAME}（${com.cardesk.launcher.blind.BlindAssistantPolicy.BUNDLED_VERSION_CODE}）", ok = true)
        }
        actionButton("一键授权乐盯补盲助手", primary = true, full = true) {
            blindActionText = if (fused) "正在通过静默通道授权本应用…" else "正在通过静默通道代授权…"
            select(selectedKey)
            Thread({
                val r = blind.grantPermissions(context.applicationContext)
                Logx.i(LogTags.CAM360, "盲区补盲：设置页代授权", "ok" to r.ok, "fused" to fused)
                post {
                    blindActionText = r.message
                    Toast.makeText(context, r.message, Toast.LENGTH_LONG).show()
                    if (selectedKey == "blind") select("blind")
                }
            }, "blind-grant").apply { isDaemon = true }.start()
        }
        if (fused) {
            noteRaw(
                "乐盯已融合进桌面自身：所需权限直接授予本应用（仍由桌面的静默通道执行），" +
                    "不再需要跨包代授；无障碍服务组件名随本应用包名。",
            )
        } else {
            noteRaw(
                "Android 不支持应用之间直接共享权限，桌面用自己的静默通道（已连 ADB / 权限底座）替乐盯授予：" +
                    "悬浮窗、写安全设置、无障碍、VPN、车控权限。",
            )
            noteRaw("内置 APK 随桌面附带：首次启动会自动静默安装/更新并代授一次，不弹系统安装器；只有静默通道不可用时手动点「安装 / 更新」才回退系统安装器。")
        }

        val plan = com.cardesk.launcher.blind.BlindSourcePlan.resolve(
            com.cardesk.launcher.blind.BlindSourcePlan.DeviceInfo(
                sdkInt = android.os.Build.VERSION.SDK_INT,
                fingerprint = android.os.Build.FINGERPRINT.orEmpty(),
                abis = android.os.Build.SUPPORTED_ABIS.toList(),
            ),
        )
        section("本机取流方案")
        kvRow("是否支持", if (plan.supported) "支持" else "不支持", ok = plan.supported)
        kvRow("视频来源", plan.label, ok = plan.supported)
        if (plan.supported) {
            kvRow("取流后端", blindBackendLabel(plan.backend), ok = true)
            kvRow("本机 ADB", if (plan.requiresLocalAdb) "需要" else "不需要", ok = true)
            kvRow("VPN 授权", if (plan.requiresVpn) "需要" else "不需要", ok = true)
            if (plan.listenPorts.isNotEmpty()) {
                kvRow("监听端口", plan.listenPorts.joinToString("、"), ok = true)
            }
            if (plan.encoderProps.isNotEmpty()) {
                kvRow(
                    "推流属性",
                    plan.encoderProps.joinToString(" ") { "${it.first}=${it.second}" },
                    ok = true,
                )
            }
        }
        if (plan.reason.isNotEmpty()) noteRaw(plan.reason)

        section("使用说明")
        if (fused) {
            noteRaw(
                "乐盯补盲助手已以 dex 融合方式内置在本桌面内：不再单独安装、桌面不会多出应用图标，" +
                    "点上方「打开乐盯补盲助手」即可进入；转向灯联动、鱼眼矫正、窗口位置等参数在乐盯主页内设置。",
            )
            noteRaw("如车机上仍装有独立版乐盯补盲助手，建议卸载，避免与内置模块同时抢环影/相机取流。")
        } else {
            noteRaw(
                "乐盯补盲助手为车友公开分享的独立应用，桌面直接复用：随包附带安装包，一键安装并打开；" +
                    "转向灯联动、鱼眼矫正、窗口位置等参数在乐盯主页内设置。",
            )
            noteRaw("首次使用需在乐盯内完成悬浮窗、无线 ADB 等授权；内置版本更新后点「安装 / 更新」覆盖安装即可。")
        }
    }

    private fun blindBackendLabel(backend: com.cardesk.launcher.blind.BlindSourcePlan.Backend): String =
        when (backend) {
            com.cardesk.launcher.blind.BlindSourcePlan.Backend.C11_READ_ONLY_RING -> "环影只读缓冲"
            com.cardesk.launcher.blind.BlindSourcePlan.Backend.LEGACY_PUSH_SIDES -> "原厂推流旁路"
            com.cardesk.launcher.blind.BlindSourcePlan.Backend.UNSUPPORTED -> "不支持"
        }

    /**
     * 「锁车音效」（P3）。
     *
     * 判据是 **锁车 + 下电**：只看锁车会把「行车落锁」也算进去，全车人都听见。
     */
    private fun pageLockSound() {
        section("锁车音效")
        switchRow("锁车时播放音效", prefs.leapLockSoundOn) {
            val from = prefs.leapLockSoundOn
            prefs.leapLockSoundOn = it
            logSetting("leap_lock_sound", "锁车音效", from, it, LogTags.VEHICLE)
            com.cardesk.launcher.core.lock.LockSound.sync(context)
            select(selectedKey)
        }
        if (!prefs.leapLockSoundOn) {
            noteRaw("锁车并下电时播一段自定义音频；行车落锁（没下电）不会响。")
            return
        }
        pickerRow("音频文件", if (prefs.leapLockSoundPath.isEmpty()) "未选择" else java.io.File(prefs.leapLockSoundPath).name) {
            showAudioPicker()
        }
        sliderRow("播放音量", prefs.leapLockSoundVol, 0, 100, unit = "%") { v ->
            prefs.leapLockSoundVol = v
        }
        timePickerRow("允许时段起", prefs.leapLockFromMin) { prefs.leapLockFromMin = it }
        timePickerRow("允许时段止", prefs.leapLockToMin) { prefs.leapLockToMin = it }
        switchRow("响一次后自动关闭", prefs.leapLockOnce) {
            prefs.leapLockOnce = it
            logSetting("leap_lock_once", "响一次后自动关闭", !it, it, LogTags.VEHICLE)
        }
        switchRow("锁车时暂停第三方音乐", prefs.leapLockPause) {
            prefs.leapLockPause = it
            logSetting("leap_lock_pause", "锁车暂停音乐", !it, it, LogTags.VEHICLE)
        }
        switchRow("开门自动恢复播放", prefs.leapLockResume) {
            prefs.leapLockResume = it
            logSetting("leap_lock_resume", "开门恢复播放", !it, it, LogTags.VEHICLE)
        }
        actionPair("试听一次", "刷新状态", leftPrimary = true, onLeft = {
            val r = com.cardesk.launcher.core.lock.LockSound.audition(context)
            kvRow("试听", r, ok = !r.contains("先选") && !r.contains("不存在"))
        }, onRight = {
            select(selectedKey)
        })
        kvRow("当前状态", com.cardesk.launcher.core.lock.LockSound.statusLine(context), ok = true)
        kvRow(
            "锁车值 / 电源值",
            com.cardesk.launcher.core.lock.LockSound.readLock(context).toString() + " / " +
                com.cardesk.launcher.core.lock.LockSound.readSleep(context).ifEmpty { "?" },
            ok = true,
        )
        noteRaw("音量播完会还原；电源值 1 = 下电（只有下电才响）。")
    }

    /** 音频文件选择（自己扫目录，不弹系统选择器 —— 车机上那玩意儿经常打不开）。 */
    private fun showAudioPicker() {
        val files = com.cardesk.launcher.core.lock.LockSound.scanAudio()
        if (files.isEmpty()) {
            kvRow("音频文件", "Music / Download / CarDesk 里没找到 mp3", ok = false)
            return
        }
        val layer = FrameLayout(context)
        val panel = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(40, 32, 40, 32)
            background = Ui.round(pal.surfaceStrong, ROW_RADIUS, 1f, Skin.GLASS_STROKE)
        }
        panel.addView(
            stext("选择锁车音效（${files.size} 个）", 20f, pal.text, bold = true),
            LinearLayout.LayoutParams(-1, -2).also { it.bottomMargin = 16 },
        )
        val scroll = android.widget.ScrollView(context)
        val list = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        for (f in files.take(40)) {
            val item = stext(f.name, 17f, pal.text).apply {
                setPadding(12, 18, 12, 18)
                Motion.press(this)
                setOnClickListener {
                    prefs.leapLockSoundPath = f.absolutePath
                    removeView(layer)
                    select(selectedKey)
                }
            }
            list.addView(item, LinearLayout.LayoutParams(-1, -2))
        }
        scroll.addView(list)
        panel.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        val scrim = View(context).apply {
            setBackgroundColor(0x99000000.toInt())
            isClickable = true
            setOnClickListener { removeView(layer) }
        }
        layer.addView(scrim, FrameLayout.LayoutParams(-1, -1))
        layer.addView(panel, FrameLayout.LayoutParams(900, 760, Gravity.CENTER))
        addView(layer, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
    }

    /** 借已连的静默 ADB shell 给 READ_LOGS（后台线程，失败只记结果）。 */
    private fun grantReadLogs() {
        val pkg = context.packageName
        Thread({
            val ok = runCatching {
                val out = com.cardesk.launcher.vehicle.leap.LeapShell.run(
                    "pm grant $pkg android.permission.READ_LOGS; dumpsys package $pkg | grep -A1 READ_LOGS | head -4",
                    10_000,
                )
                out.contains("granted=true")
            }.getOrElse { e ->
                Logx.w(LogTags.KEYS, "语音流转：授权 READ_LOGS 失败", e)
                false
            }
            post {
                kvRow("授权结果", if (ok) "已授予" else "失败（静默 ADB 未连接或 shell 被拦）", ok = ok)
                if (ok) com.cardesk.launcher.core.voice.VoiceRuntime.syncLog()
            }
        }, "leap-grant-logs").apply { isDaemon = true }.start()
    }





    /**
     * 诊断日志（**没有这一页**，是为真机排障加的调试工具）。
     *
     * - 日志级别：控制哪些级别会落盘（低于级别的只进 Logcat）；
     * - 导出诊断包：把日志 + 运行快照打成 zip，放到 `Download/CarDesk/`；
     * - 分享：直接把 zip 调起系统分享发出来；
     * - 预览：看最后若干行，确认日志确实在写。
     */
    private fun pageLogs() {
        // 画板 s25 是**左右两栏**：左栏（通知使用权 / 日志级别 / 收集 + 三枚横排按钮）
        // 与右侧「最近日志」窄栏。左栏宽 790（面板内 x450..1240），右栏吃掉剩下的 592。
        twoColumns(LOG_LEFT_W) { left, right ->
            inColumn(left) {
                section("通知使用权")
                note(com.cardesk.launcher.core.media.NotificationAccess.describeEnumeration(context))

                section("日志级别")
                val levels = listOf(
                    LogLevel.ERROR to "仅错误",
                    LogLevel.WARN to "错误+警告",
                    LogLevel.INFO to "错误+警告+信息",
                    LogLevel.DEBUG to "全部（含调试）",
                )
                // 画板上「日志级别」这个组标题**就是**这行 chips 的标签（下面紧跟一行 chips），
                // 所以这里不再重复一个「落盘级别」标签，chips 右对齐到左栏右内边。
                chipRow(
                    "",
                    levels.map { it.second },
                    levels.indexOfFirst { it.first == Logx.level() }.coerceAtLeast(0),
                    height = LOG_CHIP_ROW_H,
                ) { idx ->
                    Logx.setLevel(levels[idx].first)
                    select("logs")
                }

                section("收集")
                // 占用必须是**真实占用**（画板上的 12.4 MB 只是示意）：读不到就显示读不到，
                // 绝不写死一个好看的数（旧实现写 /1024 + KB，和画板对不上）。
                note("导出目录：Download/CarDesk/；当前占用 ${bytesText(com.cardesk.launcher.core.log.Logx.totalBytes())}")

                // 三枚按钮**横排**（画板 y≈375..425，wrap-content 不是整宽）：
                // 旧实现三条满宽按钮竖着摞，占满了整列还把日志挤到屏幕外。
                val btnRow = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                }
                fun addBtn(v: TextView, gap: Int = 0) {
                    btnRow.addView(v, LinearLayout.LayoutParams(-2, LOG_BUTTON_H).also {
                        it.topMargin = 12
                        // 横排按钮也要留底边距（按钮间距测试对每个按钮都查 bottomMargin）。
                        it.bottomMargin = 12
                        it.leftMargin = gap
                    })
                }
                addBtn(
                    makeButton("导出诊断包", primary = true, danger = false, full = false).apply {
                        setOnClickListener {
                            com.cardesk.launcher.core.log.LogTools.export(context) { msg ->
                                com.cardesk.launcher.core.log.LogTools.toast(context, msg)
                            }
                        }
                    },
                )
                addBtn(
                    makeButton("导出并分享", primary = false, danger = false, full = false).apply {
                        setOnClickListener {
                            com.cardesk.launcher.core.log.LogTools.exportAndShare(context) { msg ->
                                if (msg.isNotEmpty()) com.cardesk.launcher.core.log.LogTools.toast(context, msg)
                            }
                        }
                    },
                    BUTTON_GAP,
                )
                addBtn(
                    makeButton("清空日志", primary = false, danger = true, full = false).apply {
                        setOnClickListener {
                            com.cardesk.launcher.core.log.LogTools.clear(context) { msg ->
                                com.cardesk.launcher.core.log.LogTools.toast(context, msg)
                                select("logs")
                            }
                        }
                    },
                    BUTTON_GAP,
                )
                hostCol.addView(btnRow, LinearLayout.LayoutParams(-1, -2))

                section("日志检测")
                noteRaw(
                    logLastCheckSummary.ifBlank {
                        "可一键扫描崩溃、权限拒绝、ADB/底座断连、车控写入失败、信号与动力判型异常，并给出处理建议。"
                    },
                )
                actionPair(
                    "一键健康自检",
                    "只看异常日志",
                    leftPrimary = true,
                    onLeft = { runHealthCheckFlow() },
                    onRight = {
                        logFilterModeIndex = LOG_FILTER_ISSUES_INDEX
                        rebuildKeepScroll()
                    },
                )
            }
            inColumn(right) {
                recentLogColumn()
            }
        }
    }

    private var logFilterModeIndex: Int = 0
    private var logLastCheckSummary: String = ""

    private fun runHealthCheckFlow() {
        Toast.makeText(context, "正在后台扫描日志与车辆状态…", Toast.LENGTH_SHORT).show()
        val appCtx = context.applicationContext
        Thread({
            val report = runCatching {
                com.cardesk.launcher.core.log.DiagnosticProbe.runHealthReport(appCtx, freshPermissions = true)
            }.getOrNull()
            post {
                if (!isAttachedToWindow) return@post
                if (report == null) {
                    Toast.makeText(context, "自检读取失败，请重试或直接导出诊断包", Toast.LENGTH_LONG).show()
                    return@post
                }
                logLastCheckSummary = report.shortSummary()
                showHealthReportPanel(report)
                rebuildKeepScroll()
            }
        }, "cardesk-health-check").apply { isDaemon = true }.start()
    }

    /** 在设置层内部弹出的自检报告面板（挂在 SettingsOverlay 自身顶层，无窗口 token 问题）。 */
    private fun showHealthReportPanel(report: com.cardesk.launcher.core.log.LogAnalyzer.HealthReport) {
        val dim = FrameLayout(context).apply {
            setBackgroundColor(Color.argb(190, 0, 0, 0))
            isClickable = true
        }
        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(sc(32), sc(26), sc(32), sc(24))
            background = Ui.round(pal.surfaceStrong, sc(24).toFloat(), sc(2).toFloat(), pal.accent)
        }
        val titleTv = stext("日志健康自检报告", 24f, pal.text).apply { setTypeface(typeface, Typeface.BOLD) }
        card.addView(titleTv, LinearLayout.LayoutParams(-1, -2))
        val verdictTv = stext(
            report.verdictLabel + "（错误 ${report.errorCount} / 警告 ${report.warnCount}）",
            18f,
            if (report.verdictLevel >= 2) pal.warn else pal.ok,
        ).apply { setTypeface(typeface, Typeface.BOLD) }
        card.addView(verdictTv, LinearLayout.LayoutParams(-1, -2).also { it.topMargin = sc(8) })

        val sv = ScrollView(context)
        val bodyTv = stext(report.toText(), 16f, pal.text).apply {
            setLineSpacing(sc(4).toFloat(), 1.2f)
        }
        sv.addView(bodyTv, ViewGroup.LayoutParams(-1, -2))
        card.addView(sv, LinearLayout.LayoutParams(-1, 0, 1f).also {
            it.topMargin = sc(14)
            it.bottomMargin = sc(8)
        })

        val btnRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        fun addDlgBtn(v: TextView, gap: Int, onClick: () -> Unit) {
            v.setOnClickListener { onClick() }
            btnRow.addView(v, LinearLayout.LayoutParams(0, sc(64), 1f).also {
                it.topMargin = sc(12); it.bottomMargin = sc(24)
                if (gap > 0) it.leftMargin = sc(gap)
            })
        }
        addDlgBtn(makeButton("导出完整诊断包", primary = true, danger = false, full = false), 0) {
            com.cardesk.launcher.core.log.LogTools.export(context) { msg ->
                com.cardesk.launcher.core.log.LogTools.toast(context, msg)
            }
        }
        addDlgBtn(makeButton("关闭报告", primary = false, danger = false, full = false), 16) {
            (dim.parent as? ViewGroup)?.removeView(dim)
        }
        card.addView(btnRow, LinearLayout.LayoutParams(-1, -2))

        dim.addView(card, LayoutParams(sc(1180), sc(800), Gravity.CENTER))
        addView(dim, LayoutParams(-1, -1))
    }

    /**
     * 右侧「最近日志」窄栏（画板 s25 右栏，x1273..1866）。
     *
     * 画板是**结构化**的每条一行：`HH:mm:ss` + 级别小徽标 + `Tag 消息` + 1px 分隔线。
     * 落盘格式见 [com.cardesk.launcher.core.log.LogFormat]：
     * `MM-dd HH:mm:ss.SSS <级别> <tag> : <消息> [ key=value… ]`。
     * 这里按空格切成 4 段渲染；切不出来的行（比如「(暂无日志)」）原样显示一行，
     * 不让一条格式怪的日志把整个列表搞坏。
     */
    private fun recentLogColumn() {
        section("最近日志")
        val modes = LOG_FILTER_MODES
        val modeIdx = logFilterModeIndex.coerceIn(0, modes.lastIndex)
        chipRow(
            "",
            modes.map { it.label },
            modeIdx,
            compact = true,
            height = LOG_CHIP_ROW_H,
            subtitle = null,
            subtitleMarked = false,
        ) { idx ->
            logFilterModeIndex = idx
            rebuildKeepScroll()
        }

        val raw = runCatching { com.cardesk.launcher.core.log.Logx.tail(LOG_SCAN_TAIL_LINES) }.getOrDefault("")
        val records = com.cardesk.launcher.core.log.LogAnalyzer.parseText(raw)
        val shown = com.cardesk.launcher.core.log.LogAnalyzer
            .filter(records, modes[modeIdx], maxOut = LOG_PREVIEW_LINES)
            .takeLast(LOG_PREVIEW_LINES)
        if (shown.isEmpty()) {
            noteRaw(if (records.isEmpty()) "(暂无日志)" else "当前筛选条件下无匹配（已扫描最近 ${records.size} 条记录）")
            return
        }
        noteRaw("最近 ${records.size} 条中命中 ${shown.size} 条（导出包附完整异常原文）")
        shown.forEach { rec ->
            val lvl = when (rec.level) {
                'E' -> LogLevel.ERROR
                'W' -> LogLevel.WARN
                'D' -> LogLevel.DEBUG
                else -> LogLevel.INFO
            }
            val body = buildString {
                val shortTag = rec.tag.removePrefix("CarDesk/")
                if (shortTag.isNotEmpty()) append(shortTag).append(' ')
                append(rec.message)
                if (rec.continuation.isNotEmpty()) append("  [含").append(rec.continuation.size).append("行堆栈]")
            }
            val holder = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, 0, 0, 0)
            }
            // 时间列 / 徽章 / 行高都要跟着字号放大：
            // 「12:34:56」在原字号下正好 62px 宽（列宽 66），
            // 1.6 档会变成约 100px —— 列宽不放大就会被截成「12:34:」。
            holder.addView(
                stext(rec.time.ifEmpty { "--:--:--" }, LOG_TIME_TEXT, pal.textFaint).apply { gravity = Gravity.CENTER_VERTICAL },
                LinearLayout.LayoutParams(sc(LOG_TIME_W), -1),
            )
            holder.addView(
                stext(lvl.label, LOG_BADGE_TEXT, levelColor(lvl)).apply {
                    gravity = Gravity.CENTER
                    background = Ui.round(
                        pal.withAlpha(levelColor(lvl), PILL_TAG_FILL_ALPHA),
                        BADGE_RADIUS,
                    )
                },
                LinearLayout.LayoutParams(sc(LOG_BADGE_W), sc(LOG_BADGE_H)).also { it.leftMargin = sc(6) },
            )
            holder.addView(
                stext(body, LOG_BODY_TEXT, if (lvl == LogLevel.ERROR) pal.warn else pal.textDim).apply {
                    gravity = Gravity.CENTER_VERTICAL
                    maxLines = 1
                    ellipsize = android.text.TextUtils.TruncateAt.END
                },
                LinearLayout.LayoutParams(0, -1, 1f).also { it.leftMargin = 8 },
            )
            hostCol.addView(holder, LinearLayout.LayoutParams(-1, sc(LOG_LINE_H)))
            hairline()
        }
    }

    /** 一条日志的三段（时间 / 级别 / 正文），见 [recentLogColumn]。 */
    private data class LogEntry(val time: String, val level: LogLevel, val body: String)

    /**
     * 解析一行落盘日志。
     *
     * 形如 `11-22 09:12:33.123 INFO CarDesk: 设置变更 key=…`：
     * 前两段是日期时间、第三段是级别名、剩下全是正文。
     * 认不出来时按 INFO 处理、时间留空 —— **不丢行**，比丢掉更能说明问题。
     */
    private fun parseLogLine(line: String): LogEntry {
        val parts = line.trim().split(' ', limit = 4)
        if (parts.size < 4) {
            return LogEntry("", LogLevel.INFO, line.trim())
        }
        val time = when {
            parts[1].length >= 8 -> parts[1].substring(0, 8) // HH:mm:ss（丢掉毫秒）
            else -> parts[1]
        }
        val level = LogLevel.entries.firstOrNull {
            it.name.equals(parts[2], ignoreCase = true) || it.label.equals(parts[2], ignoreCase = true)
        } ?: LogLevel.INFO
        return LogEntry(time, level, parts[3])
    }

    /** 级别徽标颜色（全部从调色板派生，不引入字面色值）。 */
    private fun levelColor(level: LogLevel): Int = when (level) {
        LogLevel.ERROR -> pal.danger
        LogLevel.WARN -> pal.warn
        LogLevel.INFO -> pal.accent
        LogLevel.DEBUG -> pal.textDim
    }

    /**
     * 真实占用 → 人读文本（12.4 MB / 823 KB / 512 B）。
     *
     * 画板写的是「12.4 MB」：保留一位小数，和画板的量级口径一致。
     * 这里**只格式化真实字节数**，没有任何兜底假值。
     */
    private fun bytesText(bytes: Long): String = when {
        bytes >= 1024L * 1024L -> String.format(java.util.Locale.US, "%.1f MB", bytes / 1048576.0)
        bytes >= 1024L -> String.format(java.util.Locale.US, "%.1f KB", bytes / 1024.0)
        else -> "$bytes B"
    }

    /**
     * 设置 → 车控 →「车控快捷键」（2.0.19）。
     *
     * 车控能力早就在 `LeapActuator` 里齐了，但设置里没有入口 ——
     * 用户只能进桌面空调浮层那一小片，看不到灯光 / 驾驶模式 / 场景 / 童锁。
     * 这一页把《C11 车机控制接口文档》（`Mariobolo/c11assistant`）里的开关**摆全**，
     * 图标全部自绘（`CarIcons`），不依赖任何位图资源。
     *
     * 注意这是**遥控器**：广播发出去没有回执，按键亮/灭记的是我们最后发过的值，
     * 真车状态以仪表和原车面板为准。
     */
    private fun pageCarControl() {
        section("动力类型（纯电 / 增程）")
        val ptSvc = com.cardesk.launcher.vehicle.powertrain.PowertrainService
        val ptState = ptSvc.current(context)
        val ptCaps = ptSvc.capabilities(context)
        kvRow("当前判定", "${ptState.type.label}（${ptState.source.label}）", ok = ptState.isKnown)
        chipRow(
            "手动指定",
            listOf("纯电", "增程"),
            when (ptState.type) {
                com.cardesk.launcher.vehicle.powertrain.PowertrainType.REEV -> 1
                com.cardesk.launcher.vehicle.powertrain.PowertrainType.BEV -> 0
                // 未判定时不预先高亮「纯电」，避免误以为已判定为纯电
                else -> -1
            },
            subtitle = null,
            subtitleMarked = false,
        ) { idx ->
            val target = if (idx == 0) com.cardesk.launcher.vehicle.powertrain.PowertrainType.BEV
            else com.cardesk.launcher.vehicle.powertrain.PowertrainType.REEV
            ptSvc.setManual(context, target)
            Toast.makeText(context, "已设为${target.label}，界面与车控门控立即生效", Toast.LENGTH_LONG).show()
            rebuildKeepScroll()
        }
        noteRaw(
            "门控状态：油量=${if (ptCaps.showFuelPercent) "开" else "关"}、" +
                "能量模式=${if (ptCaps.showEnergyMode) "开" else "关"}、" +
                "强制保电=${if (ptCaps.allowForceChargeWrite) "可写" else "禁写"}、" +
                "ISS后台=${if (ptCaps.issBackgroundAllowed) "开" else "关"}\n" +
                ptSvc.lastReasonSummary(),
        )
        actionPair(
            "重新本地采集（13s）",
            "云端辅助判型",
            leftPrimary = true,
            onLeft = {
                ptSvc.startLocalDetection(context, userInitiated = true) { d, _ ->
                    Toast.makeText(context, d.reason, Toast.LENGTH_LONG).show()
                    rebuildKeepScroll()
                }
                Toast.makeText(context, "已开始 13 秒本地信号采集…", Toast.LENGTH_SHORT).show()
            },
            onRight = {
                ptSvc.detectFromCloud(context) { d, _ ->
                    Toast.makeText(context, d.reason, Toast.LENGTH_LONG).show()
                    rebuildKeepScroll()
                }
                Toast.makeText(context, "正在请求云端判型…", Toast.LENGTH_SHORT).show()
            },
        )
        actionButton("清除判型（重置为未判定）", primary = false, danger = false, full = true) {
            val next = ptSvc.resetToUnknown(context)
            Toast.makeText(
                context,
                "已重置为${next.type.label}；重启桌面后可重新验证首启 13 秒判型与确认卡",
                Toast.LENGTH_LONG,
            ).show()
            rebuildKeepScroll()
        }

        section("车控快捷键")

        val panel = CarControlPanel(context, pal, prefs, scale = fScale)
        panel.onNotify = { msg ->
            Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
        }
        hostCol.addView(
            panel,
            LinearLayout.LayoutParams(-1, -2).also { it.topMargin = sc(6) },
        )

        section("下发通道")
        val io = com.cardesk.launcher.vehicle.leap.LeapIo.statusLine()
        kvRow(
            "授权与通道",
            io,
            ok = io.contains("设置✓"),
        )
        note(
            "灯光 / 场景模式 / 驾驶模式 / 童锁 / 回桌面走**系统广播**，不需要授权；" +
                "温度、风量、内循环、座椅这些写 `settings` 全局键，要先做一次「车控与车辆数据」授权" +
                "（设置 → 车辆信息，第一行按钮）。没授权时按键会提示「没有生效」，不会假装成功。"
        )
    }




    /**
     * 重建当前页并**保持滚动位置**。
     *
     * `select()` 会 `scrollTo(0, 0)` —— 在长页面上点一下控件就跳回顶部，
     * 等于每改一次都要重新往下滚一遍（氛围灯的灯珠数、字号页的档位都是这种场景）。
     */
    private fun rebuildKeepScroll() {
        val y = bodyScroll.scrollY
        select(selectedKey)
        bodyScroll.post { bodyScroll.scrollTo(0, y) }
    }

    companion object {
        // ------------------------------------------------ 壳层几何（设计板 s01）
        //
        // 画板实测（1920×1080）：导航 x=24..396（宽 372）、内容 x=420..1896、
        // 两块面板 y=64..1056，面板之间 24px 空隙。
        // 这些数只描述**设计坐标**，实际布局按 [Design.W]/[Design.H] 算，
        // 小屏（compact）时整体收紧。

        /** 浮层左右外边距。 */
        const val SHELL_SIDE = 24

        /** 浮层上边距（画板 64：上面留出状态栏那条）。 */
        const val SHELL_TOP = 64

        /** 浮层下边距。 */
        const val SHELL_BOTTOM = 24

        /** 两块面板之间的空隙。 */
        const val SHELL_GAP = 24

        /**
         * 暗罩 alpha：**26%**（画板口径 `rgba(0,0,0,.26)`）。
         *
         * 只用 alpha、RGB 取当前主题 `scrim`：
         * 日间是浅灰、夜间是深墨蓝 —— 同一个「26%」在两种主题下都对，
         * 也不用新增一个硬编码颜色。
         */
        const val SHELL_SCRIM_ALPHA = 66

        /** 左侧导航面板宽。 */
        const val NAV_W = 372

        /** 浮层圆角（设计令牌：浮层 28 / 卡片 24 / 行 18 / 胶囊 999）。 */
        const val PANEL_RADIUS = 28f

        /** 卡片圆角。 */
        const val CARD_RADIUS = 24f

        /** 行 / 值胶囊 / 按钮的圆角。 */
        const val ROW_RADIUS = 18f

        /** 动作按钮圆角（画板的白条与实底条都是 18，不是胶囊）。 */
        const val BUTTON_RADIUS = 18f

        /** 胶囊圆角。 */
        const val PILL = 999f

        /** 右栏内容区左右内边距（画板：标题 x=450 相对面板 30）。 */
        const val CONTENT_PAD = 30

        /** 正文滚动区起点（相对内容面板顶）：标题 28px 占掉上面这一条。 */
        const val BODY_TOP = 84

        /** 页标题字号（28）：画板 28px 粗体。 */
        const val TITLE_SIZE = 28f

        /** 分区标签字号（页内 section 标题：18/500 灰，与导航组标题 [NAV_LABEL] 同角色同号；低于 22 的行标题，层级清晰）。 */
        const val GROUP_LABEL = 18f

        /** 组标题行高。 */
        const val GROUP_LABEL_H = 24

        /** 组间间距（分区标题上方的留白，craft-floor：标题上留白大于下）。 */
        const val GROUP_GAP = 24

        /** 统一行高：包含行底那条 1px 分割线（画板 128）。 */
        const val ROW_H = 128

        /** s05 的「默认媒体源」行高（画板 ~62，是行内下拉而不是整块行）。 */
        const val MEDIA_DEFAULT_ROW_H = 62

        /**
         * 紧凑行高（画板 s02 按键增强 106 / 112、s07 轮播区 76、s11 右栏 78）。
         *
         * 这些页面的画板行高**不是 128**：s02 底部那块「按键通路」自检区
         * 之所以被面板裁掉，就是因为六行 128 把 884px 的视口撑爆了。
         * 按画板量出来的档位收窄，按钮才落回面板内（画板 y986..1025）。
         */
        const val ROW_H_COMPACT = 106

        /** 更紧凑的一档（s07 / s11 右栏，画板 76~78）。 */
        const val ROW_H_TIGHT = 78

        /** 媒体源浮层内容视图的标记（测试与 [hidePopup] 都靠它认）。 */
        const val MEDIA_POPUP_TAG = "settings_media_popup"

        /** 媒体源浮层宽度（画板 11：361，与 SourceMenuLayer 同值）。 */
        const val MEDIA_POPUP_W = 361

        /** 媒体源浮层高度（画板 11：625）。 */
        const val MEDIA_POPUP_H = 625

        /** 浮层标题行高（与 SourceMenuLayer 的 HEADER_H 一致）。 */
        const val MEDIA_POPUP_HEADER_H = 44

        /** 浮层每行高（与 SourceMenuLayer 的 ITEM_H 一致）。 */
        const val MEDIA_POPUP_ROW_H = 64

        /** 滑杆行标签宽度（s08/s11 两栏布局下给滑杆留出可拖长度）。 */
        const val SLIDER_LABEL_W = 220

        /** 滑杆行读数宽度（「100%」「24 px」这类 4~6 字）。 */
        const val SLIDER_READOUT_W = 110

        /** 两栏正文之间的横向空隙（画板 s08：左栏到 991、右栏起 1025）。 */
        const val COLUMN_GAP = 34

        /** s20：画板左栏 450..940（宽 490），两栏间隙 20。 */
        const val ADB_LEFT_W = 490
        const val ADB_COL_GAP = 20

        /** s08 左栏（卡片风格）栏宽：面板内 x450..991。 */
        const val CARD_STYLE_COL_W = 541

        /**
         * s08 右栏「一张卡一行」的行高（画板 56~57，取 62 放下 44 高的胶囊）。
         *
         * 这一栏要塞 2 行纯开关 + 6 行「档位 + 显示 + 开关」+ 卡片库，
         * 用 ROW_H=128 会直接顶出面板。
         */
        const val CARD_SLOT_ROW_H = 62

        /** s08「卡片库」里那两颗窄按钮的高度（画板 42；受 [BUTTON_PAD] 上下内边距约束取 56）。 */
        const val CARD_LIB_BTN_H = 56

        // ---- s02 按键增强 ------------------------------------------------------

        /** 顶部「启用按键增强」开关行（画板 93）。 */
        const val KEY_SWITCH_ROW_H = 96

        /** 一个键位行（画板 单击 112 / 双击 106 / 长按 106）。 */
        const val KEY_ROW_H = 104

        /** 「目标驾驶模式」那行（画板 113，多一行副标题）。 */
        const val KEY_MODE_ROW_H = 110

        // ---- s05 媒体源 --------------------------------------------------------

        /** 两列里左栏的宽度：画板胶囊右边缘在 x1135（正文左 450 ⇒ 685）。 */
        const val MEDIA_COL_W = 685

        /** 「语音接管」两栏里左栏的宽度（与媒体源同档，右栏留给导航与助手）。 */
        const val VOICE_LEFT_W = 685

        /** 一个来源行的高度（画板行距 59；胶囊 30 高，留上下呼吸）。 */
        const val MEDIA_ROW_H = 56

        // ---- s06 日夜模式 ------------------------------------------------------

        /** 三张「同步方式」卡片的高度（画板 y316..406 = 90，不是 96）。 */
        const val CARD_CHOICE_H = 90

        /** 卡片之间的横向空隙（画板 21）。 */
        const val CARD_CHOICE_GAP = 20

        // ---- s23 系统诊断 -------------------------------------------------------

        /** 一条「系统能力」行的高度（画板行距 ~56）。 */
        const val S23_CAP_ROW_H = 56

        // ---- s22 默认设置 -------------------------------------------------------

        /** 一行的高度（画板行距 ~96）与右对齐按钮高度。 */
        const val S22_ROW_H = 96
        const val S22_BTN_H = 48

        // ---- s09 歌词 ----------------------------------------------------------

        /** 左栏（首页中央歌词）栏宽：画板预览卡 x450..1068。 */
        const val LYRIC_COL_W = 618

        /** 歌词页两栏间距（画板 28）。 */
        const val LYRIC_COL_GAP = 28

        /** 歌词预览条高度（画板 618×175；留 180 让三行字放得下）。 */
        const val LYRIC_PREVIEW_H = 180

        // ---- s07 壁纸 ----------------------------------------------------------

        /** 左栏（当前 / 自定义壁纸）栏宽：面板内 x450..1048。 */
        const val WALLPAPER_COL_W = 598

        /** 当前壁纸大预览的高度（画板 561×333；按栏宽 598 等比取 330）。 */
        const val WALLPAPER_PREVIEW_H = 330

        /** 自定义壁纸那块框的高度（画板空框 318）。 */
        const val WALLPAPER_CUSTOM_BOX_H = 300

        /** 预设壁纸缩略图 / 名字行的高度（画板 107 + 19；右栏 3 行要放得下轮播和视频）。 */
        const val WALLPAPER_THUMB_H = 100
        const val WALLPAPER_THUMB_LABEL_H = 22

        // ---- s11 Dock 与导航栏 -------------------------------------------------

        /** 左栏（原车 Dock / 状态栏）栏宽：面板内 x450..1020。 */
        const val DOCK_COL_W = 570

        /** 右栏「槽位（N 项） + 编辑槽位」那一行的高度（画板 ~62）。 */
        const val DOCK_SLOT_ROW_H = 84

        /** 「编辑槽位」小按钮的高度（画板 42；受内边距约束取 48）。 */
        const val DOCK_SLOT_BTN_H = 48

        /** 行标题字号（设计规范 v3 `.row .l b`：22/500 主文字，与导航条目 [NAV_ITEM] 同角色同号；高于 18 的分区标签）。 */
        const val ROW_TITLE = 22f

        /** 行说明字号（画板 14 弱字）。 */
        const val ROW_SUB = 14f

        /** 行内右侧控件与标题之间至少留出的距离。 */
        const val ROW_CONTROL_GAP = 24

        /** 紧凑状态行高（画板 s20「当前状态」/ s23「系统能力」约 47）。 */
        const val KV_ROW_H = 48

        /** 选择行的标签列宽（「轮播间隔」这种 4 个字的标签要放得下）。 */
        const val CHIP_LABEL_W = 300

        /** 胶囊标签高度（画板 s05「已安装」约 30）。 */
        const val PILL_TAG_H = 30

        /** 胶囊标签字号。 */
        const val PILL_TAG_TEXT = 13f

        /** 胶囊标签底色透明度（同色 12%）。 */
        const val PILL_TAG_FILL_ALPHA = 0x1F

        /** 胶囊标签描边透明度（同色 20%）。 */
        const val PILL_TAG_STROKE_ALPHA = 0x33

        /** 并排按钮之间的横向空隙。 */
        const val BUTTON_GAP = 16

        // ---- 诊断日志（画板 s25）---------------------------------------------

        /** 左栏宽度：面板内 x450..1240（右栏「最近日志」起 x1273）。 */
        const val LOG_LEFT_W = 790
        val LOG_FILTER_MODES = listOf(
            com.cardesk.launcher.core.log.LogAnalyzer.FilterMode.ALL,
            com.cardesk.launcher.core.log.LogAnalyzer.FilterMode.ERROR,
            com.cardesk.launcher.core.log.LogAnalyzer.FilterMode.WARN_UP,
            com.cardesk.launcher.core.log.LogAnalyzer.FilterMode.ISSUES,
            com.cardesk.launcher.core.log.LogAnalyzer.FilterMode.SIGNAL,
        )
        const val LOG_FILTER_ISSUES_INDEX = 3
        const val LOG_SCAN_TAIL_LINES = 1500

        /** 日志级别那行 chips 的高度（画板 组标题下紧跟一行 chips，约 68）。 */
        const val LOG_CHIP_ROW_H = 68

        /** 日志页三枚横排按钮的高度（画板 50，取 56 兼顾点按）。 */
        const val LOG_BUTTON_H = 56

        /** 最近日志预览取多少行（画板右栏一屏约 20 行，取 40 可滚动看）。 */
        const val LOG_PREVIEW_LINES = 40

        /** 日志行内的时间字号 / 时间列宽。 */
        const val LOG_TIME_TEXT = 12f
        const val LOG_TIME_W = 66

        /** 级别徽标字号 / 尺寸 / 圆角。 */
        const val LOG_BADGE_TEXT = 11f
        const val LOG_BADGE_W = 18
        const val LOG_BADGE_H = 18
        const val BADGE_RADIUS = 5f

        /** 日志正文字号。 */
        const val LOG_BODY_TEXT = 13f

        /** 单条日志行高（含 1px 分隔线）。 */
        const val LOG_LINE_H = 26

        /** 导航内边距（画板选中胶囊距面板左右各 ~17）。 */
        const val NAV_PAD = 17

        /** 导航树起点（相对导航面板顶，与右栏标题上边距对齐）。 */
        const val TREE_TOP = 28

        /** 导航组标题字号（一级分组头，18/500 灰，退居「类别标签」；条目 22/500 才是可点项，18→22 差 ~22% 拉开层级）。 */
        const val NAV_LABEL = 18f

        /** 导航条目字号（二级条目，22/500，与组标题 18 拉开 ≥18% 字号差）。 */
        const val NAV_ITEM = 22f

        /** 导航组标题左边距（相对面板）。 */
        const val TREE_GROUP_X = NAV_PAD

        /** 导航条目左边距（相对面板）。 */
        const val TREE_ITEM_X = NAV_PAD

        /** 导航条目宽（面板宽 - 左右各 17）。 */
        const val TREE_ITEM_W = NAV_W - NAV_PAD * 2

        /** 导航条目行高（车机防误触热区 52px）。 */
        const val TREE_ITEM_H = 52

        /** 导航条目行距（52px 行高 + 6px 间距，避免相邻项粘连误触）。 */
        const val TREE_ITEM_STEP = 58

        /** 组标题 → 首条目间距。 */
        const val TREE_GROUP_STEP = 38

        /** 组尾 → 下一组组标题间距。 */
        const val TREE_GROUP_END = 22

        /** 按钮左右内边距（整行按钮的文字缩进）。 */
        const val BUTTON_PAD = 24


        /**
         * **说明行**（[note] 生成的 TextView）的标记 —— 测试用。
         *
         * ## 为什么要有这个
         *
         * 第150轮把设置页里啰嗦的功能描述、需求解释全删了，
         * 只留状态、风险警告、法律声明这几类。
         * 但「删掉」很容易，「别又加回来」很难 ——
         * 光看源码里的 [note] 调用没法一眼数清还剩哪些说明文字。
         *
         * 所以给说明行打个标记，测试顺着视图树就能把它们**挑出来**，
         * 一条一条对着白名单核。
         */
        val NOTE_MARK = Any()

        /**
         * **开关行副标题**的标记 —— 测试用，理由同 [NOTE_MARK]。
         *
         * 副标题也是「功能描述」的主要载体（`switchRow` 的第三个实参）。
         */
        val SUBTITLE_MARK = Any()

        // ------------------------------------------------ 下拉选择（第151轮）

        /**
         * 下拉行的「当前值」标记。
         *
         * 测试要能断言「媒体源那一行显示的确实是当前选中的来源」，
         * 所以这个 TextView 得能**从视图树里被认出来**。
         */
        val DROPDOWN_VALUE_MARK = Any()

        /** 下拉展开后的**每个选项**的标记。 */
        val DROPDOWN_OPTION_MARK = Any()

        /**
         * chip 分段控件的标记。
         *
         * 有了它，测试才能断言「媒体源页**已经没有** chip 行了」——
         * 否则「改回 chip 行」这种回退没人拦。
         */
        val CHIP_SEG_MARK = Any()

        /**
         * 操作按钮（[actionButton]）的标记。
         *
         * 第151轮用它守住「按钮底边要留间距」——
         * 之前按钮底边直接贴住下一行的标题，看着像压在上面。
         */
        val ACTION_BUTTON_MARK = Any()

        /**
         * 旧壳层的固定尺寸（PANEL_H / PANEL_LEFT / PANEL_TOP / LEFT_W / CONTENT_W /
         * TREE_VIEW_H）已随「两块玻璃面板铺满画板」一起删掉：
         * 现在尺寸全部按 [Design.W]/[Design.H] 现算，见 [build]。
         */

        /**
         * 「没有底色」的透明色。
         *
         * 未选中的分段项 / 导航条目**看起来**是「没有背景」，
         * 但颜色要渐变就得有一个能改颜色的 drawable 可改 ——
         * 所以背景**始终存在**，未选中时画成透明（等于没有）。
         */
        private const val TRANSPARENT = 0x00000000

        /** 方控桥接开关（本应用自有的开关位；用车机 SDK 的 SessionBridge）。 */
        const val KEY_BRIDGE_ENABLED = "session_bridge_enabled"

        /** 按键动作清单。 */
        val KEY_ACTION_LABELS: List<String> = listOf(
            "无", "切换驾驶模式", "360环影(开关)", "唤起语音助手", "打开应用", "执行自动任务",
        )

        /** 按键动作编码。 */
        val KEY_ACTION_VALUES: List<Int> = listOf(
            Prefs.ACTION_NONE,
            Prefs.ACTION_DRIVE_MODE,
            Prefs.ACTION_360_TOGGLE,
            Prefs.ACTION_VOICE_ASSIST,
            Prefs.ACTION_OPEN_APP,
            Prefs.ACTION_AUTOMATION,
        )
    }
}

/**
 * 画板 s01 的开关：**64×36** 胶囊轨道 + 28 白圆点。
 *
 * 尺寸按画板量出来的比例（行高 128 里开关占 36，视觉重量和 18px 标题配得上）；
 * 共享的 `ToggleSwitch` 是 76×44，在 128 的行里偏胖，所以这里单独画一个 ——
 * 交互不变（点一下切换）。
 *
 * 两态：
 * - 开：accent 实底 + 白圆点在右；
 * - 关：**40% 白**轨道 + 白圆点在左（日间白玻璃上 40% 白看不见，压到 12%，见 [OFF_ALPHA_DAY]）。
 *
 * ## 动效
 *
 * 圆点从一头滑到另一头（[MotionSpec.KNOB_DURATION] = 200ms），
 * 不是「啪」地瞬移过去 —— 瞬移的话用户会以为是两张不同的图，
 * 滑过去才知道「这是个开关」。
 * 按下时也有反馈（[MotionSpec.PRESS_SCALE_ICON]），
 * 否则「点开关」和「点普通文字」手感一样。
 */
private class BoardSwitch(context: Context) : View(context) {

    /** 开启时的强调色。 */
    var tint: Int = Skin.ACCENT

    /** 是否开启。 */
    var checked: Boolean = false
        set(value) {
            if (field == value) return
            field = value
            // 还没挂到窗口上时是**初始状态**，不是「切换」——
            // 那时候播动画就成了「打开设置页时开关自己滑了一下」。
            if (isAttachedToWindow) {
                animateKnob(value)
            } else {
                knobCx = if (value) ON_CX else OFF_CX
                invalidate()
            }
        }

    /**
     * 圆点当前的横坐标（动画中间态也用它）。
     *
     * 之前是在 [onDraw] 里按 [checked] 现算的 ——
     * 那样圆点只能瞬移，看不出它滑过去。记成字段才能画动画中间态。
     */
    private var knobCx = OFF_CX

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()

    init {
        isClickable = true
        // 按下也要有反馈，否则「点开关」和「点普通文字」手感一样。
        Motion.press(this, MotionSpec.PRESS_SCALE_ICON)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(SW, SH)
    }

    /** 切换开关。 */
    fun toggle() {
        checked = !checked
    }

    /**
     * 圆点滑到新位置。
     *
     * 和对话框里的 [com.cardesk.launcher.ui.dialogs.FlatSwitch] 同一套做法：
     * [Motion.animateProgress] 每帧给一个 0→1 的进度，圆点位置在两端之间插值。
     */
    private fun animateKnob(target: Boolean) {
        val from = knobCx
        val to = if (target) ON_CX else OFF_CX
        Motion.animateProgress(this, MotionSpec.KNOB_DURATION) { t ->
            knobCx = from + (to - from) * t
            invalidate()
        }
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        rect.set(0f, 0f, w, h)

        // —— 轨道 ——
        //
        // 开启：accent 实底（画板口径）。
        // 关闭：**40% 白**（画板口径）。但 40% 白落在日间的白色玻璃上等于看不见，
        // 所以「40% 白」只在夜间成立；日间取同一 token（`text`）的 12%，
        // 落在白底上正好是画板那种浅灰 —— 同一个规则、两个亮度档，不新增色值。
        paint.style = Paint.Style.FILL
        paint.color = if (checked) {
            tint
        } else {
            // 这里拿不到 Palette（BoardSwitch 是文件内的顶层类），
            // 所以直接对 `Skin.TEXT` 取 alpha —— 等价于 `Palette.withAlpha`。
            val base = Skin.TEXT
            Color.argb(
                if (Skin.isNight) OFF_ALPHA_NIGHT else OFF_ALPHA_DAY,
                Color.red(base),
                Color.green(base),
                Color.blue(base),
            )
        }
        canvas.drawRoundRect(rect, h / 2f, h / 2f, paint)
        // 描边**内缩 0.5**：1px 线压在边界上会有一半被裁掉，边缘看起来毛毛的。
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 1f
        paint.color = if (checked) tint else 0x00000000
        rect.inset(0.5f, 0.5f)
        canvas.drawRoundRect(rect, h / 2f, h / 2f, paint)
        rect.set(0f, 0f, w, h)

        // —— 圆点 ——
        // 白圆点在两种主题下都要读得出来（画板的开关圆点始终是白的）。
        paint.style = Paint.Style.FILL
        paint.color = 0xFFFFFFFF.toInt()
        canvas.drawCircle(knobCx, h / 2f, KNOB / 2f, paint)
    }

    companion object {
        /** 开关宽（设计 px）—— 画板行内开关约 64×36。 */
        const val SW = 64

        /** 开关高（设计 px）。 */
        const val SH = 36

        /** 圆点直径（设计 px）。 */
        const val KNOB = 28f

        /** 关闭态圆点圆心（设计 px）—— 轨道内留 4px。 */
        private const val OFF_CX = 4f + KNOB / 2f

        /** 开启态圆点圆心（设计 px）。 */
        private const val ON_CX = SW - 4f - KNOB / 2f

        /** 关闭态轨道的白度：夜间 40%（验收口径）。 */
        private const val OFF_ALPHA_NIGHT = 0x66

        /** 关闭态轨道的白度：日间 12%（40% 白在白玻璃上看不见，取同一 token 压暗）。 */
        private const val OFF_ALPHA_DAY = 0x1F
    }
}

