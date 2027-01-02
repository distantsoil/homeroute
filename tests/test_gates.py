# Copyright 2026 distantsoil
# Includes work adapted from Nyx-Asteria's K5 port. See NOTICE.
# SPDX-License-Identifier: AGPL-3.0-only AND Apache-2.0
"""Execute ARM gates from the current install ZIP: python tests/test_gates.py (requires Unicorn)."""
import configparser
from functools import cache
from pathlib import Path
import struct
import sys
import unittest
import zipfile

ROOT = Path(__file__).resolve().parents[1]
sys.path[:0] = [str(ROOT / '.local/testdeps'), str(ROOT / 'tools')]
try:
    from unicorn import Uc, UC_ARCH_ARM, UC_MODE_THUMB, UC_HOOK_CODE
    from unicorn.arm_const import (
        UC_ARM_REG_R0, UC_ARM_REG_R1, UC_ARM_REG_R2, UC_ARM_REG_R3,
        UC_ARM_REG_R4, UC_ARM_REG_R5, UC_ARM_REG_R6, UC_ARM_REG_R7,
        UC_ARM_REG_R8, UC_ARM_REG_R9, UC_ARM_REG_R10, UC_ARM_REG_R11,
        UC_ARM_REG_R12, UC_ARM_REG_SP, UC_ARM_REG_LR, UC_ARM_REG_PC, UC_ARM_REG_CPSR,
    )
except ImportError as error:
    raise RuntimeError('Unicorn is required; use the test-only .local/testdeps environment') from error
from native_patch import Elf, gate_image, packaged_image, receiver_inputs

REGS = [UC_ARM_REG_R0, UC_ARM_REG_R1, UC_ARM_REG_R2, UC_ARM_REG_R3,
        UC_ARM_REG_R4, UC_ARM_REG_R5, UC_ARM_REG_R6, UC_ARM_REG_R7,
        UC_ARM_REG_R8, UC_ARM_REG_R9, UC_ARM_REG_R10, UC_ARM_REG_R11,
        UC_ARM_REG_R12, UC_ARM_REG_SP, UC_ARM_REG_LR]
STACK = 0x70008000
OBJECT = 0x71000100
RETURN = 0x72000000
HANDLER = RETURN + 0x100
FAMILY_B = ROOT / '.local/firmware-crawl/native-replay/september-family-observed-k5-1.0.27'


@cache
def receiver_images(family):
    metadata = configparser.ConfigParser(interpolation=None)
    metadata.read(ROOT / 'package/NEMESIS.data', encoding='utf-8')
    identity = metadata['nemesis']
    package = ROOT / 'dist' / f'{identity["id"]}-{identity["package-version"]}.zip'
    sources = receiver_inputs(FAMILY_B if family == 'b' else ROOT / '.local/car', family=family)
    suffix = '-b' if family == 'b' else ''
    images = {}
    with zipfile.ZipFile(package) as archive:
        for kind, original in sources.items():
            gate_elf = ROOT / '.local/build' / f'{kind}{suffix}.elf'
            revised = packaged_image(archive, kind, original, gate_elf)
            _, symbols = gate_image(gate_elf)
            elf = Elf(revised)
            segment = [p for p in elf.ph if p[0] == 1][-1]
            code = segment[2] + elf.phnum * 32
            table_address = code + symbols['gate_table']
            offsets = struct.unpack_from('<11I' if kind == 'core' else '<7I',
                                         revised, elf.offset(table_address))
            table = [(table_address + offset) & 0xffffffff for offset in offsets]
            images[kind] = original, revised, table
    return images


