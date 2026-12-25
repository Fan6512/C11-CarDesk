# 07 · 乐盯补盲助手 dex 融合（B 方案）评估与构建管线

> 对应分支/PR：`feat/blind-dex-merge` → `main`（Draft PR #4）。
> 所有改动按小步中文 commit 提交，任何一步出问题都可以单独 `git revert`，
> 且**普通 `app-debug.apk` 完全不受影响**（融合只是在其副本上做后处理，另出一个包）。

## 1. 目标与约束

- 用户要求：不要再出现「安装 / 查安装状态 / 版本 / 两次安装」，把车友公开分享的
  乐盯补盲助手（0.84-MOD92，`com.leaplay.blindassistant`，versionCode 530）
  **直接作为代码模块**并进桌面 APK，设置页只保留「打开 / 授权 / 取流方案」。
- 车机上的桌面包是**普通 debug 签名安装包**（非平台签名、无 `INSTALL_PACKAGES`），
  所以「首启静默安装」只能借 shell 通道；dex 融合则彻底绕开安装这一步。
- 乐盯原包不改（`app/src/main/assets/blind/leding.apk` 仅作融合输入，也可作为回滚后的
  旧「直接复用」路线继续使用）。
- 不复制/反编译源码入仓，只在构建期对 dex 做**文本级最小补丁**（可审计、可回滚）。

## 2. 乐盯原包结构（融合输入）

| 项 | 内容 |
| --- | --- |
| dex | 单个 `classes.dex`（dex 039，1170 个类：`com.leaplay.*`、`com.leapstare.*` + 338 个默认包类 `LeapStareHdControl*` / `n5` 等混淆类） |
| 资源 | `drawable-nodpi/blind_assistant_icon.png`、`arrow_green_left/right.png`；`style/AssistantDark`（parent `Theme.Material.NoActionBar`）、`style/AssistantLight`（parent `Theme.Material.Light.NoActionBar`）；`xml/wifi_adb_accessibility.xml`、`xml/leap_update_paths.xml` |
| 代码里的 R 引用 | 仅 4 处，且全部是 `sget` 读 `R$drawable.blind_assistant_icon` / `R$style.AssistantDark|Light` 字段（字段带常量值），因此只需改 `R$*.smali` 里的字段值，不必改调用点 |
| assets | `assets/compat/**`（windowbridge 伴随包，融合后不再使用）、`assets/c11-ring/around-ring-stream.jar`、`assets/about/**`、`assets/c10-sdk-*/**`（C10 用） |
| native | `lib/arm64-v8a/liblegacyais.so`（C10 用） |

## 3. 融合障碍审计（代码实证）

审计基于 jadx 还原源码（`C:/Users/Administrator/leding_tmp/src/sources`）与 baksmali 反汇编结果。

