"""用独立 ARM 仿真实例验证 Q100 原厂接收、任务入口和 TCP 回环。"""
import argparse
import re
import socket
import subprocess
import sys
import tempfile
from hashlib import sha256
from pathlib import Path

from elftools.elf.elffile import ELFFile
from unicorn import Uc, UC_ARCH_ARM, UC_MODE_ARM, UC_HOOK_CODE
from unicorn.arm_const import UC_ARM_REG_R2 as R2, UC_ARM_REG_C1_C0_2, UC_ARM_REG_FPEXC

from test_live import data, read_frame
from test_uart import IDENTITY, frame, HERE
from verify_oem import OEM, SHA256, MAIN, INFO, BASE, R0, R1, R3, PC, LR, SP, check

# 任务与原厂程序不共享内存。以下位置只存在于测试虚拟机中。
HEAP, INPUT, STOP, STACK = 0x400000, 0x401000, 0x402000, 0x410000


def build(sr, tmp, bench=False):
    unit = tmp / 'port.c'
    unit.write_text('#include "vid10010_q100.c"\n#include "q100_port.inc"\n')
    extra = []
    if bench:
        with unit.open('a') as fp:
            fp.write('#include "bench.inc"\n')
        extra = ['-Wa,-I'+str(tmp), tmp/'assets.S', '-Wl,-u,bench_copy', '-Wl,-u,bench_prepare',
                 '-Wl,-u,eq100_start_feed', '-Wl,--strip-debug']
    exe = tmp / 'test.elf'
    subprocess.run([sys.executable, '-m', 'ziglang', 'cc', '-target', 'arm-linux-musleabi',
                    '-mcpu=cortex_a9', '-marm', '-mfloat-abi=soft', '-Os', '-g',
                    '-ffreestanding', '-fno-builtin', '-fno-pic', '-fno-pie',
                    '-fno-stack-protector', '-ffunction-sections', '-fdata-sections',
                    '-static', '-nostdlib', '-Wl,--gc-sections', '-Wl,-e,eq100_start_10011',
                    '-Wl,-u,eq100_on_oem_frame', HERE/'src/eq100_memory.c',
                    '-I', sr.parent, '-I', HERE/'src', unit, *extra, HERE/'src/veh10011.c',
                    HERE/'src/eq100_uart.c', HERE/'src/eq100_xg10.c', '-o', exe], check=True)
    return exe


