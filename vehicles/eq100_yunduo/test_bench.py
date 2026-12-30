"""台架的负向测试。含原厂镜像的测试由 bench.py 单独运行。"""
import unittest
from pathlib import Path
from tempfile import TemporaryDirectory
from bench import build_bench, check_updf


class BenchGuard(unittest.TestCase):
    def test_wrong_base(self):
        with TemporaryDirectory() as tmp:
            root = Path(tmp)
            image = root/'update.bin'
            image.write_bytes(b'UPDF')
            with self.assertRaises(ValueError):
                build_bench(image, root/'unknown.c', root/'out.elf')
            self.assertFalse((root/'out.elf').exists())

    def test_bad_image(self):
        with self.assertRaises(ValueError):
            check_updf(bytes(64))
