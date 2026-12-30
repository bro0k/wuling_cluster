# 宝骏云朵 EQ100 · XG10 实时遥测适配（实验）

已实现原车 UART 被动流解析和 10011 扩展映射，覆盖核心车况、里程、功率、车门灯光、胎压、辅助驾驶和弹窗。新增独立 veh10011 任务、Q100 NCM 接口和本机实时客户端。完成原厂代码仿真和协议回环。尚未部署至实车或接入显示驱动，无刷机包。不要使用其他车型固件。

详见 [实时接入、运行和验证](LIVE.md) 及 [原车 UART 字段表、采集工具与验证步骤](UART.md)。

## 单镜像软件台架

[构建与复测](BENCH.md) 使用单个 ARM ELF 运行原厂接收代码与 10011 任务。台架提供回调、调度和网络替身。原厂 USB 和 NCM 文件存在性分支均拒绝仅含 update.bin 的输入。单镜像资料包不作为升级包。

## 与上游云海适配的对应关系

对照 [PR #14](https://github.com/ccffee-jc/wuling_cluster/pull/14) 的车型分层，复用 Hub 和主题接口。云朵仍处于单镜像软件台架阶段。

| 模块 | EQ100 实现与验证范围 |
| --- | --- |
| 车型识别 | 使用 TargetRegistry 和 pkt11 完整软件号。手动选择仅供预览，不能把未知版本认作已验证固件。 |
| 车身通道 | 原厂 UART 接收代码 → 云朵字段映射 → veh10011 → XG10。Hub 可单独接收 10011，断连清除样本。 |
| 主题与导航 | 使用 `model:EQ100`、通用矢量车模、5 个门位和 8 个灯位。编辑器固定纯电预览。主题源需明确列出云朵才会在旧车型列表中增加它。 |
| 构建和测试 | `bench.py` 构建 ARM ELF，`test_unicorn_eq100.py` 复测原厂代码和发送任务，Android 使用同一条合成测试帧。 |
| 显示与分页 | 10010 仅有 HELLO 编码和 Hub 侧协议测试。未接入云朵原厂视频任务、首帧确认、截图、看门狗或实车分页。云海的五页循环、链接地址及其升级包不适用于云朵。 |

## 目标原厂底包

按 [云海目录约定](../f410s_yunhai/README.md) 使用本地 `orig_base/` 或 `EQ100_ORIG_BASE` 环境变量。云朵按单镜像打包，仅需 update.bin，不需要 MCU 文件。详见 [原厂镜像指纹、分区布局与打包说明](PACKAGING.md)。

在本车型目录运行以下命令生成单镜像目录与校验清单。最后一条命令可选，另行输出 `build/EQ100_Q10000600HA0140006_orig_base.zip`。它只归档原件，不含实验代码，不可刷写。

```sh
python3 inspect_eq100.py orig_base/update.bin
python3 build_base.py --single build/single/update --metadata build/single/EQ100_metadata.json
python3 build_base.py --archive
```

## 样本与边界

软件号 `Q10000600HA0140006`，UPDF 长度 18,344,320 字节，硬件标签全零。与 [同车型 SR 项目](https://github.com/dangweisheng/eq100-sr-instrument/tree/388e8a4) 中的原始镜像逐字节一致。样本匹配不代表在车版本一致。镜像不入库。

SR 案例的 10010 HELLO 用解码时间替代动画状态，且声明了没有配套发送任务的 10011。这个模块按 [XG10 v1](../../headunit_adapter/docs/XG10_PROTOCOL.md) 独立实现遥测编码。旧 SR 镜像不能通过更新车机应用补出车况。

## 运行检查

在仓库根目录使用 Python 3 和支持 C11 的本机编译器运行以下命令。

```sh
python3 vehicles/eq100_yunduo/inspect_eq100.py /path/to/update.bin
export EQ100_SR_C=/path/to/eq100-sr-instrument/instrument/src/vid10010_q100.c
python3 -m unittest discover -s vehicles/eq100_yunduo -v
cd headunit_adapter/android
gradle :core-protocol:testDebugUnitTest :app:testDebugUnitTest :app:assembleDebug
gradle :core-theme:testDebugUnitTest --tests '*CarSkinTest' --tests '*ContractTest'
```

将原厂 update.bin 放入本车型的 orig_base 目录，或设置 EQ100_ORIG_BASE 指向含该文件的目录。依赖见 [台架说明](BENCH.md)。未设置 EQ100_SR_C 时 discover 会跳过 5 项 ARM 测试。Android 需要 JDK 17、Android SDK 34 和 Gradle 8.7。完整主题回归使用 `gradle :core-theme:testDebugUnitTest`。

跨端样本 [eq100-body.hex](../../headunit_adapter/android/core-protocol/src/test/resources/eq100-body.hex) 来自合成 UART 输入。ARM 测试逐字节比较 TCP 首帧，Android 的 `eq100DecodesArmBenchFrame` 将这 204 字节回放给本地 10011 监听器，不连接 10010。应读到 71 km/h、D 挡、78%、326 km 和门灯字 0x2161，断开后无有效车况。该测试没有连接实车。

## 仪表侧接口

- 实时调用方使用 `eq100_veh10011_task` 管理连接、计数和时效。旧离线向量使用清零的 `eq100_stream`，保留原首帧标志。由调用方按同一单调毫秒时钟提供完整的标准化快照，建议每 10–20 ms 调用 `eq100_poll`。不得用旧数据更新采集时间。云朵原车两类载荷与标准协议布局不同，不能直接复制到 pkt10/pkt11。
- 10011 初次或变更推送，静止 1 秒心跳，收到拉取字节时将 requested 置真。输出含 20 字节帧头和 184 字节载荷。0 表示无可发送帧，拉取请求可保留至下一次有效采样。连续无效时应断开车况通道。发送失败需重连，不能沿用未发送成功的缓存。
- 当前保守限制为采样年龄不超过 50 ms。校验 EV、SOC、挡位、显示状态及 pkt11 偏移 0x18 的完整软件号。额外校验车速哨兵和续航显示范围。其他字段需由上游保证有效，包括灯位和胎压。未确认映射前不得接入实车。
- `eq100_hello` 只编码遥测阶段的 76 字节帧。启动状态仅接受真实 0/1，未知统计字段为零。仅在 10011 发送端确实可用时声明 0x11，否则 0x01。视频控制接入后须另行补齐真实 active_mode 和能力位。
- Hub 实验档案依赖完整软件号。仅有 HELLO 时不允许投屏。首版仅允许具备车况、主机门控与叠加能力的固件开启原厂界面叠加，禁用全屏替代。旧 SR 的 1 ms 耗时与布尔 1 在字节上无法区分，仍必须核对发送端。

## 下一阶段

用经授权的同版台架数据逐字段核实原车信号，确认接收回调时序并在目标环境验证 NCM 任务。验证断流、仅有 PING、单独断开 10011、仪表重启、告警优先、日夜切换和泊车恢复。尚未实车确认方向盘分页、车型灯表和显示回退，不列入已支持车型。