class Task:
    def __init__(self, sr, exe, server):
        self.now = 0
        self.server = server
        self.tx = self.rx = None
        self.events = []
        self.fail_after = None
        self.cpu = c = Uc(UC_ARCH_ARM, UC_MODE_ARM)
        c.mem_map(0x10000, 0x100000)
        c.mem_map(HEAP, STACK-HEAP)
        c.reg_write(UC_ARM_REG_C1_C0_2, 0xf << 20)
        c.reg_write(UC_ARM_REG_FPEXC, 0x40000000)
        with exe.open('rb') as fp:
            elf = ELFFile(fp)
            for s in elf.iter_segments():
                if s['p_type'] == 'PT_LOAD':
                    c.mem_write(s['p_vaddr'], s.data())
            self.symbols = {s.name: s['st_value'] for s in elf.get_section_by_name('.symtab').iter_symbols()}
        # 仅借用 SR 的接口声明。这里没有 ROM，所有系统调用都由本机替身接收。
        c.mem_map(BASE, 0x100000)
        for name, addr in re.findall(r'^#define FN_(\w+)\s+\(\(\w+\)0x([\dA-Fa-f]+)U\)',
                                     sr.read_text(), re.M):
            pc = int(addr, 16)
            c.hook_add(UC_HOOK_CODE, self.external, name, begin=pc, end=pc)
        self.call('eq100_start_10011')
        check(c.reg_read(R0), HEAP)
        self.start_task()

    def start_task(self):
        c = self.cpu
        c.reg_write(SP, STACK)
        c.reg_write(R0, HEAP)
        c.reg_write(LR, STOP)
        c.reg_write(PC, self.task)
        before = self.now
        self.step()
        check(self.now-before, 2500)

    def call(self, symbol, *args):
        c = self.cpu
        c.reg_write(SP, STACK-0x4000)
        c.reg_write(LR, STOP)
        for reg, value in zip((R0, R1, R2), args):
            c.reg_write(reg, value)
        c.emu_start(self.symbols[symbol], STOP, count=100000)
        check(c.reg_read(PC), STOP)

    def tap(self, cpu, pc, size, user):
        # 在原厂 memcpy 入口读取实际源和长度，忽略无关复制。
        if cpu.reg_read(R0) not in (MAIN, INFO):
            return
        n = cpu.reg_read(R2)
        payload = bytes(cpu.mem_read(cpu.reg_read(R1), n))
        self.events.append((payload[0], n))
        saved = self.cpu.context_save()
        self.cpu.mem_write(INPUT, payload)
        self.call('eq100_on_oem_frame', HEAP, INPUT, n)
        self.cpu.context_restore(saved)

    def step(self):
        c = self.cpu
        start = self.now
        c.emu_start(c.reg_read(PC), STOP, count=100000)
        if self.now == start:
            raise AssertionError('任务未到达下一次 delay')

    def external(self, c, pc, size, name):
        a, b, n, d = (c.reg_read(r) for r in (R0, R1, R2, R3))
        result = 0
        if name == 'PVPORT_MALLOC':
            check(a < 4096, True)
            result = HEAP
        elif name == 'XTASK_CREATE':
            self.task = a
            check((n, d), (1024, HEAP))
            result = 1
        elif name == 'XTASK_GET_TICKS':
            result = self.now
        elif name == 'VTASK_DELAY':
            self.now += a
            c.emu_stop()
        elif name == 'FR_SOCKET':
            result = 42
        elif name == 'NCM_CONNECT_HOST':
            check((a, b), (42, 10011))
            self.tx = socket.create_connection(self.server.getsockname(), timeout=2)
            self.rx, _ = self.server.accept()
            self.rx.settimeout(2)
        elif name == 'FR_CREATE_SET':
            result = 7
        elif name == 'FR_SEND':
            # 强制短写，验证每次继续发剩余部分。
            if self.fail_after == 0:
                result = 0
            else:
                result = self.tx.send(bytes(c.mem_read(b, min(17, n))))
                if self.fail_after is not None:
                    self.fail_after -= 1
        elif name == 'FR_CLOSE':
            self.tx.close()
        elif name not in ('NCM_CFG_SOCK', 'FR_SETSOCKOPT', 'FR_FD_SET', 'FR_SELECT',
                          'FR_FD_CLR', 'FR_DELETE_SET'):
            raise AssertionError(name)
        c.reg_write(R0, result)
        c.reg_write(PC, c.reg_read(LR))


def verify(image, sr):
    raw = image.read_bytes()
    check(sha256(raw).hexdigest(), SHA256)
    oem = OEM(raw)
    with tempfile.TemporaryDirectory() as tmp, socket.socket() as server:
        server.bind(('127.0.0.1', 0))
        server.listen()
        t = Task(sr, build(sr, Path(tmp)), server)
        oem.cpu.hook_add(UC_HOOK_CODE, t.tap, begin=BASE+0x4d0a0, end=BASE+0x4d0a0)
        try:
            bad = bytearray(frame(data()))
            bad[-1] ^= 1
            oem.receive(bytes(bad))
            check(t.events, [])
            oem.receive(frame(IDENTITY))
            oem.receive(frame(data()+bytes(5)))
            check(t.events, [(17, 20), (16, 124)])
            t.step()
            check(read_frame(t.rx)[:4], (1, 0, 7, 68))
            oem.receive(frame(data(71)))
            for _ in range(5):
                t.step()
            check(read_frame(t.rx)[:4], (2, 1, 1, 71))
            oem.receive(frame(data(29)[:49]))
            t.step()
            check(t.events[-1], (16, 49))
            check(t.rx.recv(1), b'')
            t.rx.close()
            t.fail_after = 1
            oem.receive(frame(data(81)))
            t.step()
            check(len(t.rx.recv(204, socket.MSG_WAITALL)), 17)
            check(t.rx.recv(1), b'')
            t.rx.close()
            t.fail_after = None
            for _ in range(101):
                t.step()
            check(t.tx.fileno(), -1)
            oem.receive(frame(data(82)))
            t.step()
            check(read_frame(t.rx)[:4], (4, 1, 7, 82))
            print('PASS  半帧写失败后断开，不重发缓存，新采样触发重连')
            print('PASS  原厂 ARM 接收 → Q100 ARM 任务 → TCP 回环，CRC、截长、短写、变更、短帧断开')
        finally:
            for sock in (t.tx, t.rx):
                if sock:
                    sock.close()


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('image', type=Path)
    parser.add_argument('sr', type=Path, help='本地 SR 388e8a4 的 instrument/src/vid10010_q100.c')
    args = parser.parse_args()
    verify(args.image, args.sr.resolve())
