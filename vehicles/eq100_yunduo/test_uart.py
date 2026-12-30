"""云朵 UART 接收与 10011 四字段映射。样本是合成输入，不代表实车记录。"""
import struct
import select
import subprocess
import tempfile
import unittest
import json
from test_xg10 import HERE, wire


def frame(body, address=b'\x81\xc6'):
    data = address + bytes([len(body)]) + body
    crc = 0xffff
    for b in data:
        crc ^= b
        for _ in range(8):
            crc = (crc >> 1) ^ (0xa001 if crc & 1 else 0)
    return b'\x55' + data + struct.pack('<H', crc)


def driving(speed=68, gear='D', soc=78, remaining=326):
    data = bytearray(124)
    data[0] = 0x10
    struct.pack_into('<H', data, 12, speed)
    struct.pack_into('<H', data, 32, remaining)
    data[34] = ord(gear)
    data[48] = soc
    return bytes(data)


IDENTITY = b'\x11\0Q10000600HA0140006'


class UartTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        tmp = tempfile.TemporaryDirectory()
        cls.addClassCleanup(tmp.cleanup)
        cls.exe = tmp.name + '/capture'
        subprocess.run(['cc', '-std=c11', '-Wall', '-Wextra', '-Werror', 'capture.c',
                        'src/eq100_uart.c', 'src/eq100_xg10.c', '-o', cls.exe], cwd=HERE, check=True)

    def read(self, raw, *args):
        return subprocess.check_output([self.exe, *args], input=raw)

    def test_live_pipe_without_eof(self):
        with subprocess.Popen([self.exe], stdin=subprocess.PIPE, stdout=subprocess.PIPE,
                              bufsize=0) as proc:
            try:
                raw = frame(driving(25))
                proc.stdin.write(frame(IDENTITY) + raw[:-1])
                self.assertFalse(select.select([proc.stdout], [], [], 0.05)[0])
                proc.stdin.write(raw[-1:])
                self.assertTrue(select.select([proc.stdout], [], [], 2)[0])
                row = json.loads(proc.stdout.readline())
                self.assertTrue(row['identity_ok'])
                self.assertEqual(row['speed_kmh'], 25)
                proc.stdin.write(frame(driving(26)))
                self.assertTrue(select.select([proc.stdout], [], [], 2)[0])
                self.assertEqual(json.loads(proc.stdout.readline())['speed_kmh'], 26)
                # 输入静默时不能重发上一条采样。
                self.assertFalse(select.select([proc.stdout], [], [], 0.1)[0])
            finally:
                proc.stdin.close()
                proc.wait(timeout=2)

    def test_zero_filled_tail_is_not_needed_and_short_payload_cannot_reuse_soc(self):
        raw = frame(driving()[:49]) + frame(driving(89)[:48])
        rows = self.read(raw).splitlines()
        self.assertEqual(len(rows), 1)
        self.assertFalse(json.loads(rows[0])['identity_ok'])
        self.assertFalse(self.read(frame(IDENTITY) + frame(driving(remaining=19)), '--fixture'))

    def test_stream_recovery_and_units(self):
        good = frame(driving())
        corrupt = good[:-1] + bytes([good[-1] ^ 4])
        raw = b'noise\x55' + corrupt + frame(IDENTITY) + good + frame(driving(0, 'P', 0, 19))
        rows = [json.loads(s) for s in self.read(raw).splitlines()]
        self.assertEqual(len(rows), 2)
        self.assertEqual([rows[0][k] for k in ('speed_kmh', 'gear', 'soc', 'range_km')],
                         [68, 'D', 78, 326])
        self.assertIsNone(rows[1]['range_km'])
        self.assertEqual(rows[1]['range_raw'], 19)
        self.assertEqual(rows[1]['gear'], 'P')
        self.assertEqual(rows[1]['soc'], 0)

    def test_drop_bad_data(self):
        bad = [driving(gear='X'), driving(soc=101), driving(speed=65535),
               driving(remaining=1024), driving()[:48], b'\x12'+driving()[1:]]
        self.assertEqual(self.read(b''.join(map(frame, bad)) + frame(driving())[:-1]), b'')

    def test_replay_wire_with_verified_identity_only(self):
        # 输出到本地文件的合成协议向量，仅测试四个字段，不对外提供完整车况。
        for gear in 'PRND':
            raw = frame(driving(123, gear, 91, 512), b'\x80\xd5')
            self.assertFalse(self.read(raw, '--fixture'))
            self.assertFalse(self.read(frame(IDENTITY[:-1]+b'7') + raw, '--fixture'))
            result = self.read(frame(IDENTITY) + raw, '--fixture')
            a, b = bytearray(112), bytearray(56)
            a[0x1c:0x1e] = b'\x7b\0'
            a[0x26:0x28] = b'\0\x02'
            a[0x2a], a[0x3c] = 91, ord(gear)
            b[24:42] = IDENTITY[2:]
            payload = wire.pack_vehicle_state(1, 1, 0, 0, 0, 11, a, b)
            self.assertEqual(result, wire.pack_frame(2, 1, payload))

    def test_invalid_identity_expires_session(self):
        raw = frame(IDENTITY)+frame(driving())+frame(IDENTITY[:12])+frame(driving(81))
        self.assertEqual(len(self.read(raw, '--fixture')), 204)

    def test_boundary_and_duplicate(self):
        for n in (20, 1023):
            data = frame(driving(gear='R', remaining=n))
            rows = self.read(data + data).splitlines()
            self.assertEqual(len(rows), 2)
            self.assertEqual(json.loads(rows[0])['range_km'], n)
            self.assertEqual(len(self.read(frame(IDENTITY)+data+data, '--fixture')), 204)


if __name__ == '__main__':
    unittest.main()
