"""核对 EQ100 原厂镜像，并可选生成本地资料归档。不会生成可刷写升级包。"""
import argparse
import hashlib
import io
import json
import os
from pathlib import Path
from zipfile import BadZipFile, ZipFile, ZipInfo, ZIP_DEFLATED

from inspect_eq100 import SHA256

HERE = Path(__file__).resolve().parent
FILES = ('instrument.zip', 'instrument_versions.txt', 'md5.txt', 'update_config.txt')
NAME = 'EQ100_Q10000600HA0140006_orig_base.zip'


def check_image(image):
    if hashlib.sha256(image).hexdigest() != SHA256:
        raise ValueError('update.bin 与已知云朵 Q10000600HA0140006 镜像不一致')


def read_base(root):
    present = [name for name in FILES if (root/name).exists()]
    single = root/'update.bin'
    if not present:
        if not single.is_file():
            raise ValueError('缺少 update.bin 或完整四件套')
        image = single.read_bytes()
        check_image(image)
        return {'update.bin': image}

    missing = [name for name in FILES if name not in present]
    if missing:
        raise ValueError('底包文件不全，缺少 ' + ', '.join(missing))
    files = {name: (root/name).read_bytes() for name in FILES}
    raw = files['instrument.zip']
    if files['md5.txt'].decode('ascii').strip().lower() != hashlib.md5(raw).hexdigest():
        raise ValueError('md5.txt 与 instrument.zip 不一致')
    with ZipFile(io.BytesIO(raw)) as z:
        if sorted(z.namelist()) != ['mcuapp.bin', 'update.bin']:
            raise ValueError('内层文件名或数量不符合云海式双文件结构')
        if not z.getinfo('mcuapp.bin').file_size or sum(i.file_size for i in z.infolist()) > 64*1024**2:
            raise ValueError('内层文件长度异常')
        check_image(z.read('update.bin'))
        z.read('mcuapp.bin')  # 检查 ZIP CRC，无法证明 MCU 来源
    if single.exists():
        check_image(single.read_bytes())
    cfg = json.loads(files['update_config.txt'])
    ecus = cfg.get('ecus') if isinstance(cfg, dict) else None
    if not (isinstance(ecus, list) and len(ecus) == 1 and isinstance(ecus[0], dict)
            and ecus[0].get('ecuName') == 'ICSystem' and ecus[0].get('upgradeFile') == 'instrument.zip'
            and ecus[0].get('targetVersion') and files['instrument_versions.txt'].strip()):
        raise ValueError('配置或版本清单不符合参考结构')
    return files


def archive(files, out):
    entries = {'orig_base/'+name: data for name, data in sorted(files.items())}
    checksums = ''.join(f'{hashlib.sha256(b).hexdigest()}  {n}\n' for n, b in entries.items())
    entries['SHA256SUMS'] = checksums.encode()
    entries['PACKAGING.md'] = (HERE/'PACKAGING.md').read_bytes()
    # 固定条目时间及顺序，保留输入文件原字节，禁止覆盖已有归档。
    out.parent.mkdir(parents=True, exist_ok=True)
    with ZipFile(out, 'x') as z:
        for name, data in entries.items():
            z.writestr(ZipInfo(name), data, compress_type=ZIP_DEFLATED)


def main():
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument('--base', type=Path,
                     default=Path(os.getenv('EQ100_ORIG_BASE') or HERE/'orig_base'))
    cli.add_argument('--archive', nargs='?', type=Path, const=HERE/'build'/NAME,
                     help='另存资料 ZIP，可指定输出路径')
    args = cli.parse_args()
    try:
        files = read_base(args.base)
        print('EQ100 主镜像 SHA-256 匹配', SHA256)
        if 'update.bin' in files:
            print('单镜像，未提供完整升级目录')
        else:
            print('四件套结构检查通过，MCU 及配置的原厂来源未确认')
        if args.archive:
            archive(files, args.archive)
            print('已归档（不可刷写）', args.archive)
    except (ValueError, OSError, BadZipFile, RuntimeError) as error:
        cli.exit(1, f'检查失败：{error}\n')


if __name__ == '__main__':
    main()