| 障碍 | 原实现 | 融合后问题 | 处理 |
| --- | --- | --- | --- |
| 自身身份 | `BuildConfig.APPLICATION_ID = "com.leaplay.blindassistant"`，`OwnPermissionCommand` / `LeapStareHdControl.STARE` / `EditionSession.ASSISTANT` 等 10 处 `const-string` + 2 处字段值 | 包名变成桌面 `com.cardesk.launcher`，自校验失败 | 全局把整串 `"com.leaplay.blindassistant"` 替换为桌面 applicationId（含字段值） |
| 组件名常量 | `"com.leaplay.blindassistant/com.leapstare.adbui.WifiAdbAccessibilityService"`（4 处）、`"com.leaplay.blindassistant/.MainActivity"`（3 处）、`"com.leaplay.blindassistant/com.leaplay.blindassistant.MainActivity"`（2 处） | 组件归属桌面包名 | 替换为 `<appId>/<类全名>` |
| provider authority | `hd-control-surface`、`camera-lease`、`c23-diagnostics` | 与独立安装的乐盯冲突（`INSTALL_FAILED_CONFLICTING_PROVIDER`） | 统一改为 `<appId>.blind.*`，dex 常量与 Manifest 同步改；`content://...hd-control-surface` 同步改 |
| 自定义权限 | 声明 `com.leaplay.blindassistant.permission.WINDOW_BRIDGE`（signature） | 与独立安装的乐盯签名不同 → `INSTALL_FAILED_DUPLICATE_PERMISSION` | **不声明**该权限（LegacyWindowBridge 已停用，无组件引用它） |
| windowbridge 伴随包 | `LegacyWindowBridge.trusted()` 校验 `com.leapmotor.leapstare.windowbridge` 与自身同签名；`required()` 为真时窗口宿主交给伴随包，否则 `host()` 返回 null | 融合后签名不可能与伴随包一致 → 窗口宿主不可用 | 把 `LegacyWindowBridge.required(Context)` 整体替换为 `const/4 v0,0; return v0`（恒 false），`host()` 走回本地 Activity/Presentation |
| 自更新 | `MainActivity.onCreate` 里 `updater.start()` 自动检查更新，`AppUpdateClient.validateApk` 校验下载包包名/签名 | 服务器返回的乐盯 APK 包名与桌面不同（校验会拒绝，不会覆盖），但会弹失败提示 | 把 `AssistantUpdate.start()` 整体替换为空实现（`return-void`），双保险 |
| 版本切换互斥 | `EditionSession` 检查另一版本 `com.leaplay.stare` 的 `content-lease` provider + `checkSignatures` | 未装完整版时 `installed()` 为 false → 直接放行；装了也因签名不符 `call()` 返回 null → 放行 | 不改逻辑（`ASSISTANT` 常量随全局替换更新） |
| `app_process` 侧工具 | `HdControlCommand` 以 `CLASSPATH=<sourceDir>` 启动默认包类 `LeapStareHdControl`，用 `getPackageName()` 拼状态文件路径；`LeapStareHdControl` 内硬编码 `com.leaplay.blindassistant` | `sourceDir` 变为桌面 APK（含 classes2.dex，ART 多 dex 可加载），包名不一致会导致状态文件/前台判定对不上 | `STARE`/`MAIN`/`topComponent` 常量随全局替换改为桌面 applicationId 与 `<appId>/com.leaplay.blindassistant.MainActivity` |
| 自启动 / 启动器入口 | Manifest 里 `MainActivity` 带 `MAIN/LAUNCHER`；`LeapAdbInstaller` 更新自身时用 `getLaunchIntentForPackage(self)` 找入口 | 融合后桌面会多出一个「乐盯补盲助手」图标 | 融合 Manifest 去掉 `LAUNCHER` intent-filter，由设置页显式 `ComponentName` 启动；同时 `getLaunchIntentForPackage(self)` 返回 null，使自更新在入口处再被拦一层 |
| 进程名 | `com.leapmotor.blindassistant.hmi/.rainright/...` 全局进程名 | 可能与独立版抢占同名进程 | 改为私有进程 `:hmi` / `:rainright` / `:rainleft2` / `:rainright2` |
| taskAffinity | `com.leaplay.blindassistant.clusterprobe/.clustervideo` | 可能与独立版共享任务栈 | 改为 `<appId>.blind.clusterprobe/.clustervideo` |
| 资源 ID | R 字段常量指向乐盯原资源 ID（0x7f01xxxx / 0x7f02xxxx） | 桌面资源表里 ID 不同 | 融合脚本从 CarDesk APK 的 `aapt2 dump resources` 查出 `drawable/blind_assistant_icon`、`style/AssistantDark`、`style/AssistantLight` 的新 ID，改写 `R$drawable.smali` / `R$style.smali` 字段值 |
| 权限 | `INTERNET/FOREGROUND_SERVICE/SYSTEM_ALERT_WINDOW/RECEIVE_BOOT_COMPLETED/WRITE_SECURE_SETTINGS` 桌面已有；新增 `HMI_UTILS_SERVICE`、`CAR_POWERTRAIN`、`com.leaplay.camera.permission.COORDINATE`；`<queries>` 8 个包 + stare provider；`uses-library android.car required=false` | 融合后权限按桌面包名授予（与独立版一样，signature 级权限 `pm grant` 可能被拒，失败无害） | 写入主 Manifest（见下） |
| 包名隔离导致的授权 | 桌面不能跨包复用权限 | 融合后乐盯代码与桌面同包 | `BlindAssistantPolicy.grantTarget(self, fused=true)` 返回桌面自身包名；无障碍组件改为 `<self>/com.leapstare.adbui.WifiAdbAccessibilityService` |

保留不变的字符串（内部协议/动作，改了反而会与 Manifest/对端不一致）：
`com.leaplay.blindassistant.IHmiBlindBridge(.Client)`、`com.leaplay.blindassistant.HdControlSurface.v1`、
`com.leaplay.blindassistant.action.BOOT_START`、`com.leaplay.blindassistant.BOOT_WIFI_GUIDE`、
`com.leaplay.blindassistant.permission.WINDOW_BRIDGE`（已无引用）。

## 4. 源码侧改动

### 4.1 资源（`app/src/main/res/`）
- `drawable-nodpi/blind_assistant_icon.png`、`arrow_green_left.png`、`arrow_green_right.png`（取自乐盯原包）
- `values/blind_assistant_styles.xml`：`AssistantDark` / `AssistantLight`（与乐盯原样式逐项一致）
- `xml/wifi_adb_accessibility.xml`、`xml/leap_update_paths.xml`（按 `aapt2 dump xmltree` 还原）

