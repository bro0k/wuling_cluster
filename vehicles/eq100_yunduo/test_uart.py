"""云朵 UART 接收与 10011 标准化映射。样本是合成输入，不代表实车记录。"""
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


    def test_raw_frames_do_not_require_valid_driving_fields(self):
        bodies = [b'\0', IDENTITY, driving(soc=255), b'\x73'+bytes(128)]
        bad = frame(driving())[:-1] + b'X'
        rows = list(map(json.loads, self.read(bad + b''.join(map(frame, bodies)), '--frames').splitlines()))
        self.assertEqual([bytes.fromhex(r['payload_hex']) for r in rows], bodies)
        self.assertEqual([r['id'] for r in rows], [0, 17, 16, 115])

    def test_lamp_bits_and_independent_body(self):
        d = bytearray(driving())
        d[35] = ord('N')
        struct.pack_into('<H', d, 16, 4100)
        for bit in range(45):
            struct.pack_into('<Q', d, 4, 1 << bit)
            row = json.loads(self.read(frame(IDENTITY)+frame(d)))
            expected = 0 if bit in (10, 39, 40) else 1 << (bit if bit < 41 else bit-1)
            self.assertEqual(row['lamp1'] | row['lamp2'] << 32, expected, bit)
        for code in range(4):
            d[44], d[45] = 32, code << 5
            row = json.loads(self.read(frame(IDENTITY)+frame(d)))
            self.assertEqual(row['lamp1'], 1 << 10)
            self.assertEqual(row['body'], 32 | (8192 if code == 2 else 0))

    def test_extended(self):
        d = bytearray(driving())
        struct.pack_into('<II', d, 4, 0x80040401, 0x1b80)
        struct.pack_into('<HH', d, 14, 34002, 3975)
        struct.pack_into('<IIHH', d, 20, 120045, 2345, 381, 980)
        d[35] = ord('e')
        d[44:47] = b'\x21\x41\x03'
        d[50], d[51], d[54], d[96] = 23, 3, 10, 52
        d[56:64] = bytes([16, 4, 173, 171, 182, 181, 0, 99])
        d[88], d[92] = 19, 12
        a = 1 | 2<<3 | 88<<5 | 3<<13 | 4<<16 | 2<<19 | 5<<21 | 2<<25
        b = 12 | 3<<5 | 2<<9 | 1<<11 | 1<<14 | 2<<20
        struct.pack_into('<IIB', d, 100, a, b, 65)
        struct.pack_into('<HHII', d, 112, 0x106, 0x211, 0x20230102, 0x20220505*2+1)
        raw = frame(IDENTITY) + frame(d)
        row = json.loads(self.read(raw))
        self.assertEqual(row['device_info'], dict(sw='1.06', hw='2.11', sw_date='20230102',
                                                 hw_date='20220505', visible=True))
        self.assertEqual(row['tpms']['kpa'], [238, None, 251, 249])
        self.assertEqual(row['tpms']['temp_c'], 24)
        self.assertEqual(row['tpms']['status'], [0, 2, 4, 0])
        self.assertEqual(row['radar_raw'], [3, 2] + [0]*7 + [4, 1, 0])
        self.assertEqual((row['voltage_v'], row['current_a'], row['motor_rpm']), (381, -20, 1200))
        out = self.read(raw, '--extended-fixture')
        p, q = bytearray(112), bytearray(56)
        struct.pack_into('<IIH', p, 8, 0x80040401, 0xd00, 0xa121)
        struct.pack_into('<IIH', p, 20, 120045, 2345, 68)
        struct.pack_into('<H', p, 32, 895)
        struct.pack_into('<H', p, 38, 326)
        p[42], p[59], p[60], p[64] = 78, ord('e'), ord('D'), 36
        p[68:71], p[72:80], p[104] = bytes([23, 3, 52]), d[56:64], 1
        w = 1 | 3<<3 | 2<<5 | 1<<7 | 88<<8 | 3<<16 | 4<<19 | 2<<22 | 12<<24 | 1<<29
        struct.pack_into('<II', p, 96, w, 1<<2 | 2<<8 | 2<<14 | 5<<16 | 2<<20)
        q[24:42] = IDENTITY[2:]
        self.assertEqual(out, wire.pack_frame(2, 1, wire.pack_vehicle_state(1, 1, 0, 2, 0, 11, p, q)))
        self.assertFalse(self.read(frame(d), '--extended-fixture'))
        self.assertFalse(self.read(frame(IDENTITY)+frame(d[:108]), '--extended-fixture'))
        short = json.loads(self.read(raw+frame(d[:49])).splitlines()[1])
        self.assertNotIn('radar_raw', short)
        for i, value in [(54, 3), (35, 0), (17, 0), (17, 255)]:
            bad = d.copy()
            bad[i] = value
            self.assertFalse(self.read(frame(IDENTITY)+frame(bad), '--extended-fixture'))


if __name__ == '__main__':
    unittest.main()
