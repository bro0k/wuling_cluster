"""指定本地已知镜像，在 Unicorn 中离线核对接收、复制和 UI 取值，不访问设备。"""
import argparse
from hashlib import sha256
from pathlib import Path
from unicorn import Uc, UC_ARCH_ARM, UC_MODE_ARM, UC_HOOK_CODE, UC_PROT_READ, UC_PROT_EXEC
from unicorn.arm_const import (UC_ARM_REG_R0 as R0, UC_ARM_REG_R1 as R1,
    UC_ARM_REG_R3 as R3, UC_ARM_REG_R5 as R5, UC_ARM_REG_R6 as R6,
    UC_ARM_REG_LR as LR, UC_ARM_REG_SP as SP, UC_ARM_REG_PC as PC)
from inspect_eq100 import SHA256
from test_uart import frame, driving, IDENTITY

BASE, STACK = 0x20000000, 0x22010000
MAIN, INFO, OLD = 0x2207d298, 0x2207dc10, 0x2207d314


def check(actual, expected):
    if actual != expected:
        raise AssertionError(f'{actual!r} != {expected!r}')


class OEM:
    def __init__(self, image):
        self.cpu = cpu = Uc(UC_ARCH_ARM, UC_MODE_ARM)
        cpu.mem_map(BASE, 0x280000, UC_PROT_READ | UC_PROT_EXEC)
        cpu.mem_write(BASE, image[0x40000:0x2bb7ab])
        cpu.mem_map(0x22000000, 0x90000)
        # 仅替代系统时钟、日志和图形库。串口状态机、CRC、复制、数值处理均运行原指令。
        for offset in (0x526ac, 0x4fdf8, 0x14b858, 0x14fd0c, 0x14f9ac, 0x50a20, 0x1964b0, 0x14df38):
            cpu.hook_add(UC_HOOK_CODE, self.external, begin=BASE+offset, end=BASE+offset)
        self.result = None

    def external(self, cpu, pc, size, user):
        def string(reg):
            return bytes(cpu.mem_read(cpu.reg_read(reg), 32)).split(b'\0')[0]
        addr = pc - BASE
        if addr == 0x14f9ac:
            self.widget = string(R1)
            # 跳过 SOC 进度条绘制，保留数值标签。
            cpu.reg_write(R0, int(self.widget != b'BatSoc_bar'))
        elif addr == 0x50a20:
            self.result = (self.widget, cpu.reg_read(R3))
            cpu.emu_stop()
            return
        elif addr in (0x1964b0, 0x14df38):
            self.result = (self.widget, string(R1))
            cpu.emu_stop()
            return
        else:
            cpu.reg_write(R0, 1)
        cpu.reg_write(PC, cpu.reg_read(LR))

    def receive(self, raw):
        cpu = self.cpu
        for i in range(0, len(raw), 16):
            chunk = raw[i:i+16]
            cpu.reg_write(SP, STACK)
            cpu.mem_write(STACK+8, chunk)
            cpu.reg_write(R5, len(chunk))
            cpu.reg_write(R6, 0)
            cpu.emu_start(BASE+0x6e114, BASE+0x6e018, count=50000)
            check(cpu.reg_read(PC), BASE+0x6e018)

    def displayed(self, offset):
        cpu = self.cpu
        cpu.mem_write(OLD, b'\xff'*124)
        cpu.reg_write(SP, STACK)
        cpu.reg_write(R0, OLD)
        cpu.reg_write(R1, MAIN)
        self.result = None
        cpu.emu_start(BASE+offset, BASE, count=500)
        return self.result


def verify(path):
    image = path.read_bytes()
    check(sha256(image).hexdigest(), SHA256)
    oem = OEM(image)
    oem.receive(frame(IDENTITY))
    check(bytes(oem.cpu.mem_read(INFO, 20)), IDENTITY)
    broken = bytearray(frame(driving()))
    broken[-1] ^= 1
    oem.receive(bytes(broken))
    check(bytes(oem.cpu.mem_read(MAIN, 124)), bytes(124))
    print('PASS  原厂 UART 状态机、版本帧、错误 CRC 丢弃')
    for address in (b'\x80\xd5', b'\x81\xd6', b'\x81\xc6'):
        for size in (49, 124, 129):
            data = (driving() + bytes(5))[:size]
            oem.cpu.mem_write(MAIN, b'\xa5'*130)
            oem.receive(frame(data, address))
            expected = data[:124] + b'\xa5'*(130 - min(size, 124))
            check(bytes(oem.cpu.mem_read(MAIN, 130)), expected)
    print('PASS  3 组头部 × 3 种长度，0x10 原厂复制上限 124 B')
    for speed, gear, soc, km in [(0, 'P', 0, 0), (5, 'R', 9, 19), (18, 'N', 100, 20),
                                 (68, 'D', 78, 326), (123, 'D', 101, 1024)]:
        body = driving(speed, gear, soc, km)
        oem.receive(frame(body))
        check(bytes(oem.cpu.mem_read(MAIN, 124)), body)
        check(oem.displayed(0x16a930), (b'Speed_dat', speed))
        check(oem.displayed(0x16a330), (b'MainGear', f'Gear_{gear}2'.encode()))
        check(oem.displayed(0x16a650), (b'BatSoc_dat', min(soc, 100)))
        check(oem.displayed(0x16c44c), (b'Range_dat', b'-' if km < 20 else min(km, 1023)))
        print('PASS  原厂 UI 取值', speed, gear, soc, km)


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('image', type=Path)
    verify(parser.parse_args().image)
