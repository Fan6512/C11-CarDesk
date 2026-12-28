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
