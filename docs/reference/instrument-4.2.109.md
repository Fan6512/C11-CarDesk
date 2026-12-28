# 零跑车迹助手 4.2.109 仪表功能静态核查

样本为用户提供的 `零跑车迹助手-4.2.109.apk`，25,313,465 字节。
SHA-256 为 `dc2c8de4e771cb17160ea06954d9848ea263d20f19eada4cb89601239c6e2f66`。

## 方法与可复核证据

1. REA 的 `open_binary` 识别为 APK。用 `inspect_artifact` 检查归档清单，证据 ID 为 `ev_e950ec1fea98b8be3d18e014259745c6f71fc1c8f6a6345859ebe4049a9de718`，随后关闭目标。可见一个 classes.dex，未见明文 .cpdash.json 条目。
2. REA 的 `search_android_classes` 返回 capability_unavailable，当前未配置 REA_JADX_MCP_JAR。包内可见 assets/d_shell_data_001 和 lib/arm64-v8a/libcarpark_guard.so。未解包受保护代码，不能据公开字符串缺失推断功能不存在。
3. 用 Python zipfile 只读打开原包，在 AndroidManifest.xml、resources.arsc 和 classes.dex 中检查 UTF-8、UTF-16 字符串，检索 instrument、dashboard、cpdash、kanzi、仪表。以下是字符串命中，未执行 APK，未验证组件可启动性或调用关系。

| 位置 | 观察 | 可支持的判断 |
| --- | --- | --- |
| AndroidManifest.xml | com.carpark.app.ui.InstrumentNaviActivity、com.carpark.app.navi.instrument.SimilarWidgetProbeActivity | 有仪表导航相关组件名 |
| resources.arsc | 投车况到仪表、ic_app_instrument_cast_settings、bg_instrument_cast_hint | 有车况投射设置和提示 |
| resources.arsc | ic_instrument_style_rect、ic_instrument_style_round、bg_instrument_style_option | 存在矩形、圆形样式资源 |
| resources.arsc | instrument_dashboard_background_dark_720、instrument_dashboard_background_light_720、instrument_map_bg_dark_720、instrument_mask_03 | 存在日夜背景、地图和遮罩资源 |
| resources.arsc | ic_instrument_setting_ 前缀下有 battery、charge_range、average_energy、clock、distance、tire、lane、navi_card、speed_limit、fade | 有相关设置图标，无法确认车辆实际提供哪些信号 |

未确认主题导入、绘制协议、目标屏号、窗口层级、让位事件或实车效果。旧报告的四份 JSON 样例不能归因于这个版本。

本项目另参考 [C11CarTool](https://github.com/Mariobolo/C11CarTool) 本地副本的 docs/releases/C11CarTool-v0.8.0-rc.8.md 和 dashboards 目录，采用左右窄栏、中央透明的布局思路。独立绘制，不复制第三方代码、主题文件或图像。

## 深入核查 · 从资源名称追到布局声明

对同一 SHA-256 的样本用 Python zipfile、struct 解析 DEX 头、string_ids、type_ids 和 class_defs。REA 的 apktool 适配器未配置，改用本机 Android Build Tools 34.0.0 的 aapt。为兼容中文路径，在临时目录仅重打包清单、资源表和 XML，再用 dump --values resources 建立 ID 映射，dump xmltree 逐项核对。下列行号来自编译 XML 的行号字段。

### 可见代码范围

唯一明文 classes.dex 长 4,910,241 字节，204 个字符串、68 个类型、128 个方法引用、8 个类定义。定义均在 com.carpark.app.shell 下，分别为 Bootstrap、JniBridge、MainActivity、ProxyApplication、ProxyComponentFactory、a、b、c。方法引用数不等于已实现的方法数。未找到仪表 Activity 或预览 View 的类定义，不能从此 DEX 还原它们的绘制、投屏或生命周期。安装 JADX 也不会凭空补齐缺失的类。

AndroidManifest.xml 第 170 行的 InstrumentNaviActivity 声明为非导出、单任务、允许嵌入、不进入最近任务。第 190 行的 SimilarWidgetProbeActivity 是另一个组件。清单不能证明哪个是实际投屏入口。

### 仪表设置布局

layout/content_main_car_assist 对应 res/a11.xml。按控件 ID 核对如下。

| 行号 | 控件或区域 | 确认的声明 |
| --- | --- | --- |
| 284–328 | panelCarAssistInstrument、tvLinkVerdict、layoutLinkDots、instrumentNaviEmbeddedPreview | 初始隐藏的仪表区域，内含链路状态和 720 × 720 dp 的 InstrumentNaviEmbeddedPreviewView，旁边是外观设置区 |
| 339–372 | instrumentHostSelector | 高德、百度两个选择按钮。界面提示按地图分别记忆布局和外观，持久化机制未知 |
| 383–425 | radioGroupInstrumentNaviStyle | 矩形、圆形针对高德导航牌。圆形在 XML 中明确禁用且标为暂未开放，不能据图标推断已支持两套仪表主题 |
| 425–748 | btnInstrumentTune* 和 switchInstrument* | 每项各有调节按钮与开关。导航项为导航卡、到达信息、限速牌、车道信息。车况项为胎压、电量续航、行程时间、行程距离、平均能耗、充电后里程。充电后里程不能当作纯电剩余续航 |
| 564–596 | instrumentDarkModeTile、instrumentCardFadeTile | 自动、浅色、深色以及过渡设置。未确认切换依据与渐变算法 |
| 749–779 | btnNaviCastInstrument、btnNaviMirrorCast、btnInstrumentResetPositions、btnNaviCaptureInstrument | 车况和地图分别有开关文案，另有位置重置按钮。抓帧投屏入口初始隐藏，不能推断运行时开放 |

原包 PNG 头显示日夜仪表背景和 8 张 instrument_mask 系列图为 720 × 720 像素，日夜导航卡为 258 × 134 像素。预览控件的 dp、图片的像素与真实仪表分辨率是三个不同概念。

### 脚本与实现边界

明文 assets/minimap/index.html 中的 updateNavi 读取导航数据，转向路名缺失时回退到当前道路，路线剩余距离缺失时回退到当前路段距离。无有效车辆坐标时不更新车标，只有目的地时可将地图定位到目的地。没有找到该脚本与仪表预览类之间的调用证据，不能将其认定为仪表渲染器。

可借鉴的是预览和投屏分开、车况和地图分开控制。当前 CarDesk 只做车况层，沿用自己的信号可信度和副屏选择规则。未发现能证明该样本使用特定 WindowManager 类型、Kanzi 事件、固定 displayId 或 .cpdash 解析器的可读业务代码。
