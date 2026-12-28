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

## 补齐工具后复核 · 2026-12-28

本节更新前文的工具状态。对同一 SHA-256 样本运行 REA 的 JADX 适配器 0.7.1、Apktool 3.0.3 和独立 JADX 1.5.7。全程离线静态检查样本，未安装、启动或连接车辆。

### 为什么 JADX 有 10 个类而 DEX 只有 8 个

REA 确认包名 com.carpark.app，版本 4.2.109（209），minSdk 26、targetSdk 33。空查询返回 10 个顶层类。独立 JADX 输出的 R.java 标明由 JADX 生成，DebugProbesKt.java 标明来自 DebugProbesKt.bin。其余恰好是上文列出的 8 个壳类。排除生成的 R.java 后，明文反编译结果未命中 InstrumentNavi、android.graphics.Canvas、onDraw(、WindowManager、DisplayManager、Kanzi 或 cpdash。不能据此推断运行时没有这些功能。

清单分别列出 ViceDisplayActivity、InstrumentNaviActivity 和 MiniMapNaviActivity。它们是不同的组件声明，没有证据将明文小地图脚本等同于仪表预览实现。Apktool 解码出 1,386 个文件，REA 返回 189 条默认字符串，其中 6 条对应车况投屏与地图投屏的按钮或提示。instrumentCardFadeTile 的直接子控件是两张图标、文字和占位间距，XML 未提供渐变参数。

### 遮罩的实际透明范围

用 System.Drawing 按 32 位 ARGB 解码后，按行读取每像素的 Alpha 字节。03、07、09、10、11、12、14、15 八张 instrument_mask 图片的完整像素摘要各不相同，但逐字节比较 Alpha 平面完全相等。共同 Alpha 平面的 SHA-256 为 `f64396c3ac0c70c2774f5a0f184cc2da787387386891b6379f22c463711fe160`。

- 每张 720 × 720，共 518,400 像素。完全透明 184,343，部分透明 258,033，完全不透明 76,024。两张日夜仪表背景则全部不透明。
- 左上为原点，0 表示透明、255 表示不透明。在 y=360 处，x=0、90、180、270、360 的值依次为 254、191、127、64、0。在 x=360 处，y=0、90、180、270 的值依次为 255、255、71、0。
- 图片本身呈现左侧和上侧渐隐。解码后的 XML 仅在 public.xml 中检出这些遮罩名称。未确认实际加载条件、缩放、朝向和叠放位置，不能把这组局部图片当成整屏模板。PR #16 的中央 72% 留空是 CarDesk 自己的布局选择。

### REA 证据索引

- inspect_android_package — `ev_3ba7e4e7a3c404e9085f3b0b28474ee79dfd8bce7191ba24f5074dd973752e91`
- search_android_classes — `ev_a5afdfec55899f7f5713787dfaf97be4b0d390c75b7ded5a7ce5319c4dd0b47a`
- decode_android_resources — `ev_38b2a5eaa6135facd8ae8dd520524e42abf07947781f56a0cf893ae3a7e20e2c`