### 4.2 清单（`app/src/main/AndroidManifest.xml`）
- 权限：`com.leapmotor.hmiutils.HMI_UTILS_SERVICE`、`android.car.permission.CAR_POWERTRAIN`、`com.leaplay.camera.permission.COORDINATE`
- `<queries>`：乐盯原清单的 8 个包 + `com.leaplay.stare.camera-lease` provider
- `<application>` 内：`<uses-library android:name="android.car" android:required="false" />` + 乐盯全部组件
  （2 个 activity 之外：`MainActivity`、`D19OemReceiverProbeActivity`(disabled)、`ReadOnlySurfaceActivity`、
  `ClusterProbeActivity`/`ClusterVideoActivity`(非导出、透明主题)；5 个 service 桥 + `AssistantService`(前台 mediaPlayback)、
  `WifiAdbAccessibilityService`、`OemHdCaptureService`(VpnService)、`LegacyAisCaptureService`、`BootDockTraceService`(disabled)；
  4 个 receiver；3 个 provider）
- provider authority 一律 `${applicationId}.blind.*`；进程名私有化；`MainActivity` 去 LAUNCHER 过滤器
- 未融合的普通构建里这些类不存在，但组件全部 `exported=false` / `enabled=false` / 无 intent-filter
  或需系统权限，不会被拉起；`MainActivity` 只有设置页显式启动才用得到。

### 4.3 融合脚本（`scripts/fuse-blind-dex.py`，Python 3 标准库）
1. 从 CarDesk APK 的 badging 读 applicationId，从 `aapt2 dump resources` 读 3 个资源新 ID；
2. 取乐盯 APK 的 `classes.dex`，用 baksmali 2.5.2 反汇编；
3. 打补丁（第 3 节表格里的字符串替换、R 字段改写、两个方法置空），自检不允许残留旧身份串；
4. smali 2.5.2 重新组装 dex；
5. 复制 CarDesk APK 条目（去掉旧 `META-INF` 签名）→ 注入下一个空闲 `classesN.dex` →
   注入乐盯 `assets/**` 与 `lib/arm64-v8a/liblegacyais.so`（`assets` 重名直接报错）；
6. `zipalign -p -f 4` → `apksigner` 用 `~/.android/debug.keystore`（缺失会自动 `keytool` 生成）重签名 → `verify`；
7. 输出包名、dex 列表、大小、sha256；任何一步失败非零退出。

smali/baksmali 及依赖 jar 自动下载到 `tools/smali-lib/`（已 gitignore），Maven Central 失败时回退阿里云镜像。

### 4.4 CI（`.github/workflows/android-build.yml`）
- 新增 `pull_request: branches: [main]` 触发：PR #4 每次推送都会跑编译 + 纯 JVM 单测；
- `assembleDebug` 后新增步骤运行融合脚本，产出
  `app/build/outputs/blind-fused/CarDesk-debug-blindfused.apk`；
- 上传 artifact：`C11EVDesk-debug-apk`（普通包，保持原样）与 `C11EVDesk-debug-blindfused-apk`（融合包）。

### 4.5 设置页 / 接入层（运行时识别，不靠编译开关）
- `BlindAssistant.isFused(context)`：`Class.forName("com.leaplay.blindassistant.MainActivity")` 能否找到；
- 融合包下「设置 → 盲区补盲」隐藏「安装状态 / 版本号 / 内置安装包 / 安装更新」，改为
  「接入方式：已内置（dex 融合）」+ 单按钮「打开乐盯补盲助手」（显式 `ComponentName(self, MainActivity)`）；
- 「一键授权」在融合包下把权限直接授予桌面自身（`BlindAssistantPolicy.grantTarget`），
  无障碍组件用 `a11yComponent(self)`；`ensureProvisioned` 融合包分支跳过安装、仅补授一次权限；
- 普通包仍走原来的「内置 APK + 静默安装 + 跨包代授权」逻辑，互不影响。

## 5. 回滚与排查

- **整包回滚**：`git revert` 本 PR 的提交（或直接使用 `main` 的构建产物）；普通包不含乐盯 dex，
  设置页自动落回旧 UI。
- **只关融合**：不跑 `scripts/fuse-blind-dex.py`（CI 里删掉该步骤即可），源码侧 Manifest/资源/设置页
  改动无害，桌面照常编译运行。
- **单独回滚某类补丁**：脚本里每类补丁独立成段（字符串替换表 / R 字段 / 两个方法置空），
  改回即可重新出包。
