# EQ100 单镜像软件台架

本包用于离线仿真，不能作为车载升级包。不要将 ELF 改名为 update.bin 或放入车辆更新目录。原厂 UPDF 按原字节嵌在 ELF 的非加载数据段，未写入回调、网络任务或改动升级检查。镜像含用户提供的固件，仅供本地使用。

## 复测

在解压后的包根目录运行。Python 3 环境需安装 unicorn 和 pyelftools，已验证版本为 2.1.4 和 0.33。无需连接车辆、下载固件或提供 SR 源码。程序仅在本机回环接口使用临时端口。

```sh
python3 -m pip install unicorn==2.1.4 pyelftools==0.33
python3 vehicles/eq100_yunduo/bench.py EQ100_10011_bench.elf
```

运行成功输出 JSON 并以 0 退出。将 sha256 与 report.json 核对。检查通过仅代表测试场景符合预期，flashable 和 hardware_tested 均应为 false。不要使用 Python 优化模式运行。

## 证据边界

- 同一个 ARM 仿真实例加载原厂 UART 和显示代码及独立编译的遥测代码。测试环境在原厂缓存复制时提供回调，ARM 代码执行原始复制和实时采集。没有以 Python 在两个模拟器之间搬运 UART 载荷。
- 使用合成 UART 帧、模拟任务调度、系统时间、堆和网络接口，发送内容经本机真实 TCP 回环校验。控制显示的能力保持关闭。未运行完整上电引导、真实 FreeRTOS 调度、USB 网络或实物仪表。
- 升级文件检查单独运行原厂的 USB 和 NCM 条件分支，以测试替身提供文件查找结果，覆盖无文件、仅主镜像、仅 MCU、两文件四组组合。仅主镜像时两条路径都走到拒绝分支。两文件存在只代表通过文件存在性判断，未验证其内容、版本或安装结果。仿真停在安装前。
- 实验使用的两个仪表编号为 26130026 和 8450555，原厂回退软件号 Q10000600HA0140006。实车版本、实际帧长、调度余量、恢复路径仍未确认。

## 在源码仓库重建

在车辆目录执行。需要已核对的原始 update.bin、本地 SR 388e8a4 源码以及 ziglang 0.17.1。输出路径须为新文件。预构建复测包无需执行此步骤。

```sh
python3 bench.py build/EQ100_10011_bench.elf --build orig_base/update.bin /path/to/eq100-sr-instrument/instrument/src/vid10010_q100.c --report build/bench-report.json
```

该 ELF 的验证入口由 bench.py 加载。不要当作本机命令直接执行。仓库不包含用户的原厂镜像或编译产物。
