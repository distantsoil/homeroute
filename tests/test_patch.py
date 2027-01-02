# Copyright 2026 distantsoil
# Includes work adapted from Nyx-Asteria's K5 port. See NOTICE.
# SPDX-License-Identifier: AGPL-3.0-only AND Apache-2.0
from io import BytesIO
import os
from pathlib import Path
import struct
import subprocess
import sys
import tempfile
import unittest
from zipfile import ZipFile

ROOT=Path(__file__).resolve().parents[1]
sys.path.insert(0,str(ROOT/'tools'))
from native_patch import branch, delta, Elf, fingerprint, gate_image, packaged_image, patch, receiver_inputs

FAMILY_B = ROOT / '.local/firmware-crawl/native-replay/september-family-observed-k5-1.0.27'


class PatchTests(unittest.TestCase):
    def test_branch_direction_and_limits(self):
        self.assertEqual(branch(0x1000,0x1004),bytes.fromhex('00f000b8'))
        self.assertEqual(branch(0x1000,0x1000),bytes.fromhex('fff7febf'))
        for target in (0x1001,0x2001004,-0x1000000):
            with self.assertRaises(ValueError): branch(0x1000,target)

    def test_existing_receiver_patches_preserved(self):
        for kind,name in [('core','libCarPlayCore.so'),('utils','libCarPlayUtils.so')]:
            original=(ROOT/'.local/car'/name).read_bytes()
            gate,symbols=gate_image(ROOT/'.local/build'/(kind+'.elf'))
            result=patch(original,kind,gate,symbols)
            # No existing allocated data or read-only configuration is changed.
            old=Elf(original); new=Elf(result)
            self.assertEqual(len([p for p in new.ph if p[0]==1]),3)
            for segment in old.ph:
                if segment[0]==1 and not segment[6]&1:
                    start,size=segment[1],segment[4]
                    self.assertEqual(result[start:start+size],original[start:start+size])
            with self.assertRaises(ValueError): patch(result,kind,gate,symbols)
            damaged=bytearray(original)
            damaged[old.offset(0x1171a if kind=='core' else 0x3708)]^=1
            with self.assertRaises(ValueError): patch(bytes(damaged),kind,gate,symbols)
            self.assertEqual((ROOT/'.local/car'/name).read_bytes(),original)

    def test_receiver_inputs_require_a_complete_reviewed_pair(self):
        car = ROOT / '.local/car'
        core = (car / 'libCarPlayCore.so').read_bytes()
        utils = (car / 'libCarPlayUtils.so').read_bytes()
        self.assertEqual(receiver_inputs(car), {'core': core, 'utils': utils})

        second = receiver_inputs(FAMILY_B, 'b')
        for kind in ('core', 'utils'):
            with self.subTest(kind=kind):
                with self.assertRaises(ValueError):
                    patch(second[kind], kind, *gate_image(ROOT / '.local/build' / f'{kind}.elf'))
                with self.assertRaises(ValueError):
                    patch((car / f'libCarPlay{kind.title()}.so').read_bytes(), kind,
                          *gate_image(ROOT / '.local/build' / f'{kind}-b.elf'))

        unknown = b'unrecognized receiver library'
        for case, left, right in (
            ('mixed A/B', core, second['utils']),
            ('mixed B/A', second['core'], utils),
            ('unknown pair', unknown, unknown),
            ('unknown core', unknown, utils),
            ('unknown utils', core, unknown),
            ('missing core', None, utils),
            ('missing utils', core, None),
        ):
            with self.subTest(case=case), tempfile.TemporaryDirectory() as tmp:
                directory = Path(tmp)
                if left is not None:
                    (directory / 'libCarPlayCore.so').write_bytes(left)
                if right is not None:
                    (directory / 'libCarPlayUtils.so').write_bytes(right)
                for family in ('a', 'b'):
                    with self.assertRaises(ValueError):
                        receiver_inputs(directory, family)

    def test_unreviewed_inputs_are_refused_before_gate_mutation(self):
        for kind, name in [('core', 'libCarPlayCore.so'), ('utils', 'libCarPlayUtils.so')]:
            original = (ROOT / '.local/car' / name).read_bytes()
            elf = Elf(original)
            # Neither the ELF identification padding nor the private cleanup
            # dependency is covered by the old selected-hook byte checks.
            offsets = [15]
            if kind == 'core':
                offsets.append(elf.offset(0x14480))
            for offset in offsets:
                with self.subTest(kind=kind, offset=offset):
                    damaged = bytearray(original)
                    damaged[offset] ^= 1
                    gate, symbols = gate_image(ROOT / '.local/build' / (kind + '.elf'))
                    before = bytes(gate)
                    with self.assertRaisesRegex(ValueError, 'exact reviewed library required'):
                        patch(bytes(damaged), kind, gate, symbols)
                    self.assertEqual(bytes(gate), before)

    def test_input_kind_cannot_relabel_a_reviewed_library(self):
        source = (ROOT / '.local/car/libCarPlayCore.so').read_bytes()
        with self.assertRaisesRegex(ValueError, 'exact reviewed library required'):
            patch(source, 'utils', bytearray(), {})
        with self.assertRaisesRegex(ValueError, 'Unknown patch kind'):
            patch(source, 'unknown', bytearray(), {})

    def test_packaged_core_requires_every_branch_and_a_complete_delta(self):
        source = (ROOT / '.local/car/libCarPlayCore.so').read_bytes()
        gate_elf = ROOT / '.local/build/core.elf'
        complete = patch(source, 'core', *gate_image(gate_elf))
        encoded = delta(source, complete)
        source_id = fingerprint(source)

        utils = (ROOT / '.local/car/libCarPlayUtils.so').read_bytes()
        utils_gate = ROOT / '.local/build/utils.elf'
        revised = patch(utils, 'utils', *gate_image(utils_gate))
        utils_delta = delta(utils, revised)
        utils_row = f'utils|{fingerprint(utils)}|{fingerprint(revised)}\n'

        second_rows = ''
        second_payloads = {}
        for kind, original in receiver_inputs(FAMILY_B, 'b').items():
            gate = ROOT / '.local/build' / f'{kind}-b.elf'
            image = patch(original, kind, *gate_image(gate))
            second_payloads[f'files/{kind}-b.delta'] = delta(original, image)
            second_rows += f'{kind}-b|{fingerprint(original)}|{fingerprint(image)}\n'

        def core_row(image):
            return f'core|{source_id}|{fingerprint(image)}\n'

        def package(rows, payload=encoded, extra=second_rows):
            buffer = BytesIO()
            with ZipFile(buffer, 'w') as archive:
                archive.writestr('files/inputs', rows + extra)
                for name, data in second_payloads.items():
                    archive.writestr(name, data)
                archive.writestr('files/core.delta', payload)
                archive.writestr('files/utils.delta', utils_delta)
            return ZipFile(buffer)

        core = core_row(complete)
        manifest = core + utils_row
        with package(manifest) as archive:
            self.assertEqual(packaged_image(archive, 'core', source, gate_elf), complete)
            self.assertEqual(packaged_image(archive, 'utils', utils, utils_gate), revised)

        with package(manifest, extra='') as archive, self.assertRaises(ValueError):
            packaged_image(archive, 'core', source, gate_elf)
        with package(manifest, extra=second_rows * 2) as archive, self.assertRaises(ValueError):
            packaged_image(archive, 'core', source, gate_elf)

        for case, rows in (
            ('missing utils', core),
            ('duplicate utils', manifest + utils_row),
            ('conflicting utils', manifest + core.replace('core|', 'utils|')),
            ('unknown kind', core + utils_row.replace('utils|', 'other|')),
            ('invalid before', core + utils_row.replace('utils|', 'utils|x')),
            ('invalid after', manifest[:-2] + 'x\n'),
            ('extra field', manifest[:-1] + '|extra\n'),
            ('unterminated', manifest[:-1]),
            ('CRLF', manifest[:-1] + '\r\n'),
        ):
            with self.subTest(case=case), package(rows) as archive, self.assertRaises(ValueError):
                packaged_image(archive, 'core', source, gate_elf)

        with package(utils_row) as archive, self.assertRaises(ValueError):
            packaged_image(archive, 'utils', utils, utils_gate)

        # Keep the appended gates and matching fingerprints, but remove one call site.
        elf = Elf(source)
        for site, size in ((0xd8fa, 6), (0xf6be, 4), (0xf75a, 4)):
            with self.subTest(site=hex(site)):
                start = elf.offset(site)
                end = start + size
                missing = complete[:start] + source[start:end] + complete[end:]
                with package(core_row(missing) + utils_row, delta(source, missing)) as archive, self.assertRaises(ValueError):
                    packaged_image(archive, 'core', source, gate_elf)

        with package(manifest, encoded[:-1]) as archive, self.assertRaises(ValueError):
            packaged_image(archive, 'core', source, gate_elf)

    def test_delta_round_trip(self):
        original=bytes(range(128)); revised=bytearray(original)
        revised[10:14]=b'edit'; revised.extend(b'new segment')
        encoded=delta(original,bytes(revised))
        before,after,count=struct.unpack_from('<III',encoded,8)
        self.assertEqual(before,len(original))
        result=bytearray(original)+bytearray(after-before); at=20
        for _ in range(count):
            offset,size=struct.unpack_from('<II',encoded,at); at+=8
            result[offset:offset+size]=encoded[at:at+size]; at+=size
        self.assertEqual(bytes(result),bytes(revised)); self.assertEqual(at,len(encoded))


