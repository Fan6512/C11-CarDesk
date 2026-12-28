# 基座作为桌面的只读信息源

研究基线为 CarDesk `0714dc3` 和 [C11CarTool 3d99a237](https://github.com/Mariobolo/C11CarTool/tree/3d99a237e7f28d1deb3317a28f960cb423ed6d1d)。只依据公开源码和合成数据。群友安装的 APK、固件、相机并发能力、实际延时均未核验。

## 先区分数据和画面

| 软件需要的信息 | 上游提供的内容 | 桌面使用边界 |
|---|---|---|
| 车速 | `telemetry.vehicle` 中的 speed，快照有 speedMs | 通过现有 PrivilegeLiveSchema 后只作显示候选。保留本地优先和参考值标记。零速和小于 1 的值不能推断停车 |
| 挡位 | `signal.gear` 与 telemetry.gear，快照有 gearMs | 只接受两处一致的 P/R/N/D。1110 的数字枚举不映射，不作行车判断 |
| 转向 | `signal.turn` 的 left、right、hazard、off 和 turnMs | 只作观察。它由左右开关和双闪组合而成，任一源更新都可能刷新组合时间。不能证明两个输入都新鲜，也不能代替实际灯闪烁边沿 |
| 方向盘、门锁 | steeringAngle、locked 有字段年龄 | 转角仅作参考，方向和单位待实车核对。门锁暂不接入 |
| 电量、续航、功率等 | 遥测可能携带值，当前快照没有对应独立年龄 | 不用整帧时间刷新字段，不替换本地及云端既有策略 |
| 左右实时视频 | SSE 没有视频载荷。基座 /api/record 管理录像片段、容量和清理 | 不作为 BlindSourcePlan 可用源，不触发取流、窗口或车辆动作 |

## 订阅协议

[PrivilegeWebServer](https://github.com/Mariobolo/C11CarTool/blob/3d99a237e7f28d1deb3317a28f960cb423ed6d1d/apps/C11Privilege/app/src/main/java/com/c11/cartool/PrivilegeWebServer.java) 接受本机连接。[ActiveLinkManager](https://github.com/Mariobolo/C11CarTool/blob/3d99a237e7f28d1deb3317a28f960cb423ed6d1d/apps/C11Privilege/app/src/main/java/com/c11/cartool/link/ActiveLinkManager.java) 管理租约、队列、重放和遥测合并。[VehicleSignalNormalizer](https://github.com/Mariobolo/C11CarTool/blob/3d99a237e7f28d1deb3317a28f960cb423ed6d1d/apps/C11Privilege/app/src/main/java/com/c11/cartool/link/VehicleSignalNormalizer.java) 负责信号解释。

1. 使用独立客户端标识。向 /api/link/register 提交经过认证的订阅，同 appId 的重复新注册可能替换旧连接。注册成功可能让基座启动采集进程，即使只订阅也有运行开销。桌面只需要 edge 模式的 signal.turn、signal.gear 和 continuous 模式的 telemetry.vehicle 指定字段。不要注册控制回调。
2. 检查协议 c11-link/1。凭据仅保留在内存，禁止记录完整 URL、会话或原始响应。限定 127.0.0.1:8092，禁用重定向。GET /api/link/stream 使用 SSE，空行分帧，注释心跳不算采样。默认租约 60 秒、建议 15 秒续租，以实际返回值为准。原会话续租，过期后退避再注册，结束时注销。
3. hello.signals 没有年龄。hello.latestSeq 是连接前水位，hello.seq 自身也占序号。只有 event 可用 lastSeq 续传，断流期间的历史事件不能当成新动作。epoch 改变需丢弃旧游标。订阅过滤和其他帧都会导致序号跳跃。telemetry 按速率合并并覆盖待发旧帧，ts 是发送时间。
4. 事件只提示可能变化。合并通知后读取 /api/state?source=live，用已有逐字段校验。观测时刻按快照 ts 减字段年龄计算，再扣除传输耗时判断是否过期。上游分别读取值和年龄，缺乏原子采样保证。不要用于控制。离线、拒绝或无效时保留本地和已有轮询，不因心跳或重连延长有效期。

## 补盲的证据和缺口

[C11Dvr 清单](https://github.com/Mariobolo/C11CarTool/blob/3d99a237e7f28d1deb3317a28f960cb423ed6d1d/apps/C11Dvr/app/src/main/AndroidManifest.xml) 中 BevActivity 和 RecordService 均为 exported=false，清单的旧注释不能代表实际属性。[BevActivity](https://github.com/Mariobolo/C11CarTool/blob/3d99a237e7f28d1deb3317a28f960cb423ed6d1d/apps/C11Dvr/app/src/main/java/com/c11/dvr/avm/BevActivity.java) 在 DVR 进程内接收 QCarCam 四路 JNI 帧，包括左右两路。能在该进程取帧，仍不足以证明存在给其他应用使用的实时接口。

当前桌面的旧款左右推流和 05190955 只读环形缓冲继续按原固件规则选择。确认群友版本需要记录基座与 DVR 版本、车机固件、显示画面的应用包名、是否有公开只读视频接口和帧格式。只在驻车条件下核对左右对应、首帧耗时、画面冻结、切入原厂倒车和环视时的资源释放。未知版本保持不可用，不做摄像头抢占。

## 如何判断更高效

相同固件、车况与前台时长下对比原 3 秒采集、订阅加快照核验。分别记录每分钟快照请求量、有效值变化到显示的 p50/p95、CPU、唤醒次数、过期比例、断线回退和恢复时间。额外订阅可能增加负载，未测量前不宣称节能。一个桌面进程只需一份数据，由 VehicleSignalHub 分发，基座仍独立安装运行。

## 合成消息回放与桌面回归

离线用 JDK 17 直接运行本机只读 C11CarTool 副本中的纯 Java 类，没有连接 HTTP 服务或真实车辆。ActiveLinkManager 的 Git blob 与上述上游提交相同，VehicleSignalNormalizer 是本地版本，未将其等同于最新 APK。

| 类 | 实测 Git blob |
|---|---|
| ActiveLinkManager | 518cab1b722024835fab94b25b4a887f5de1c307 |
| VehicleSignalNormalizer | 39dd3afa7d7b9d85e5fa74110981026eeae5f818 |
| MiniJson | 8fcc8748494b9359af227827730f4996dd8f1d3b |

- 在独立内存会话订阅 signal.turn 和只含 speed 的 5 Hz telemetry.vehicle。合成左右开关变化，依次收到 left、hazard、right、off。
- 提交 speed=42，250 ms 后只更新 steeringAngle。两个遥测帧的 data 相同，后一个帧的 ts 更新，而 telemetryFieldUpdatedAt("speed") 保持不变。只过滤订阅字段仍会重复收到旧值，不能靠发送时间判断车速新鲜。
- 续租成功。断开后发布转向事件，携最后一个 event 游标重连。收到的重放事件序号比新 hello.seq 小，比旧游标大。注销后旧会话无法再次连接。

桌面侧运行 `./gradlew :app:testDebugUnitTest --tests com.cardesk.launcher.vehicle.signal.PrivilegeLiveSchemaTest`。回归用例拒绝把遥测帧和转向事件当成快照，通过带 speedMs 的快照核验同一车速不会续期、不会成为控制输入。

## 桌面实现

基座仍单独安装。车辆页的“基座参考”显示转向开关和方向盘转角，超过 4 秒或快照失效显示占位符。上游解析失败可能返回零，正中零度也显示 `--`。不替代原车转向灯，不参与补盲或车控。

桌面可见且探测在线时，VehicleSignalHub 建立一条 ActiveLink 连接。订阅转向、挡位事件和 1 Hz 车速、转角。首次握手、有效事件或遥测变化只通知原采集线程，每个 3 秒周期最多加读一次快照。诊断摘要显示订阅状态。离开前台后，读取线程在下一行或超时时退出并尝试注销，空闲时通常等到 10 秒心跳，读取超时为 13 秒。连接失败退避 30 秒，原轮询继续。

PrivilegeStreamTest 使用模拟 HTTP 响应验证会话、续租、重复通知、拒绝连接、后台退出和断流。尚未验证实车 HTTP 认证、后台切换、丢包恢复、视频和性能。
