"""真实 TCP 回环，输入为合成 UART 字节，不需要车辆。"""
import socket
import struct
import subprocess
import tempfile
import time
import unittest

from test_uart import HERE, IDENTITY, driving, frame


def data(speed=68):
    d = bytearray(driving(speed))
    d[35] = ord('N')
    struct.pack_into('<H', d, 16, 3975)
    d[54], d[58] = 2, 173
    return bytes(d)


def read_frame(sock):
    buf = bytearray()
    while len(buf) < 204:
        chunk = sock.recv(204-len(buf))
        if not chunk:
            raise EOFError(len(buf))
        buf.extend(chunk)
    magic, version, msg, reserved, seq, size, tail = struct.unpack_from('<4sBBHIII', buf)
    assert (magic, version, msg, reserved, size, tail) == (b'XG10', 1, 2, 0, 184, 0)
    tick, changes, gate, page, mode, flags, a, b = struct.unpack_from('<IIBBBBHH', buf, 20)
    assert (gate, page, mode, a, b) == (0, 2, 0, 112, 56)
    assert buf[172:190] == IDENTITY[2:]
    assert (buf[36+42], buf[36+60], buf[36+74]) == (78, ord('D'), 173)
    assert struct.unpack_from('<H', buf, 36+32)[0] == 895
    return seq, changes, flags, struct.unpack_from('<H', buf, 36+28)[0], tick


class Live(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        tmp = tempfile.TemporaryDirectory()
        cls.addClassCleanup(tmp.cleanup)
        cls.exe = tmp.name+'/live'
        subprocess.run(['cc', '-std=c11', '-Wall', '-Wextra', '-Werror', '-pthread',
                        'live.c', 'src/veh10011.c', 'src/eq100_uart.c', 'src/eq100_xg10.c',
                        '-o', cls.exe], cwd=HERE, check=True)

    def setUp(self):
        self.server = socket.socket()
        self.addCleanup(self.server.close)
        self.server.bind(('127.0.0.1', 0))
        self.server.listen()
        self.proc = subprocess.Popen([self.exe, '127.0.0.1', str(self.server.getsockname()[1])],
                                     stdin=subprocess.PIPE, bufsize=0)
        self.addCleanup(self.stop)

    def stop(self):
        self.proc.stdin.close()
        try:
            self.assertEqual(self.proc.wait(timeout=3), 0)
        finally:
            if self.proc.poll() is None:
                self.proc.kill()
                self.proc.wait()

    def accept(self):
        self.server.settimeout(3)
        conn, _ = self.server.accept()
        self.addCleanup(conn.close)
        conn.settimeout(2.5)
        return conn

    def test_stream(self):
        write = self.proc.stdin.write
        raw = frame(data())
        write(raw + frame(IDENTITY) + raw[:-1] + bytes([raw[-1]^1]) + raw[:-2])
        self.server.settimeout(.15)
        with self.assertRaises(socket.timeout):
            self.server.accept()
        write(raw[-2:])
        c = self.accept()
        first = read_frame(c)
        self.assertEqual(first[:4], (1, 0, 7, 68))
        time.sleep(.015)
        write(frame(data(69))+frame(data(70)))
        second = read_frame(c)
        self.assertEqual(second[:4], (2, 1, 1, 70))
        self.assertGreaterEqual((second[4]-first[4]) % 2**32, 50)
        c.sendall(b'?')
        c.settimeout(.12)
        with self.assertRaises(socket.timeout):
            c.recv(1)
        write(frame(data(70)))
        c.settimeout(2.5)
        self.assertEqual(read_frame(c)[:4], (3, 1, 4, 70))
        for _ in range(23):
            time.sleep(.05)
            write(frame(data(70)))
        self.assertEqual(read_frame(c)[:4], (4, 1, 4, 70))
        self.assertEqual(c.recv(1), b'')  # 静默只断线，不合成心跳
        write(frame(data(75)))
        self.server.settimeout(.15)
        with self.assertRaises(socket.timeout):
            self.server.accept()
        write(frame(IDENTITY)+frame(data(76)))
        self.assertEqual(read_frame(self.accept())[1:4], (1, 7, 76))

    def test_revoke_and_reconnect(self):
        write = self.proc.stdin.write
        write(frame(IDENTITY)+frame(data()))
        c = self.accept()
        read_frame(c)
        write(frame(IDENTITY[:-1]+b'9')+frame(data(20)))
        self.assertEqual(c.recv(1), b'')
        write(frame(IDENTITY)+frame(data(30)))
        c = self.accept()
        self.assertEqual(read_frame(c)[1:4], (0, 7, 30))
        write(frame(data()[:49]))
        self.assertEqual(c.recv(1), b'')

    def test_bad_sample_cancels_pending_before_next_publish(self):
        write = self.proc.stdin.write
        write(frame(IDENTITY)+frame(data()))
        c = self.accept()
        read_frame(c)
        invalid = bytearray(data(50))
        invalid[48] = 255
        write(frame(invalid)+frame(data(92)))
        self.assertEqual(c.recv(1), b'')
        self.assertEqual(read_frame(self.accept())[1:4], (0, 7, 92))

    def test_peer_close(self):
        write = self.proc.stdin.write
        write(frame(IDENTITY)+frame(data()))
        c = self.accept()
        read_frame(c)
        c.close()
        time.sleep(1.15)
        write(frame(data(88)))
        self.assertEqual(read_frame(self.accept())[1:4], (0, 7, 88))