class ApplyTests(unittest.TestCase):
    def setUp(self):
        self.binary=os.environ.get('EHR_APPLY_HOST')
        if not self.binary: self.skipTest('Native applier tests run on the Mac with EHR_APPLY_HOST')
        self.temp=tempfile.TemporaryDirectory(); self.addCleanup(self.temp.cleanup)
        self.path=Path(self.temp.name); self.source=self.path/'input'; self.out=self.path/'output'; self.patch=self.path/'delta'
        self.original=bytes(range(128)); self.source.write_bytes(self.original)
        self.result=self.original[:20]+b'change'+self.original[26:]+b'extension'
        self.encoded=delta(self.original,self.result)

    def apply(self,encoded):
        self.patch.write_bytes(encoded)
        return subprocess.run([self.binary,str(self.patch),str(self.source),str(self.out)],capture_output=True,timeout=3)

    def test_output_and_original(self):
        result=self.apply(self.encoded)
        self.assertEqual(result.returncode,0,result.stderr)
        self.assertEqual(self.out.read_bytes(),self.result)
        self.assertEqual(self.source.read_bytes(),self.original)

    def test_bad_delta_never_publishes_output(self):
        variants=[self.encoded[:10],self.encoded[:-1],self.encoded+b'x']
        for offset,value in [(8,999),(12,9*1024*1024),(16,1025),(20,0xffffffff)]:
            damaged=bytearray(self.encoded); struct.pack_into('<I',damaged,offset,value); variants.append(bytes(damaged))
        for value in variants:
            with self.subTest(length=len(value)):
                self.assertNotEqual(self.apply(value).returncode,0)
                self.assertFalse(self.out.exists())
                self.assertEqual(self.source.read_bytes(),self.original)

    def test_existing_destination_not_overwritten(self):
        self.out.write_bytes(b'untouched')
        self.assertNotEqual(self.apply(self.encoded).returncode,0)
        self.assertEqual(self.out.read_bytes(),b'untouched')

    def test_same_input_output_refused(self):
        self.out=self.source
        self.assertNotEqual(self.apply(self.encoded).returncode,0)
        self.assertEqual(self.source.read_bytes(),self.original)

if __name__=='__main__': unittest.main()
