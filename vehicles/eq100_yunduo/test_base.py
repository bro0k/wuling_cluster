"""在临时目录验证归档规则，不依赖原厂文件。"""
from hashlib import md5, sha256
from pathlib import Path
from tempfile import TemporaryDirectory
from unittest import TestCase, mock
from zipfile import ZipFile
import build_base as base


class BaseTest(TestCase):
    def setUp(self):
        tmp = TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)
        self.image = b'fixture'
        patch = mock.patch.object(base, 'SHA256', sha256(self.image).hexdigest())
        patch.start()
        self.addCleanup(patch.stop)

    def full(self):
        with ZipFile(self.root/'instrument.zip', 'w') as z:
            z.writestr('update.bin', self.image)
            z.writestr('mcuapp.bin', b'mcu')
        data = (self.root/'instrument.zip').read_bytes()
        (self.root/'md5.txt').write_text(md5(data).hexdigest().upper())
        (self.root/'instrument_versions.txt').write_text('SW:TEST')
        (self.root/'update_config.txt').write_text(
            '{"ecus":[{"ecuName":"ICSystem","upgradeFile":"instrument.zip","targetVersion":"TEST"}]}')

    def test_image_only(self):
        (self.root/'update.bin').write_bytes(self.image)
        files = base.read_base(self.root)
        out = self.root/'archive.zip'
        base.archive(files, out)
        with ZipFile(out) as z:
            self.assertEqual(z.read('orig_base/update.bin'), self.image)
            self.assertEqual(z.read('SHA256SUMS').decode(), base.SHA256+'  orig_base/update.bin\n')
            self.assertFalse(any(n.startswith('update/') for n in z.namelist()))
        with self.assertRaises(FileExistsError):
            base.archive(files, out)

    def test_mixed_or_incomplete(self):
        (self.root/'update.bin').write_bytes(self.image)
        (self.root/'md5.txt').write_text('incomplete')
        with self.assertRaises(ValueError):
            base.read_base(self.root)
        self.full()
        (self.root/'update.bin').write_bytes(b'wrong')
        with self.assertRaises(ValueError):
            base.read_base(self.root)

    def test_full(self):
        self.full()
        self.assertEqual(set(base.read_base(self.root)), set(base.FILES))
        (self.root/'md5.txt').write_text('0'*32)
        with self.assertRaises(ValueError):
            base.read_base(self.root)

    def test_other_model(self):
        (self.root/'update.bin').write_bytes(b'F410S')
        with self.assertRaises(ValueError):
            base.read_base(self.root)

    def test_metadata(self):
        from struct import pack_into
        image = bytearray(0x2b8000)
        pack_into('<4sIII8s', image, 0, b'UPDF', 3, len(image), 1234, bytes(8))
        for i, (name, pos, size) in enumerate([(b'CODE', 64, 0x2b7f80),
                                              (b'BANI', 0x2b7fc0, 16), (b'ROMA', 0x2b7fd0, 48)]):
            pack_into('<4sII', image, 24+12*i, name, pos, size)
            image[pos:pos+4] = name
        for offset, value in [(0x2b45ac, b'26130026'), (0x2b77c0, b'8450555'),
                              (0x2abf64, b'Q10000600HA0140006')]:
            image[offset:offset+len(value)] = value
        with mock.patch.object(base, 'SHA256', sha256(image).hexdigest()):
            report = base.metadata({'update.bin': bytes(image)})
        self.assertEqual(report['query']['id_2'], '8450555')
        self.assertEqual(report['query']['software_fallback'], 'Q10000600HA0140006')
        self.assertEqual(report['image']['partitions'][1]['length'], 16)
        self.assertIsNone(report['instrument_zip_md5'])
        self.assertIsNone(report['targetVersion'])
        with self.assertRaises(ValueError):
            base.metadata({'update.bin': b'other'})
