"""用独立的模拟器编码器验证 EQ100 端 XG10，全部为离线合成样本。"""
import ctypes as c
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE.parents[1] / "cluster_simulator"))
from core import protocol_xg10 as wire


class Source(c.Structure):
    _fields_ = [("tick", c.c_uint32), ("gate", c.c_uint8), ("page", c.c_uint8),
                ("mode", c.c_uint8), ("pkt10", c.c_uint8 * 112), ("pkt11", c.c_uint8 * 56)]


class Eq100Test(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        tmp = tempfile.TemporaryDirectory()
        cls.addClassCleanup(tmp.cleanup)
        lib = Path(tmp.name) / "eq100.so"
        subprocess.run(["cc", "-std=c11", "-Wall", "-Wextra", "-Werror", "-shared",
                        "-fPIC", str(HERE / "src/eq100_xg10.c"), "-o", str(lib)], check=True)
        cls.lib = c.CDLL(str(lib))
        cls.lib.eq100_poll.argtypes = [c.c_void_p, c.POINTER(Source), c.c_uint32, c.c_bool, c.c_void_p]
        cls.lib.eq100_hello.argtypes = [c.c_uint32, c.c_uint32, c.c_int, c.c_bool, c.c_void_p]
        cls.lib.eq100_size.restype = c.c_size_t

    def setUp(self):
        self.ctx = c.create_string_buffer(self.lib.eq100_size())
        self.src = Source()
        self.src.pkt10[0x3c] = ord("D")
        self.src.pkt10[0x2a] = 73
        self.src.pkt10[0x26:0x28] = bytes([70, 1])
        self.src.pkt11[24:42] = b"Q10000600HA0140006"
        self.out = c.create_string_buffer(204)

    def poll(self, tick, request=False, age=0):
        self.src.tick = tick - age
        n = self.lib.eq100_poll(self.ctx, self.src, tick, request, self.out)
        return self.out.raw[:n]

    def expect(self, tick, seq, changes, flags):
        s = self.src
        body = wire.pack_vehicle_state(tick, changes, s.gate, s.page, s.mode, flags,
                                       bytes(s.pkt10), bytes(s.pkt11))
        return wire.pack_frame(2, seq, body)

    def test_change_pull_and_heartbeat(self):
        self.assertEqual(self.poll(10), self.expect(10, 1, 1, 11))
        self.assertFalse(self.poll(11))
        self.src.pkt10[28] = 42
        self.assertEqual(self.poll(60), self.expect(60, 2, 2, 1))
        self.src.page = 2
        self.src.pkt11[0] = 3
        self.assertEqual(self.poll(70), self.expect(70, 3, 3, 10))
        self.assertEqual(self.poll(80, True), self.expect(80, 4, 3, 4))
        self.assertFalse(self.poll(1079))
        self.assertEqual(self.poll(1080), self.expect(1080, 5, 3, 4))

    def test_invalid_or_old_samples_cannot_renew(self):
        self.assertTrue(self.poll(10))
        self.assertFalse(self.poll(10, True))
        self.assertFalse(self.poll(9, True))
        self.assertFalse(self.poll(2010, True, age=2000))
        for pkt, i, bad in [(self.src.pkt10, 1, 1), (self.src.pkt10, 42, 255),
                            (self.src.pkt10, 60, 0), (self.src.pkt11, 42, 88)]:
            old = pkt[i]
            pkt[i] = bad
            self.assertFalse(self.poll(3010, True))
            pkt[i] = old
        self.assertEqual(self.poll(3011), self.expect(3011, 2, 1, 4))

    def test_reject_unknown_speed_and_hidden_or_overflow_range(self):
        for offset, value in [(0x1c, 65535), (0x26, 19), (0x26, 1024)]:
            self.src.pkt10[offset:offset+2] = value.to_bytes(2, "little")
            self.assertFalse(self.poll(100, True))
            self.src.pkt10[offset:offset+2] = bytes([30, 0])

    def test_wrap_and_hello(self):
        self.assertTrue(self.poll(0xfffffff0))
        self.assertTrue(self.poll(984))
        for ready, enabled, caps in [(0, False, 0x01), (1, True, 0x11)]:
            n = self.lib.eq100_hello(1, 12, ready, enabled, self.out)
            hello = wire.pack_telemetry(1280, 480, caps, 0, 0, 0, 0, 12, 0, 0, 0, 0, 0, 0, ready, 0, 0)
            self.assertEqual(self.out.raw[:n], wire.pack_frame(1, 1, hello))
        self.assertEqual(self.lib.eq100_hello(1, 12, 19, True, self.out), 0)


if __name__ == "__main__":
    unittest.main()