- **本地复现**：
  ```bash
  python3 scripts/fuse-blind-dex.py \
    --car-apk app/build/outputs/apk/debug/app-debug.apk \
    --leding-apk app/src/main/assets/blind/leding.apk \
    --out app/build/outputs/blind-fused/CarDesk-debug-blindfused.apk
  ```
  Windows 本机无 JDK17 时可直接对任意已签名 APK 冒烟测试（脚本已用合成 APK 验证过：
  baksmali→补丁→smali→注入→zipalign→apksigner→verify 全链路通过）。

## 6. 已知限制 / 待实车确认

1. **未在实车验证**：CI 只能保证「能编译、能打融合包、签名校验通过」；相机取流、悬浮窗、
   环影读取、飞屏/仪表联动需装到 C11 实车确认。
2. **`app_process` 侧 `LeapStareHdControl`** 依赖 `CLASSPATH=<APK>` 加载 classes2.dex 的默认包类；
   ART 多 dex 理论支持，若实车报 `ClassNotFoundException`，可把乐盯 dex 用 D8/dexmerge 合入主 dex，
   或保留 shell 通道降级路径。
3. **`LegacyWindowBridge` 被强制停用**：若某车型/固件原本依赖 windowbridge 伴随包承载仪表窗口，
   融合包会退回乐盯内置的本地窗口类；若实测该路径异常，再评估对 `host()`/`trusted()` 做更细的补丁。
4. **`WifiAdbAccessibilityService` 无障碍组件名随桌面包名**：若车机侧/用户脚本里写死了
   `com.leaplay.blindassistant/...` 需改为 `com.cardesk.launcher/...`（设置页展示的状态读的是新组件）。
5. **签名权限**：`CAR_POWERTRAIN`、`HMI_UTILS_SERVICE` 在普通 debug 签名下 `pm grant` 仍可能失败
   （与独立安装乐盯表现一致，代码有降级）。
6. **与独立版乐盯共存**：authority/权限已避开冲突，可安装共存，但相机/环影取流会互相抢占；
   建议卸载独立版。
7. **`assets/blind/leding.apk` 仍随包**（3.5 MB）：既作融合输入也保留旧路线回滚能力；
   确认融合稳定后可在后续提交里从打包排除。

## 7. 验证记录

### 7.1 本地冒烟（无 JDK17 / 平台 30，用合成 APK 代替 CarDesk）
- 用 build-tools 的 `aapt2` 合成一个 `com.cardesk.launcher` 最小 APK（含图标/样式/xml 资源，
  并故意加占位资源让 `blind_assistant_icon` 的 ID 偏移到 `0x7f010001`），再用
  `scripts/fuse-blind-dex.py` 走完整链路：
  - 补丁统计：字符串替换 29 处、R 字段 3 个、改动文件 16 个、两个方法置空；
  - 输出 APK `apksigner verify` 通过；baksmali 复查：R 字段已改为 `0x7f010001`，
    `BuildConfig.APPLICATION_ID = com.cardesk.launcher`，`required()` 为恒 false，
    `AssistantUpdate.start()` 为空实现，authority/组件名替换正确，旧身份串无残留。

### 7.2 GitHub Actions（run 51718523313，commit `5785af3`，PR #4）
- `Run pure JVM unit tests` ✅（含新增 `BlindAssistantPolicyTest` 融合授权用例）
- `Assemble debug APK` ✅（新增清单/资源通过 manifest merger 与 aapt2 链接）
- `Fuse Leding blind-assistant dex into debug APK` ✅
- 产物 artifact：
  - `C11EVDesk-debug-apk`：8.05 MB（普通包，未变）
  - `C11EVDesk-debug-blindfused-apk`：9.71 MB（融合包）
- 下载融合包复核：
  - 包名 `com.cardesk.launcher`（versionCode 4478 / 2.0.92），唯一 `launchable-activity`
    仍是 `com.cardesk.launcher.MainActivity`（乐盯 MainActivity 不再出现在桌面图标）；
  - CarDesk 原有 16 个 dex（`classes.dex` ~ `classes16.dex`），乐盯补丁 dex 注入为
    `classes17.dex`（2,035,436 字节）；
  - 资源 ID：`drawable/blind_assistant_icon = 0x7f010002`、`style/AssistantDark = 0x7f050001`、
    `style/AssistantLight = 0x7f050002`，与 `classes17.dex` 里 `R$drawable` / `R$style`
    字段值逐一吻合；
  - 合并清单里 provider authority 为 `com.cardesk.launcher.blind.hd-control-surface` /
    `.blind.camera-lease` / `.blind.c23-diagnostics`，`<queries>` 与 `uses-library android.car` 已合入；
  - `apksigner verify`：v2/v3 签名校验通过。
- 仍需实车确认项见第 6 节。
