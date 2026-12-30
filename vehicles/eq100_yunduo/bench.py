"""构建和复测仅供 Unicorn 使用的 EQ100 单镜像 ELF。原厂 UPDF 为只读资料段。"""
import argparse
from hashlib import sha256
import json
from pathlib import Path
import re
import socket
import tempfile

from inspect_eq100 import SHA256

SR_SHA256 = '097362a43aeef38d97eb4fda46cd8966d605ff04f9e9404494332540f2e0aaf8'


def check_updf(raw):
    if sha256(raw).hexdigest() != SHA256:
        raise ValueError('仅支持原版 EQ100 Q10000600HA0140006')


def build_bench(image, sr, out):
    raw = image.read_bytes()
    check_updf(raw)
    if sha256(sr.read_bytes()).hexdigest() != SR_SHA256:
        raise ValueError('SR 源码与已验证版本 388e8a4 不一致')
    from verify_live import build
    with tempfile.TemporaryDirectory() as name:
        tmp = Path(name)
        api = {key: int(addr, 16) for key, addr in re.findall(
            r'^#define FN_(\w+)\s+\(\(\w+\)0x([\dA-Fa-f]+)U\)', sr.read_text(), re.M)
            if key.startswith(('FR_', 'NCM_', 'XTASK_', 'VTASK_', 'PVPORT_', 'VPORT_'))}
        (tmp/'oem').write_bytes(raw)
        (tmp/'api').write_text(json.dumps(api, sort_keys=True))
        (tmp/'assets.S').write_text(
            '.section .eq100_updf,"",%progbits\n.incbin "oem"\n'
            '.section .eq100_api,"",%progbits\n.incbin "api"\n'
            '.section .eq100_entry,"",%progbits\n.word bench_prepare,eq100_start_feed,bench_copy\n')
        exe = build(sr.resolve(), tmp, bench=True)
        out.parent.mkdir(parents=True, exist_ok=True)
        with out.open('xb') as fp:
            fp.write(exe.read_bytes())


def run(exe):
    from run_bench import exercise
    from verify_package import verify
    from elftools.elf.elffile import ELFFile
    if not __debug__:
        raise RuntimeError('验证时不能使用 python -O')
    with exe.open('rb') as fp:
        elf = ELFFile(fp)
        raw = elf.get_section_by_name('.eq100_updf').data()
        check_updf(raw)
        api = json.loads(elf.get_section_by_name('.eq100_api').data())
        with socket.socket() as server:
            server.bind(('127.0.0.1', 0))
            server.listen()
            cases = exercise(raw, api, elf, server)
    gates = verify(raw, {'update.bin'})
    if any(gates.values()):
        raise AssertionError(gates)
    return dict(artifact='EQ100 ARM ELF / Unicorn only', flashable=False,
                sha256=sha256(exe.read_bytes()).hexdigest(), original_updf_sha256=SHA256,
                checks=cases, single_file_presence_check=gates,
                simulated=['UART input', 'boot order', 'RTOS', 'clock', 'file lookup',
                           'NCM socket API (localhost TCP)'], hardware_tested=False)


if __name__ == '__main__':
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument('elf', type=Path)
    cli.add_argument('--build', nargs=2, metavar=('UPDATE_BIN', 'SR_C'), type=Path)
    cli.add_argument('--report', type=Path)
    args = cli.parse_args()
    if args.build:
        build_bench(*args.build, args.elf)
    report = json.dumps(run(args.elf), ensure_ascii=False, indent=2)
    print(report)
    if args.report:
        with args.report.open('x', encoding='utf-8') as fp:
            print(report, file=fp)
