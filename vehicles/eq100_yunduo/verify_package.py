"""只读运行 Q100 升级程序的文件存在性判断，停在安装前。"""
from pathlib import Path
from hashlib import sha256
from zipfile import ZipFile
from unicorn import UC_HOOK_CODE
from unicorn.arm_const import UC_ARM_REG_R8 as R8
from verify_oem import OEM, BASE, SP, STACK, LR, R0, R1, PC, check, SHA256


def accepts(image, names, usb):
    oem = OEM(image)
    c = oem.cpu
    seen = []
    def lookup(cpu, pc, size, user):
        if pc == BASE + 0x5969c:  # 日志
            cpu.reg_write(PC, cpu.reg_read(LR))
            return
        addr = cpu.reg_read(R0 if usb else R1)
        name = bytes(cpu.mem_read(addr, 32)).split(b'\0')[0].decode().split('/')[-1]
        seen.append(name)
        cpu.reg_write(R0, 0 if name in names else 0xffffffff)
        cpu.reg_write(PC, cpu.reg_read(LR))

    c.reg_write(SP, STACK)
    if not usb:
        # 模拟运行时文件名表，两个条目对应原厂 ZIP 查找的文件名。
        c.mem_map(0x203c1000, 4096)
        for i, text in [(0, b'update.bin'), (7, b'mcuapp.bin')]:
            addr = BASE + 0x274750 + (0 if i == 0 else 36)
            check(bytes(c.mem_read(addr, len(text)+1)), text+b'\0')
            c.mem_write(0x203c1a10 + i*4, addr.to_bytes(4, 'little'))
        c.reg_write(R8, 0x203c1a10)
    for pc in (BASE + (0x4ca9c if usb else 0xbde2c), BASE+0x5969c):
        c.hook_add(UC_HOOK_CODE, lookup, begin=pc, end=pc)
    start, passed, rejected = (0x6a444, 0x6a4c4, 0x6a2f0) if usb else (0x8e15c, 0x8e21c, 0x8e5b0)
    c.hook_add(UC_HOOK_CODE, lambda cpu, *args: cpu.emu_stop(),
               begin=BASE+rejected, end=BASE+rejected)
    c.emu_start(BASE+start, BASE+passed, count=120)
    check(seen, ['update.bin', 'mcuapp.bin'])
    if c.reg_read(PC) not in (BASE+passed, BASE+rejected):
        raise AssertionError('未到达原厂文件检查出口')
    return c.reg_read(PC) == BASE+passed


def verify(image, names):
    check(sha256(image).hexdigest(), SHA256)
    result = {}
    for usb in (True, False):
        for files in (set(), {'update.bin'}, {'mcuapp.bin'}, {'update.bin', 'mcuapp.bin'}):
            check(accepts(image, files, usb), len(files) == 2)
        result['USB' if usb else 'NCM'] = accepts(image, names, usb)
    return result


if __name__ == '__main__':
    import argparse
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('base', type=Path)
    parser.add_argument('package', type=Path)
    args = parser.parse_args()
    with ZipFile(args.package) as z:
        result = verify(args.base.read_bytes(), set(z.namelist()))
    print('原厂文件存在性判断（不代表内容校验）', result)
    raise SystemExit(0 if all(result.values()) else 1)