class Machine:
    def __init__(self, image):
        self.uc = Uc(UC_ARCH_ARM, UC_MODE_THUMB)
        self.map_image(image, 0)
        self.uc.mem_map(STACK - 0x8000, 0x10000)
        self.uc.mem_map(OBJECT & ~4095, 8192)
        self.uc.mem_map(RETURN, 4096)
        self.uc.mem_write(STACK - 256, bytes(range(256)) * 3)
        self.uc.mem_write(OBJECT, bytes([0xa5]) * 256)
        for i in range(13):
            self.set(i, 0x11110000 + i * 0x101)
        self.set(13, STACK)
        self.set(14, RETURN | 1)
        self.calls = []

    def map_image(self, image, base):
        pages = set()
        for p in Elf(image).ph:
            if p[0] != 1:
                continue
            address = base + p[2]
            for page in range(address & ~4095, (address + p[5] + 4095) & ~4095, 4096):
                if page not in pages:
                    self.uc.mem_map(page, 4096)
                    pages.add(page)
            self.uc.mem_write(address, image[p[1]:p[1] + p[4]])

    def get(self, i):
        return self.uc.reg_read(REGS[i])

    def set(self, i, value):
        self.uc.reg_write(REGS[i], value)

    def words(self, address, count):
        return struct.unpack('<' + 'I' * count, self.uc.mem_read(address, count * 4))

    def put(self, address, *values):
        self.uc.mem_write(address, struct.pack('<' + 'I' * len(values), *values))

    def registers(self):
        return [self.get(i) for i in range(15)]

    def external_return(self, result):
        # AAPCS permits every external callee to destroy these scratch registers.
        for i in (1, 2, 3, 12):
            self.set(i, 0xcafe0000 + i)
        self.set(0, result)
        self.uc.reg_write(UC_ARM_REG_PC, self.get(14))

    def run(self, start, stops, externals=None):
        externals = externals or {}
        self.stopped = None

        def instruction(uc, address, size, _):
            if address in stops:
                self.stopped = address
                uc.emu_stop()
            elif address in externals:
                self.calls.append(address)
                externals[address](self)

        hook = self.uc.hook_add(UC_HOOK_CODE, instruction)
        try:
            self.uc.emu_start(start | 1, RETURN + 0x1000, count=1000)
        finally:
            self.uc.hook_del(hook)
        if self.stopped is None:
            raise AssertionError('Gate did not reach a stock continuation or return in 1000 instructions')
        return self.stopped


class GateTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.images = receiver_images('a')
        cls.images_b = receiver_images('b')

    def machine(self, kind, original=False):
        return Machine(self.images[kind][0 if original else 1])

    def test_primary_width_height_only_writes_normal_fields(self):
        self._primary_dimensions(self.images['utils'][1], 0x3708)

    def _primary_dimensions(self, image, setter):
        m = Machine(image)
        m.set(0, OBJECT)
        m.set(1, 1920)
        m.set(2, 720)
        before = m.registers()
        expected = bytearray(m.uc.mem_read(OBJECT, 256))
        struct.pack_into('<II', expected, 0x1c, 1920, 720)
        m.run(setter, {RETURN})
        self.assertEqual(m.registers(), before)
        self.assertEqual(m.uc.mem_read(OBJECT, 256), expected)
        self.assertEqual(m.calls, [])

    def test_primary_video_prologues_match_stock_exactly(self):
        self._primary_video(*self.images['utils'][:2], 0x41dc, 0x42a0, 0x3c54, 0x4144)

    def test_family_b_primary_video_matches_stock(self):
        original, revised, _ = self.images_b['utils']
        self._primary_dimensions(revised, 0x13e30)
        self._primary_video(original, revised, 0x14904, 0x149c8, 0x1437c, 0x1486c)

    def _primary_video(self, original, revised, start, stop, process, helper):
        for site, resume in [(start, start+6), (stop, stop+4), (process, process+4)]:
            with self.subTest(site=hex(site)):
                machines = [Machine(original), Machine(revised)]
                for m in machines:
                    m.set(0, OBJECT)
                    m.put(OBJECT + 8, 0x12345678)
                    args = m.registers()[:4]
                    def stock_start(cpu):
                        self.assertEqual(cpu.registers()[:4], args)
                        self.assertEqual(cpu.get(13), STACK - 8)
                        self.assertEqual(cpu.words(STACK - 8, 2), (args[3], RETURN | 1))
                        cpu.external_return(0x7351)
                    m.run(site, {resume}, {helper: stock_start})
                stock, gated = machines
                # LR/r12 are call scratch; the original saved LR and complete stack must match.
                self.assertEqual(gated.registers()[:12], stock.registers()[:12])
                self.assertEqual(gated.get(13), stock.get(13))
                sp = stock.get(13)
                self.assertEqual(gated.uc.mem_read(sp, STACK + 256 - sp),
                                 stock.uc.mem_read(sp, STACK + 256 - sp))
                self.assertEqual(gated.uc.mem_read(OBJECT, 256), stock.uc.mem_read(OBJECT, 256))
                self.assertEqual(gated.calls, stock.calls)

    def test_old_core_marker_is_declined_without_writing_or_dispatching(self):
        m = self.machine('utils')
        m.set(0, 1)
        m.set(1, 3)
        m.run(0x3708, {RETURN})
        self.assertEqual(m.get(0), 0)
        self.assertEqual(m.calls, [])

    def test_stream_bridge_with_matching_missing_or_unpatched_utils(self):
        self._stream_bridge(self.images, self.images_b, 0x11718, 0x3709, 0x13e31, 0x33fc, b'ehr_dispatch\0')
        self._stream_bridge(self.images_b, self.images, 0x117a0, 0x13e31, 0x3709, 0x139c4, b'ehr_dispatch_b\0')

    def _stream_bridge(self, pair, other, site, setter, other_setter, resolver, symbol):
        base = 0x10000000
        table = pair['core'][2]
        for case in ('matched', 'declined', 'missing handler', 'stock', 'mixed', 'stock mixed'):
            with self.subTest(site=hex(site), case=case):
                m = Machine(pair['core'][1])
                mixed = case.endswith('mixed')
                utils = (other if mixed else pair)['utils']
                m.map_image(utils[0 if case.startswith('stock') else 1], base)
                m.set(10, 111)
                stack = bytes(m.uc.mem_read(STACK, 256))
                before = m.registers()

                def resolve_plt(cpu):
                    cpu.uc.reg_write(UC_ARM_REG_PC, base + (other_setter if mixed else setter))

                def lookup(cpu):
                    self.assertEqual(bytes(cpu.uc.mem_read(cpu.get(1), len(symbol))), symbol)
                    cpu.external_return(0 if case == 'missing handler' else HANDLER | 1)

                def handler(cpu):
                    self.assertEqual(cpu.registers()[:2], [1, 3])
                    self.assertEqual(cpu.words(cpu.get(2), 4),
                                     (before[11], before[7], m.words(STACK + 0x58, 1)[0], before[10]))
                    cpu.external_return(int(case == 'matched'))

                target = m.run(site, {site + 4, site + 12},
                               {table[2]: resolve_plt, base + resolver: lookup, HANDLER: handler})
                self.assertEqual(target, site + (12 if case == 'matched' else 4))
                self.assertEqual(m.calls, [table[2]] +
                                 ([base + resolver] if case in ('matched', 'declined', 'missing handler') else []) +
                                 ([HANDLER] if case in ('matched', 'declined') else []))
                before[0] = 1 if case == 'matched' else table[3]
                self.assertEqual(m.registers(), before)
                self.assertEqual(m.uc.mem_read(STACK, 256), stack)

    def test_family_b_control_falls_back_with_missing_or_mismatched_display(self):
        base = 0x10000000
        for name, image, setter in [('A', self.images['utils'][1], 0x3709),
                                    ('stock B', self.images_b['utils'][0], 0x13e31),
                                    ('no handler', self.images_b['utils'][1], 0x13e31)]:
            with self.subTest(name=name):
                m = Machine(self.images_b['core'][1])
                m.map_image(image, base)
                def resolve(cpu):
                    cpu.uc.reg_write(UC_ARM_REG_PC, base + setter)
                externals = {0x67e0: resolve, base + 0x139c4: lambda cpu: cpu.external_return(0)}
                m.set(12, 111)
                before = m.registers()
                stack = bytes(m.uc.mem_read(STACK, 256))
                self.assertEqual(m.run(0xf766, {0xf76a, 0xf786}, externals), 0xf76a)
                before[14] = 11  # OEM sub.w lr,r12,#100
                self.assertEqual(m.registers(), before)
                self.assertEqual(m.uc.mem_read(STACK, 256), stack)
                self.assertEqual(m.calls, [0x67e0] + ([base + 0x139c4] if name == 'no handler' else []))

    def test_secondary_dispatch_and_missing_symbols(self):
        self._secondary_dispatch(self.images['utils'][1], 0x33fc, 0x41dc, 0x42a0, 0x3c54)

    def test_family_b_secondary_dispatch_and_missing_symbols(self):
        image = self.images_b['utils'][1]
        self._secondary_dispatch(image, 0x139c4, 0x14904, 0x149c8, 0x1437c)
        m = Machine(image)
        m.set(0, STACK)
        m.set(1, 0xb101)
        m.set(2, OBJECT)
        def lookup(cpu):
            self.assertEqual(bytes(cpu.uc.mem_read(cpu.get(1), 15)), b'ehr_dispatch_b\0')
            cpu.external_return(HANDLER | 1)
        m.run(0x13e30, {HANDLER}, {0x139c4: lookup})
        self.assertEqual(m.registers()[:3], [1, 1, OBJECT])
        self.assertEqual(m.get(13), STACK)

    def _secondary_dispatch(self, image, resolver, start, stop, process):
        for site, symbol in [(start, 'ehr_screen_start'), (stop, 'ehr_screen_stop'),
                             (process, 'ehr_screen_process')]:
            for available in (True, False):
                with self.subTest(symbol=symbol, available=available):
                    m = Machine(image)
                    m.set(0, OBJECT)
                    m.put(OBJECT + 8, 1)
                    args = m.registers()
                    state = bytes(m.uc.mem_read(OBJECT, 256))
                    stack = bytes(m.uc.mem_read(STACK, 256))
                    def lookup(cpu):
                        self.assertEqual(cpu.get(0), 0xffffffff)
                        name = bytes(cpu.uc.mem_read(cpu.get(1), 64)).split(b'\0')[0]
                        self.assertEqual(name.decode('ascii'), symbol)
                        self.assertEqual(cpu.get(13) % 8, 0)
                        cpu.external_return(HANDLER | 1 if available else 0)
                    def handler(cpu):
                        self.assertEqual(cpu.registers()[:12], args[:12])
                        self.assertEqual(cpu.get(13), STACK)
                        self.assertEqual(cpu.get(14), RETURN | 1)
                        self.assertEqual(cpu.uc.mem_read(STACK, 256), stack)
                        cpu.external_return(0x7654)
                    m.run(site, {RETURN}, {resolver: lookup, HANDLER: handler})
                    expected = 0x7654 if available else 0xffffe5d4
                    self.assertEqual(m.get(0), expected)
                    self.assertEqual(m.registers()[4:12], args[4:12])
                    self.assertEqual(m.get(13), STACK)
                    self.assertEqual(m.uc.mem_read(STACK, 256), stack)
                    self.assertEqual(m.uc.mem_read(OBJECT, 256), state)
                    self.assertEqual(m.calls, [resolver, HANDLER] if available else [resolver])

    def test_core_info_original_result_and_arguments(self):
        original, revised, table = self.images['core']
        info_site = (table[1] & ~1) - 4
        for result in (0, OBJECT):
            with self.subTest(result=result):
                m = self.machine('core')
                args = m.registers()
                stack = bytes(m.uc.mem_read(STACK, 256))
                def info(cpu):
                    self.assertEqual(cpu.registers()[:4], args[:4])
                    cpu.external_return(result)
                def bridge(cpu):
                    self.assertEqual(cpu.registers()[:3], [cpu.get(13), 0xa101, result])
                    self.assertEqual(cpu.get(13) % 8, 0)
                    cpu.external_return(0xdead)
                m.run(info_site, {table[1] & ~1}, {table[0] & ~1: info, table[2] & ~1: bridge})
                self.assertEqual(m.get(0), result)
                self.assertEqual(m.registers()[4:12], args[4:12])
                self.assertEqual(m.get(13), STACK)
                self.assertEqual(m.get(14), args[14])
                self.assertEqual(m.uc.mem_read(STACK, 256), stack)
                self.assertEqual(m.calls, [table[0] & ~1] + ([table[2] & ~1] if result else []))

    def test_core_setup_stack_arguments_and_untouched_registers(self):
        m = self.machine('core')
        table = self.images['core'][2]
        m.put(STACK + 0x70, 0x10203040)
        m.put(STACK + 0x58, 0x50607080)
        before = m.registers()
        stack = bytes(m.uc.mem_read(STACK, 256))
        def bridge(cpu):
            self.assertEqual(cpu.registers()[:2], [cpu.get(13), 0xa102])
            self.assertEqual(cpu.words(cpu.get(2), 2), (0x10203040, 0x50607080))
            self.assertEqual(cpu.get(13) % 8, 0)
            cpu.external_return(0xdead)
        m.run(0x12430, {table[4] & ~1}, {table[2] & ~1: bridge})
        before[0] = table[3]
        self.assertEqual(m.registers(), before)
        self.assertEqual(m.uc.mem_read(STACK, 256), stack)
        self.assertEqual(m.calls, [table[2] & ~1])

    def test_core_stream_handled_and_unhandled_resume(self):
        self._stream_resume(self.images, 0x11718, 0xa103)
        self._stream_resume(self.images_b, 0x117a0, 0xb103)

    def _stream_resume(self, pair, site, operation):
        table = pair['core'][2]
        for handled in (0, 1, 0x7351):
            with self.subTest(site=hex(site), handled=handled):
                m = Machine(pair['core'][1])
                m.put(STACK + 0x58, 0x50607080)
                before = m.registers()
                stack = bytes(m.uc.mem_read(STACK, 256))
                def bridge(cpu):
                    self.assertEqual(cpu.registers()[:2], [cpu.get(13), operation])
                    self.assertEqual(cpu.words(cpu.get(2), 4),
                                     (before[11], before[7], 0x50607080, before[10]))
                    self.assertEqual(cpu.get(13) % 8, 0)
                    cpu.external_return(handled)
                destination = m.run(site, {table[5] & ~1, table[6] & ~1},
                                    {table[2] & ~1: bridge})
                self.assertEqual(destination, table[6 if handled else 5] & ~1)
                before[0] = handled if handled else table[3]
                self.assertEqual(m.registers(), before)
                self.assertEqual(m.uc.mem_read(STACK, 256), stack)
                self.assertEqual(m.calls, [table[2] & ~1])

    def _idle_bridge(self, owner, response):
        def bridge(cpu):
            self.assertEqual(cpu.registers()[:2], [cpu.get(13), 0xa104])
            self.assertEqual(cpu.words(cpu.get(2), 1), (owner,))
            self.assertEqual(cpu.get(13) % 8, 0)
            cpu.external_return(response)
        return bridge

    def test_core_idle_predicate_counts_alternate_only_without_audio_or_primary(self):
        bridge_address = self.images['core'][2][2] & ~1
        for main, alt, primary, registered in ((0, 0, 0, 0), (0, 0, 0, 1),
                                               (1, 0, 0, 0), (0, 1, 0, 0), (0, 0, 1, 0)):
            with self.subTest(main=main, alt=alt, primary=primary, registered=registered):
                stock, gated = self.machine('core', original=True), self.machine('core')
                for m in (stock, gated):
                    m.set(0, OBJECT)
                    m.put(OBJECT + 0x3ec, main)
                    m.put(OBJECT + 0xaa4, alt)
                    m.uc.mem_write(OBJECT + 0x16c4, bytes([primary]))
                stock.run(0xd8e0, {0xd910})
                gated.run(0xd8e0, {0xd910}, {bridge_address: self._idle_bridge(OBJECT, registered)})
                stock_idle = not (main or alt or primary)
                self.assertEqual(stock.words(stock.get(13) + 0x1c, 1), (int(stock_idle),))
                self.assertEqual(gated.words(gated.get(13) + 0x1c, 1), (int(stock_idle and not registered),))
                self.assertEqual(gated.calls, [bridge_address] if stock_idle else [])

    def test_core_idle_screen_preserves_primary_flag_and_counts_owner(self):
        table = self.images['core'][2]
        self.assertEqual(table[7], 0xd901)
        site, resume = 0xd8fa, table[7] & ~1
        bridge_address = table[2] & ~1
        flag = OBJECT + 0x16c4
        # Distinguish the original load base from the callback's r10 argument.
        owner = OBJECT + 0x100
        for raw_flag, response in ((0, 0), (0, 1), (0, 0x7351), (0xa5, 0)):
            with self.subTest(raw_flag=raw_flag, response=response):
                stock, gated = self.machine('core', original=True), self.machine('core')
                flag_word = 0x12345600 | raw_flag
                for m in (stock, gated):
                    m.set(0, OBJECT)
                    m.set(10, owner)
                    m.put(flag, flag_word)
                stack = bytes(gated.uc.mem_read(STACK, 256))

                stock.run(site, {resume})
                gated.run(site, {resume}, {bridge_address: self._idle_bridge(owner, response)})
                expected = stock.registers()
                if not raw_flag and response:
                    expected[6] = 1
                self.assertEqual(gated.registers(), expected)
                self.assertTrue(gated.uc.reg_read(UC_ARM_REG_CPSR) & 0x20)
                self.assertEqual(gated.uc.mem_read(STACK, 256), stack)
                self.assertEqual(gated.words(flag, 1), (flag_word,))
                self.assertEqual(gated.calls, [] if raw_flag else [bridge_address])

    def test_core_teardown_resumes_stock_unless_owner_handles_type_111(self):
        table = self.images['core'][2]
        self.assertEqual(table[8:10], [0xf6df, 0xf6c3])
        site, handled_resume, stock_resume = 0xf6be, table[8] & ~1, table[9] & ~1
        bridge_address = table[2] & ~1
        for stream_type, response in ((111, 1), (111, 0), (110, 1), (112, 1)):
            with self.subTest(stream_type=stream_type, response=response):
                stock, gated = self.machine('core', original=True), self.machine('core')
                for m in (stock, gated):
                    m.set(5, OBJECT)
                    m.set(12, stream_type)
                before = gated.registers()
                stack = bytes(gated.uc.mem_read(STACK, 256))

                def bridge(cpu):
                    self.assertEqual(cpu.registers()[:2], [cpu.get(13), 0xa105])
                    self.assertEqual(cpu.words(cpu.get(2), 1), (OBJECT,))
                    self.assertEqual(cpu.get(13) % 8, 0)
                    cpu.external_return(response)

                stock.run(site, {stock_resume})
                destination = gated.run(site, {handled_resume, stock_resume},
                                        {bridge_address: bridge})
                handled = stream_type == 111 and response == 1
                self.assertEqual(destination, handled_resume if handled else stock_resume)
                self.assertEqual(gated.registers(), before if handled else stock.registers())
                self.assertTrue(gated.uc.reg_read(UC_ARM_REG_CPSR) & 0x20)
                self.assertEqual(gated.uc.mem_read(STACK, 256), stack)
                self.assertEqual(gated.calls, [bridge_address] if stream_type == 111 else [])

    def test_core_full_teardown_always_replays_stock_arguments(self):
        table = self.images['core'][2]
        self.assertEqual(table[10], 0xf75f)
        site, resume = 0xf75a, table[10] & ~1
        bridge_address = table[2] & ~1
        nzcvq = 0xf8000000
        flags = 0xa8000000
        stock = self.machine('core', original=True)
        stock.set(5, OBJECT)
        stock.run(site, {resume})
        expected = stock.registers()
        for response in (0, 1):
            with self.subTest(response=response):
                gated = self.machine('core')
                gated.set(5, OBJECT)
                stack = bytes(gated.uc.mem_read(STACK, 256))
                cpsr = gated.uc.reg_read(UC_ARM_REG_CPSR)
                gated.uc.reg_write(UC_ARM_REG_CPSR, (cpsr & ~nzcvq) | flags)

                def bridge(cpu):
                    self.assertEqual(cpu.registers()[:2], [cpu.get(13), 0xa105])
                    self.assertEqual(cpu.words(cpu.get(2), 1), (OBJECT,))
                    self.assertEqual(cpu.get(13) % 8, 0)
                    cpsr = cpu.uc.reg_read(UC_ARM_REG_CPSR)
                    cpu.uc.reg_write(UC_ARM_REG_CPSR, (cpsr & ~nzcvq) | (nzcvq ^ flags))
                    cpu.external_return(response)

                gated.run(site, {resume}, {bridge_address: bridge})
                self.assertEqual(gated.registers(), expected)
                cpsr = gated.uc.reg_read(UC_ARM_REG_CPSR)
                self.assertTrue(cpsr & 0x20)
                self.assertEqual(cpsr & nzcvq, flags)
                self.assertEqual(gated.uc.mem_read(STACK, 256), stack)
                self.assertEqual(gated.calls, [bridge_address])


if __name__ == '__main__':
    unittest.main()
