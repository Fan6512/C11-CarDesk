# reference/ 只读参考资料索引

本目录只放**小型、可入库**的参考样例；大体积 APK、反编译源码和 so 反汇编仍留在原位置，不复制进 Git 仓库（`.gitignore` 也已忽略 `*.apk`）。

## 已入库样例

### `flyscreen/MultipleScreen.json`
- 来源：`Zz高德飞屏版_9.5.0_纯净版_内嵌触摸.apk` 内 `assets/res/HmiRes/MultipleScreen.json`。
- 用途：飞屏 `InstrumentPannelLarge` 默认配置（`Screens.InstrumentPannelLarge` / `SurfaceConfigs` / `MapConfigs` / `RenderConfigs` / `UiConfigs`）。
- 真机运行时配置路径（在高德私有目录，需 shell/底座权限读取）：`/data/data/com.autonavi.amapauto/files/flyscreen/MultipleScreen.json`。
- 备份导出文件：`/sdcard/Download/AMap95/flyscreen-backup.json`（外层含 `MultipleScreen`、`MaskEnabled`、`MaskDay/MaskNight` base64、`DisplaySelection`）。

### `cpdash-themes/`（车迹助手内置主题样例）
从车迹助手 APK `assets/instrument_themes/` 原样提取，用于后续开发 `.cpdash` v1.16 渲染器时的**离线单元测试 / Robolectric 离屏渲染测试输入**。

> **版权说明**：以下 4 个主题样例的原始版权归「车迹助手」原作者所有，仅作为学习研究 `.cpdash` 开放格式兼容性时的测试参考输入，不用于商业用途；若原作者认为不妥请联系删除或替换为自绘样例。

| 文件 | 主题名 | 备注 |
| --- | --- | --- |
| `builtin_style_1.cpdash.json` | 蓝焰折线 | `schemaVersion=1`，`minEngineVersion=1.10` |
| `builtin_style_2.cpdash.json` | 全屏 2.5D HUD | 大量自定义 path / 渐变与 HUD 图层 |
| `builtin_style_3.cpdash.json` | 苹果精密双环 | 双环仪表参考，`mirror` 区域配合透明底 |
| `builtin_style_6.cpdash.json` | 奶油猫耳 · 治愈仪表 | 可爱风格图层与装饰样例 |

规范要点提醒（详见逆向报告与 `docs/01`）：
- 逻辑画布 **2048×768**，contain 等比缩放居中；`mirror` **只是告诉宿主在哪里留空给下方地图投屏窗**，渲染器本身不绘制地图。
- `tokens.dark/light` + `@token` 引用；`params` 支持 `select`/`bool` 与 `{{param.xxx}}`。
- 表达式 `Expr` 支持 `round/floor/ceil/abs/clamp/min/max/format/empty/notEmpty/if/cycle/lerpColor/withAlpha`；只有含 `cycle` 或时钟变量的表达式需要持续刷帧。
- 文件上限 3MB、单场景图层 ≤500、双场景 ≤1000、group 深度 ≤4、单图 ≤1MB 且仅 data URI。

## 不入库的原始只读来源（位于工作区根目录 `E:/零跑桌面/`）

| 路径 | 角色 | 状态 |
| --- | --- | --- |
| `CarDesk-源码-v2.0.92/` | 桌面本体上游源码 | **只读**（已完整复制进本仓库并打基线 tag `upstream-v2.0.92`） |
| `C11CarTool-main/` | C11Privilege 底座、ActiveLink 文档、CarTool 仪表让位与 `ThemeModel`/`Expr` 参考 | **只读** |
| `StradaOS-main/` | 选型对比参考（不采用为本体） | **只读** |
| `Zz高德飞屏版_9.5.0_纯净版_内嵌触摸.apk` | 高德 9.5 飞屏 + 悬浮 + `leapbridge` 触摸桥载体 | **只读**，大小 169,094,893 B，SHA256 `2fb9851fa7519f7394eed227d282a7a24e5f7abb42cf20182fd4e3af5de623a6` |
| `车迹助手仪表版.com.migu.car.music.apk` | 车迹助手（真实包名 `com.carpark.app`，文件名伪装为咪咕） | **只读**，大小 13,880,533 B，SHA256 `f592c7d65dc783819c4a9201d38fd8228eb4409ac2980d566713fb1f720688df` |
| `_analysis_out/` | 反编译 Java 源码、提取的 so、`llvm-objdump` 反汇编、字符串表 | 本地分析产物，不入库 |
| `纯电C11车机桌面架构与接口分析报告.md` | 第一轮完整逆向报告（根目录原件保留） | 副本已存于 `docs/reference/` |

## 重要外部接口速查

- **C11Privilege**：`http://127.0.0.1:8092`，每日 token = `"c11" + hex(FNV1a64(seed) XOR LE64(SHA256(seed)[0:8])).substring(2,14)`，其中 `seed = "c11suite|" + yyyyMMdd`。实现参考 `vehicle/leap/PrivilegeBridge.kt`。
- **高德内嵌触摸桥 `leapbridge`**：包名白名单 `com.paoda.launcher`、`com.cardesk.leapmotor`、`com.cardesk.launcher`（**只校验包名，不校验签名证书**）。**本项目主内嵌方案使用自建 VirtualDisplay + 通用触摸转发，不依赖该白名单**；只有选用 `leapbridge` 作可选加速通道时才涉及它。
- **高德标准广播**：接收 `AUTONAVI_STANDARD_BROADCAST_SEND`；发送 `AUTONAVI_STANDARD_BROADCAST_RECV`：日夜 `KEY_TYPE=10048`（`EXTRA_DAY_NIGHT_MODE`），能耗 `KEY_TYPE=13022`（我们主动发给高德包，与中控内嵌选哪家地图无关）。
