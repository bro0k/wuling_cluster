"""核对 EQ100 原厂镜像，并可选生成本地资料归档。不会生成可刷写升级包。"""
import argparse
import hashlib
import io
import json
import os
import struct
from pathlib import Path
from zipfile import BadZipFile, ZipFile, ZipInfo, ZIP_DEFLATED

from inspect_eq100 import SHA256

HERE = Path(__file__).resolve().parent
FILES = ('instrument.zip', 'instrument_versions.txt', 'md5.txt', 'update_config.txt')
SINGLE = ('instrument.zip', 'md5.txt')
NAME = 'EQ100_Q10000600HA0140006_orig_base.zip'


def check_image(image):
    if hashlib.sha256(image).hexdigest() != SHA256:
        raise ValueError('update.bin 与已知云朵 Q10000600HA0140006 镜像不一致')


def read_base(root):
    present = [name for name in FILES if (root/name).exists()]
    single = root/'update.bin'
    if not present:
        if not single.is_file():
            raise ValueError('缺少 update.bin 或带 md5.txt 的 instrument.zip')
        image = single.read_bytes()
        check_image(image)
        return {'update.bin': image}

    pair = set(present) == set(SINGLE)
    missing = [name for name in FILES if name not in present] if not pair else []
    if missing:
        raise ValueError('底包文件不全，缺少 ' + ', '.join(missing))
    files = {name: (root/name).read_bytes() for name in present}
    raw = files['instrument.zip']
    if files['md5.txt'].decode('ascii').strip().lower() != hashlib.md5(raw).hexdigest():
        raise ValueError('md5.txt 与 instrument.zip 不一致')
    with ZipFile(io.BytesIO(raw)) as z:
        names = sorted(z.namelist())
        if names != ['update.bin'] and (pair or names != ['mcuapp.bin', 'update.bin']):
            raise ValueError('云朵单镜像包仅允许根目录 update.bin，旧双文件包须带完整清单')
        if any(not i.file_size for i in z.infolist()) or sum(i.file_size for i in z.infolist()) > 64*1024**2:
            raise ValueError('内层文件长度异常')
        check_image(z.read('update.bin'))
        if 'mcuapp.bin' in names:
            z.read('mcuapp.bin')  # 兼容旧归档，检查 ZIP CRC
    if single.exists():
        check_image(single.read_bytes())
    if pair:
        return files
    cfg = json.loads(files['update_config.txt'])
    ecus = cfg.get('ecus') if isinstance(cfg, dict) else None
    if not (isinstance(ecus, list) and len(ecus) == 1 and isinstance(ecus[0], dict)
            and ecus[0].get('ecuName') == 'ICSystem' and ecus[0].get('upgradeFile') == 'instrument.zip'
            and ecus[0].get('targetVersion') and files['instrument_versions.txt'].strip()):
        raise ValueError('配置或版本清单不符合参考结构')
    return files


def main_image(files):
    if 'instrument.zip' in files:
        with ZipFile(io.BytesIO(files['instrument.zip'])) as z:
            image = z.read('update.bin')
    else:
        image = files['update.bin']
    check_image(image)
    return image


def package_single(files, out):
    """从已锁定的原件新建单镜像包。仅保留 update.bin，重新计算实际 ZIP 的 MD5。"""
    image = main_image(files)
    buf = io.BytesIO()
    with ZipFile(buf, 'w') as z:
        z.writestr(ZipInfo('update.bin'), image, compress_type=ZIP_DEFLATED, compresslevel=6)
    raw = buf.getvalue()
    out.mkdir(parents=True, exist_ok=False)
    (out/'instrument.zip').write_bytes(raw)
    (out/'md5.txt').write_bytes(hashlib.md5(raw).hexdigest().upper().encode('ascii'))
    return read_base(out)


def metadata(files):
    """仅对已锁定的主镜像使用固定偏移。外层字段仅从实际提供的文件读取。"""
    raw = files.get('instrument.zip')
    image = main_image(files)
    magic, count, size, crc, tag = struct.unpack_from('<4sIII8s', image)
    parts = []
    for i in range(count):
        name, start, length = struct.unpack_from('<4sII', image, 24+12*i)
        parts.append(dict(name='main' if i == 0 else name.decode('ascii'),
                          offset=f'0x{start:X}', length=length,
                          sha256=hashlib.sha256(image[start:start+length]).hexdigest()))

    def text_at(offset, n):
        return image[offset:offset+n].decode('ascii')

    return {
        'description': 'EQ100 资料清单，非升级配置。null 表示没有对应原件或缺少依据。',
        'image': dict(format=magic.decode('ascii'), bytes=size, hardware_tag_hex=tag.hex(),
                      md5=hashlib.md5(image).hexdigest(), sha256=hashlib.sha256(image).hexdigest(),
                      crc32_mpeg2_header=f'{crc:08X}', partitions=parts),
        'query': dict(id_1=text_at(0x2B45AC, 8), id_2=text_at(0x2B77C0, 7),
                      software_fallback=text_at(0x2ABF64, 18)),
        'instrument_zip_md5': hashlib.md5(raw).hexdigest().upper() if raw else None,
        'targetVersion': json.loads(files['update_config.txt'])['ecus'][0]['targetVersion']
                         if 'update_config.txt' in files else None,
        'missing_files': [name for name in FILES if name not in files],
        'notes': ['查询编号不能直接用作升级 partNumber。',
                  '回退软件号不能代替实车读数或 SW:Vx.xx 版本清单。',
                  'md5.txt 应对应实际的 instrument.zip。'],
    }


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
    cli.add_argument('--metadata', type=Path, help='另存 JSON 资料清单，不覆盖已有文件')
    cli.add_argument('--single', type=Path, metavar='DIR',
                     help='新建仅含 instrument.zip 和 md5.txt 的云朵目录，后续清单及归档以此为准')
    args = cli.parse_args()
    try:
        files = read_base(args.base)
        print('EQ100 主镜像 SHA-256 匹配', SHA256)
        if args.single:
            files = package_single(files, args.single)
            print('已生成单镜像包', args.single)
        if 'update.bin' in files:
            print('已读取原厂主镜像')
        elif 'update_config.txt' not in files:
            print('云朵单镜像包校验通过，instrument.zip MD5', files['md5.txt'].decode('ascii'))
        else:
            print('带配置的参考目录结构检查通过，未验证实车兼容性')
        if args.metadata:
            report = metadata(files)
            args.metadata.parent.mkdir(parents=True, exist_ok=True)
            with args.metadata.open('x', encoding='utf-8') as fp:
                print(json.dumps(report, ensure_ascii=False, indent=2), file=fp)
            print('已生成资料清单', args.metadata)
        if args.archive:
            archive(files, args.archive)
            print('已归档（不可刷写）', args.archive)
    except (ValueError, OSError, BadZipFile, RuntimeError) as error:
        cli.exit(1, f'检查失败：{error}\n')


if __name__ == '__main__':
    main()
