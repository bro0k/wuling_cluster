"""可选原厂镜像回归。只在显式提供 SR 源码时运行，避免普通单测依赖大型镜像。"""
import os
from pathlib import Path
import socket
import struct
import tempfile
import unittest

HERE = Path(__file__).resolve().parent
VECTOR = HERE.parents[1] / 'headunit_adapter/android/core-protocol/src/test/resources/eq100-body.hex'


@unittest.skipUnless(os.getenv('EQ100_SR_C'), '设置 EQ100_SR_C 启用原厂 ARM 回归')
class Eq100Arm(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        from bench import build_bench
        cls.image = Path(os.getenv('EQ100_ORIG_BASE') or HERE/'orig_base')/'update.bin'
        cls.sr = Path(os.environ['EQ100_SR_C']).resolve()
        tmp = tempfile.TemporaryDirectory()
        cls.addClassCleanup(tmp.cleanup)
        cls.exe = Path(tmp.name)/'bench.elf'
        build_bench(cls.image, cls.sr, cls.exe)

    def test_oem_display(self):
        import verify_oem
        verify_oem.verify(self.image)

    def test_extended_signals(self):
        import verify_signals
        verify_signals.verify(self.image)

    def test_short_write_recovery(self):
        import verify_live
        verify_live.verify(self.image, self.sr)

    def test_single_image(self):
        import bench
        self.assertFalse(bench.run(self.exe)['flashable'])

    def test_android_vector(self):
        import json
        from elftools.elf.elffile import ELFFile
        from run_bench import Bench, HEAP
        from test_live import data
        from test_uart import frame, IDENTITY
        with self.exe.open('rb') as fp, socket.socket() as server:
            server.bind(('127.0.0.1', 0))
            server.listen()
            elf = ELFFile(fp)
            api = json.loads(elf.get_section_by_name('.eq100_api').data())
            t = Bench(self.image.read_bytes(), api, elf, server)
            try:
                t.receive(frame(IDENTITY))
                t.call('eq100_start_feed', HEAP)
                t.start_task()
                sample = bytearray(data(71))
                # 左前门、尾门、近光、左转向、制动灯，含原车两位制动枚举。
                struct.pack_into('<I', sample, 0x2c, 0x4161)
                t.receive(frame(sample))
                t.step()
                packet = t.rx.recv(204, socket.MSG_WAITALL)
                self.assertEqual(len(packet), 204)
                self.assertEqual(packet.hex(), VECTOR.read_text().strip())
            finally:
                for sock in (t.tx, t.rx):
                    if sock:
                        sock.close()


if __name__ == '__main__':
    if not os.getenv('EQ100_SR_C'):
        raise SystemExit('请设置 EQ100_SR_C 指向 388e8a4 的 vid10010_q100.c')
    unittest.main(verbosity=2)
