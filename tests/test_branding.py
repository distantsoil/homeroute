# Copyright 2026 distantsoil
# SPDX-License-Identifier: AGPL-3.0-only
import configparser
from pathlib import Path
import struct
import sys
import tempfile
import unittest
from zipfile import ZipFile
import zlib

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT/'tools'))
from build import PACKAGE_TEXT, stage_package


class BrandingTests(unittest.TestCase):
    def setUp(self):
        config = configparser.ConfigParser(interpolation=None)
        config.read(ROOT / 'package/NEMESIS.data', encoding='utf-8')
        self.meta = config['nemesis']

    def test_package_identity_and_conflicts(self):
        self.assertEqual(self.meta['id'], 'homeroute')
        self.assertEqual(self.meta['name'], 'HomeRoute')
        dependencies = set(self.meta['depends'].split(','))
        self.assertEqual({d for d in dependencies if d.startswith('!')},
                         {'!projection.carplay-ultra', '!gen5w.launcher'})
        self.assertIn('usb-handler@>=1.18.0', dependencies)
        self.assertIn('projection.carplay-aa@>=1.0.27', dependencies)
        self.assertIn('https://ko-fi.com/distantsoil', self.meta['detailed-desc'])

    def test_build_stages_only_package_inputs_and_refuses_crlf(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            source, target = root/'source', root/'target'
            for name in PACKAGE_TEXT:
                file = source/name
                file.parent.mkdir(parents=True, exist_ok=True)
                file.write_bytes(b'input\n')
            (source/'icon.png').write_bytes(b'icon')
            (source/'bin/old-output').write_bytes(b'stale')
            target.mkdir()
            (target/'stale').write_bytes(b'stale')
            stage_package(source,target,ROOT)
            notices = {f'files/HomeRoute-{name}.txt': ROOT/name for name in ('LICENSE', 'NOTICE')}
            notices['files/HomeRoute-Apache-2.0.txt'] = ROOT/'sdk/LICENSE'
            names={p.relative_to(target).as_posix() for p in target.rglob('*') if p.is_file()}
            self.assertEqual(names,set(PACKAGE_TEXT)|{'icon.png','files/HomeRoute-source.zip'}|notices.keys())
            for name, original in notices.items():
                self.assertEqual((target/name).read_bytes(),original.read_bytes())
            self.assertIn(b'GNU AFFERO GENERAL PUBLIC LICENSE', (target/'files/HomeRoute-LICENSE.txt').read_bytes())
            self.assertIn(b'Apache License', (target/'files/HomeRoute-Apache-2.0.txt').read_bytes())
            with ZipFile(target/'files/HomeRoute-source.zip') as bundle:
                self.assertEqual(bundle.read('package/bin/patch'), (source/'bin/patch').read_bytes())
                self.assertNotIn('package/bin/old-output', bundle.namelist())
                for path in ('tools/build.py', 'native/aa_receiver.c', 'native/java/ev/homeroutes/Video.java',
                             'native/codec/decoder.cpp', 'LICENSE', 'sdk/LICENSE'):
                    self.assertEqual(bundle.read(path), (ROOT/path).read_bytes())
            (source/'bin/patch').write_bytes(b'#!/system/bin/sh\r\n')
            with self.assertRaisesRegex(ValueError,'LF line endings: bin/patch'):
                stage_package(source,target,ROOT)

    def test_store_icon_is_small_valid_rgba_png(self):
        path = ROOT / 'package' / self.meta['favicon']
        data = path.read_bytes()
        self.assertLessEqual(len(data), 256 * 1024)
        self.assertEqual(data[:8], b'\x89PNG\r\n\x1a\n')
        offset = 8
        image = bytearray()
        kinds = []
        while offset < len(data):
            size = struct.unpack_from('>I', data, offset)[0]
            kind = data[offset + 4:offset + 8]
            payload = data[offset + 8:offset + 8 + size]
            crc = struct.unpack_from('>I', data, offset + 8 + size)[0]
            self.assertEqual(zlib.crc32(kind + payload), crc)
            kinds.append(kind)
            if kind == b'IHDR':
                self.assertEqual(struct.unpack('>IIBBBBB', payload),
                                 (256, 256, 8, 6, 0, 0, 0))
            elif kind == b'IDAT':
                image.extend(payload)
            offset += size + 12
        self.assertEqual(kinds[0], b'IHDR')
        self.assertEqual(kinds[-1], b'IEND')
        self.assertEqual(offset, len(data))
        self.assertEqual(len(zlib.decompress(image)), 256 * (1 + 256 * 4))


if __name__ == '__main__':
    unittest.main()
