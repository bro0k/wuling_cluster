# 宝骏云朵 EQ100 原厂镜像与打包说明

**这是原厂资料归档，不可作为车机升级包使用。** 当前原件为单独的仪表主镜像。归档保留原始字节，没有注入 10011 任务，也未验证黑屏后的恢复路径。

## 目标原厂底包

| 项目 | 核对值 |
|---|---|
| 车型、仪表软件号 | 宝骏云朵 EQ100 · Q10000600HA0140006 |
| update.bin | 18,344,320 字节，UPDF，3 个分区 |
| MD5 | `1a6202c18426bebf611ea40c386630f5` |
| SHA-256 | `e799d36d3573a05572fc411b1c8674d181ddfad5c7e4d14d9cc5250e3bd5a884` |
| CRC-32/MPEG-2 | `0xA088A2A2`，计算时清零头部 CRC 字段 |
| UPDF 硬件标签 | 8 字节全零，无法凭此确认硬件兼容性 |
| 主程序 fw_sz | `0x0027B7AB` |

MD5 与 SHA-256 用于比对已有样本。镜像匹配不证明车辆当前版本一致。Q10000600HA0140006 是仪表软件号，不能据此推导升级配置中的 targetVersion。

## 原始镜像布局

偏移相对 update.bin 文件起点，结束偏移不含在区间内。

| 内容 | 起点 | 结束 | 长度 |
|---|---|---|---|
| 主程序 | 0x040000 | 0x2BB7AB | 0x27B7AB |
| BANI | 0x3C0000 | 0x475C90 | 0x0B5C90 |
| ROMA | 0x4C0000 | 0x117E980 | 0xCBE980 |

## 云朵单镜像打包

本工程按 EQ100 单镜像方案生成资料包，只需要已核对的 update.bin，不依赖 mcuapp.bin，也不添加 MCU 占位文件。以下命令从本车型目录执行，输出目录须为新路径。

```sh
python3 build_base.py --single build/single/update --metadata build/single/EQ100_metadata.json
python3 build_base.py --base build/single/update
```

```text
build/single/
├── EQ100_metadata.json
└── update/
    ├── instrument.zip
    │   └── update.bin
    └── md5.txt
```

md5.txt 是实际生成的 instrument.zip 的大写 MD5，32 字节，无换行。清单单独保存原件指纹、仪表编号和回退软件号。未生成无法确认的 instrument_versions.txt、update_config.txt。[软件台架](BENCH.md) 运行原厂文件存在性分支，USB 和 NCM 在只有 update.bin 时均拒绝继续。没有集成实验遥测任务。

## 云海与云朵的资料差异

[云海工程](https://github.com/bro0k/wuling_cluster/tree/feat/eq100-yunduo/vehicles/f410s_yunhai) 的 orig_base/ 从本地读取原厂升级目录。其 prebuilt/F410S_vid10010_v110.zip 是云海 V1.10 改版产物，原厂基线为 V1.09。外层 ZIP 的目录结构如下。

```text
update/
├── instrument.zip
│   ├── update.bin
│   └── mcuapp.bin
├── instrument_versions.txt
├── md5.txt
└── update_config.txt
```

上述结构仅说明云海既有包。云朵单镜像模式不沿用云海 MCU、版本清单或配置。

## 校验下载归档

将资料 ZIP 解压到独立目录，在含 SHA256SUMS 的目录运行以下命令。单镜像包可另用第二条命令检查，Windows 用户可先解压 instrument.zip 再核对 update.bin。Windows 可用 PowerShell 的 Get-FileHash 对照上表。

```sh
shasum -a 256 -c SHA256SUMS
python3 -m zipfile -t update/instrument.zip
```

```powershell
Get-FileHash .\update.bin -Algorithm SHA256
```

## 本地归档与打包命令

在仓库 vehicles/eq100_yunduo/ 运行，依赖 Python 3 标准库。原件和生成物不入库。默认输入为 orig_base/update.bin，也可把 EQ100_ORIG_BASE 指向解压得到的 orig_base 目录，或用 --base 显式指定目录。

```sh
python3 inspect_eq100.py orig_base/update.bin
python3 build_base.py
python3 build_base.py --archive
python3 -m unittest test_base
```

默认输出为 build/EQ100_Q10000600HA0140006_orig_base.zip。已有文件不会被覆盖。资料包以 orig_base/ 为根目录，另附 SHA256SUMS 和本说明。不会生成 update/ 目录或修改任何固件字节。

若后续取得同版原厂完整目录，可用以下命令核对参考结构并另外归档。

```sh
python3 build_base.py --base /path/to/EQ100/update --archive build/EQ100_full_reference.zip
```

四件套模式逐字节保留输入文件，验证主镜像 SHA-256、内层 ZIP 成员与 CRC、MD5 清单、配置结构及版本文件非空。此模式仅按云海格式做结构检查，尚无云朵 MCU 和配置的原厂指纹。检查通过不表示可以安装。遇到不完整清单、混用车型或格式不符会停止，不生成缺失文件。

## 验证状态

已核对单镜像和分区，10011 模块通过独立 ARM 仿真与本机回环。没有验证原车升级、恢复或实车运行。实验代码及验证命令见[云朵实时接入说明](https://github.com/bro0k/wuling_cluster/blob/feat/eq100-yunduo/vehicles/eq100_yunduo/LIVE.md)。

## 从单镜像生成资料清单

```sh
python3 build_base.py --metadata build/EQ100_metadata.json
```

脚本先匹配整个镜像的 SHA-256，再读取 UPDF 头、分区位置和长度，计算整包及各分区指纹。以下为本版原厂查询回包对应的内置字符串，偏移从 update.bin 文件起点计算。

| 字段 | 文件偏移 | 值 |
|---|---|---|
| 仪表编号 1 | 0x2B45AC | 26130026 |
| 仪表编号 2 | 0x2B77C0 | 8450555 |
| 回退软件号 | 0x2ABF64 | Q10000600HA0140006 |

查询程序优先从 0x11 缓存读取软件号，特定字节为空或 0xFF 时使用内置值。两个编号用于查询回包，未证实是配置的 partNumber。直接读取裸镜像时 targetVersion 和 instrument_zip_md5 均为 null。生成单镜像包后会写入实际 instrument_zip_md5。若有完整目录，则从实际配置读取目标版本并计算实际内层包 MD5，仅用于核对。

本镜像有 mcuapp.bin 文件名引用和 ZIP 解析常量，未检出可直接提取的原厂 instrument.zip 或独立 MCU 分区。
