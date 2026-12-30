# 宝骏云朵 EQ100 · XG10 实时遥测适配（实验）

已实现原车 UART 被动流解析和 10011 扩展映射，覆盖核心车况、里程、功率、车门灯光、胎压、辅助驾驶和弹窗。新增独立 veh10011 任务、Q100 NCM 接口和本机实时客户端。完成原厂代码仿真和协议回环。尚未部署至实车或接入显示驱动，无刷机包。不要使用其他车型固件。

详见 [实时接入、运行和验证](LIVE.md) 及 [原车 UART 字段表、采集工具与验证步骤](UART.md)。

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
python3 vehicles/eq100_yunduo/test_xg10.py
cd headunit_adapter/android
gradle :core-protocol:testDebugUnitTest
```

前两项分别只读检查已知样本、编译临时动态库并与模拟器逐字节对照。最后一项需要 Android SDK 和 Gradle，覆盖 Hub 双端口回环、车型冲突、异常值和恢复。合成车况只用于测试。

## 仪表侧接口

- 实时调用方使用 `eq100_veh10011_task` 管理连接、计数和时效。旧离线向量使用清零的 `eq100_stream`，保留原首帧标志。由调用方按同一单调毫秒时钟提供完整的标准化快照，建议每 10–20 ms 调用 `eq100_poll`。不得用旧数据更新采集时间。云朵原车两类载荷与标准协议布局不同，不能直接复制到 pkt10/pkt11。
- 10011 初次或变更推送，静止 1 秒心跳，收到拉取字节时将 requested 置真。输出含 20 字节帧头和 184 字节载荷。0 表示无可发送帧，拉取请求可保留至下一次有效采样。连续无效时应断开车况通道。发送失败需重连，不能沿用未发送成功的缓存。
- 当前保守限制为采样年龄不超过 50 ms。校验 EV、SOC、挡位、显示状态及 pkt11 偏移 0x18 的完整软件号。额外校验车速哨兵和续航显示范围。其他字段需由上游保证有效，包括灯位和胎压。未确认映射前不得接入实车。
- `eq100_hello` 只编码遥测阶段的 76 字节帧。启动状态仅接受真实 0/1，未知统计字段为零。仅在 10011 发送端确实可用时声明 0x11，否则 0x01。视频控制接入后须另行补齐真实 active_mode 和能力位。
- Hub 实验档案依赖完整软件号。仅有 HELLO 时不允许投屏。首版仅允许具备车况、主机门控与叠加能力的固件开启原厂界面叠加，禁用全屏替代。旧 SR 的 1 ms 耗时与布尔 1 在字节上无法区分，仍必须核对发送端。

## 下一阶段

用经授权的同版台架数据逐字段核实原车信号，确认接收回调时序并在目标环境验证 NCM 任务。验证断流、仅有 PING、单独断开 10011、仪表重启、告警优先、日夜切换和泊车恢复。尚未实车确认方向盘分页、车型灯表和显示回退，不列入已支持车型。
