"""同一 Unicorn 地址空间内切换原厂 UART 和 10011 任务上下文。"""
import struct
from unicorn import UC_HOOK_CODE
from unicorn.arm_const import UC_ARM_REG_R2 as R2
from test_live import data, read_frame
from test_uart import frame, IDENTITY
from verify_live import Task, HEAP, STACK, STOP
from verify_oem import OEM, BASE, MAIN, INFO, R0, R3, LR, PC, check


class Receiver(OEM):
    def external(self, cpu, pc, size, user):
        if pc == BASE+0x526ac:
            cpu.reg_write(R0, self.clock())
            cpu.reg_write(PC, cpu.reg_read(LR))
        else:
            super().external(cpu, pc, size, user)


class Bench(Task):
    def __init__(self, raw, api, elf, server):
        self.server = server
        self.rx = self.tx = self.fail_after = None
        self.now = 0
        self.events = []
        self.oem = Receiver(raw)
        self.oem.clock = lambda: self.now
        self.cpu = c = self.oem.cpu
        c.mem_map(0x10000, 0x100000)
        c.mem_map(HEAP, STACK-HEAP)
        for s in elf.iter_segments():
            if s['p_type'] == 'PT_LOAD':
                c.mem_write(s['p_vaddr'], s.data())
        entries = struct.unpack('<III', elf.get_section_by_name('.eq100_entry').data())
        self.symbols = dict(zip(('bench_prepare', 'eq100_start_feed', 'bench_copy'), entries))
        for name, addr in api.items():
            if name != 'XTASK_GET_TICKS':
                c.hook_add(UC_HOOK_CODE, self.external, name, begin=addr, end=addr)
        c.hook_add(UC_HOOK_CODE, self.capture, begin=BASE+0x4d0a0, end=BASE+0x4d0a0)
        self.call('bench_prepare')
        check(c.reg_read(R0), HEAP)

    def external(self, c, pc, size, name):
        if name == 'VTASK_DELAY' and c.reg_read(R0) == 2500:
            # 分段推进启动延时，期间接收任务仍在运行。
            self.boot_wait = c.reg_read(R0)
            c.reg_write(R0, 0)
            c.reg_write(PC, c.reg_read(LR))
            c.emu_stop()
            return
        super().external(c, pc, size, name)

    def step(self):
        if getattr(self, 'boot_wait', 0):
            raise AssertionError('网络任务仍在启动等待中')
        start = self.now
        self.cpu.emu_start(self.cpu.reg_read(PC), STOP, count=100000)
        if getattr(self, 'boot_wait', 0):
            for ms in (100, 900, 1000, 500):
                self.now += ms
                self.boot_wait -= ms
                self.receive(frame(data()+bytes(5)))
            check(self.boot_wait, 0)
        if self.now <= start:
            raise AssertionError('任务未到达下一次 delay')

    def capture(self, c, pc, size, user):
        # 仅在仿真里提供回调，既不修改原件，也不复制 Python 中间载荷。
        dst = c.reg_read(R0)
        if dst in (MAIN, INFO) and c.reg_read(LR) >= BASE:
            self.events.append((dst, c.reg_read(R2)))
            c.reg_write(R3, pc)
            c.reg_write(PC, self.symbols['bench_copy'])

    def receive(self, raw):
        saved = self.cpu.context_save()
        try:
            self.oem.receive(raw)
        finally:
            self.cpu.context_restore(saved)

    def wait_ms(self, ms):
        end = self.now + ms
        while self.now < end:
            self.step()


def exercise(raw, api, elf, server):
    t = Bench(raw, api, elf, server)
    results = []
    try:
        bad = bytearray(frame(data()))
        bad[-1] ^= 1
        t.receive(bytes(bad))
        check(t.events, [])
        results.append('坏 CRC 未进入采集')
        t.receive(frame(IDENTITY))
        check(bytes(t.cpu.mem_read(INFO, 20)), IDENTITY)
        t.call('eq100_start_feed', HEAP)
        check(t.cpu.reg_read(R0), 1)
        t.start_task()
        check(t.events, [(INFO, 20)]+[(MAIN, 124)]*4)
        check(bytes(t.cpu.mem_read(MAIN, 124)), data())
        t.step()
        check(read_frame(t.rx)[:4], (1, 0, 7, 68))
        results.append('版本先于网络，129 字节截断为 124，首帧车速 68')
        t.receive(frame(data(71)))
        t.wait_ms(50)
        check(read_frame(t.rx)[:4], (2, 1, 1, 71))
        saved = t.cpu.context_save()
        for address, expected in [(0x16a930, (b'Speed_dat', 71)), (0x16a650, (b'BatSoc_dat', 78)),
                                  (0x16a330, (b'MainGear', b'Gear_D2')), (0x16c44c, (b'Range_dat', 326))]:
            check(t.oem.displayed(address), expected)
        t.cpu.context_restore(saved)
        results.append('车速更新 71，原厂 UI 读取 71 / D / 78 / 326')
        for _ in range(21):
            t.receive(frame(data(71)))
            t.wait_ms(50)
        t.step()
        check(read_frame(t.rx)[:4], (3, 1, 4, 71))
        results.append('持续采样，静态心跳')
        t.receive(frame(data(29)[:49]))
        t.step()
        check(t.events[-1], (MAIN, 49))
        check(t.rx.recv(1), b'')
        t.rx.close()
        results.append('短帧关闭连接')
        t.receive(frame(data(45)))
        t.step()
        check(read_frame(t.rx)[:4], (4, 1, 7, 45))
        t.wait_ms(1500)
        check(t.rx.recv(1), b'')
        t.rx.close()
        t.receive(frame(data(55)))
        t.step()
        check(t.tx.fileno(), -1)
        t.receive(frame(IDENTITY))
        t.receive(frame(data(56)))
        t.step()
        check(read_frame(t.rx)[:4], (5, 1, 7, 56))
        results.append('断流 1500 ms 后不重发缓存，重新确认软件号恢复')
        t.receive(frame(IDENTITY[:-1]+b'7'))
        t.step()
        check(t.rx.recv(1), b'')
        results.append('软件号异常断开')
        return results
    finally:
        for sock in (t.tx, t.rx):
            if sock:
                sock.close()
