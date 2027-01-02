# Copyright 2026 distantsoil
# SPDX-License-Identifier: AGPL-3.0-only
"""Execute the shipped ARM software decoder, not a host replacement.

Run after tools/build_codec.py. Unicorn supplies only libc/OS boundaries; actual
H.264 parsing, reconstruction, NEON and ordering execute from the built library.
"""
import hashlib
import json
import math
import os
from pathlib import Path
import re
import struct
import subprocess
import tempfile
import unittest
from unittest.mock import patch

from tests.test_gates import Machine, ROOT, OBJECT, RETURN, STACK
from native_patch import Elf
from build_codec import MANIFEST, verify_archive
from unicorn import UC_HOOK_CODE
from unicorn.arm_const import UC_ARM_REG_C1_C0_2, UC_ARM_REG_FPEXC, UC_ARM_REG_PC

LIBRARY = ROOT / '.local/build/package/files/libhomeroutes_codec.so'


def sps(width=32, height=32, profile=66, crop=None, scaling=False, poc=0,
        vui=False, interlaced=False, chroma=1, depth=0, sar=(1, 1),
        nal_cpb=1, vcl_cpb=0, color=(0, 1, 1, 1)):
    """Small independently encoded SPS fixtures, including syntax x264 rarely emits."""
    fields = []
    def bits(value, count=1):
        fields.append(format(value, '0%db' % count))
    def ue(value):
        code = format(value + 1, 'b')
        fields.append('0' * (len(code) - 1) + code)
    def se(value):
        ue(2 * abs(value) - (1 if value > 0 else 0))
    bits(profile, 8); bits(0, 8); bits(31, 8); ue(0)
    if profile == 100:
        ue(chroma); ue(depth); ue(depth); bits(0); bits(bool(scaling))
        if scaling:
            for index in range(8):
                bits(1)
                if scaling == 'default':
                    se(-8)
                else:
                    for _ in range(16 if index < 6 else 64):
                        se(scaling if type(scaling) is int else 0)
    ue(0); ue(poc)
    if poc == 0:
        ue(0)
    elif poc == 1:
        bits(0); se(-1); se(1); ue(2); se(-1); se(1)
    ue(1); bits(0); ue(width // 16 - 1); ue(height // 16 - 1)
    bits(not interlaced)
    if interlaced: bits(0)
    bits(1); bits(crop is not None)
    if crop is not None:
        for offset in crop: ue(offset)
    bits(vui)
    if vui:
        bits(1); bits(255, 8); bits(sar[0], 16); bits(sar[1], 16)  # extended SAR
        bits(0)  # overscan
        bits(1); bits(5, 3); bits(color[0]); bits(1)
        for component in color[1:]: bits(component, 8)
        bits(1); ue(0); ue(0)  # chroma location
        bits(1); bits(1001, 32); bits(60000, 32); bits(1)
        for count in (nal_cpb, vcl_cpb):
            bits(bool(count))
            if count:
                ue(count - 1); bits(0, 8)
                for index in range(count):
                    ue(index + 1); ue(index + 2); bits(index & 1)
                bits(0, 20)
        if nal_cpb or vcl_cpb: bits(0)  # low_delay_hrd_flag
        bits(0)  # pic_struct_present_flag
        bits(1); bits(1); ue(0); ue(0); ue(10); ue(10); ue(0); ue(1)
    bits(1)
    payload = ''.join(fields)
    payload += '0' * (-len(payload) % 8)
    rbsp = bytes(int(payload[i:i + 8], 2) for i in range(0, len(payload), 8))
    escaped, zeros = bytearray(), 0
    for value in rbsp:
        if zeros == 2 and value <= 3:
            escaped.append(3)
            zeros = 0
        escaped.append(value)
        zeros = zeros + 1 if value == 0 else 0
    return b'\x00\x00\x01\x67' + escaped


class DecoderSourceTests(unittest.TestCase):
    def test_source_archive_rejects_changed_bytes(self):
        original = b'pinned archive'
        with tempfile.TemporaryDirectory() as temporary, patch.dict(
                MANIFEST, archive_sha256=hashlib.sha256(original).hexdigest()):
            archive = Path(temporary) / 'release.tar.xz'
            archive.write_bytes(original)
            verify_archive(archive)
            archive.write_bytes(original + b' changed')
            with self.assertRaisesRegex(ValueError, 'SHA-256 mismatch'):
                verify_archive(archive)


class DecoderMachine:
    def __init__(self):
        image = LIBRARY.read_bytes()
        self.elf = Elf(image)
        debug = (ROOT / '.local/build/codec/libhomeroutes_codec-test.so').read_bytes()
        debug_elf = Elf(debug)
        for section in debug_elf.sections:
            if section[1] != 2:
                continue
            strings = debug_elf.sections[section[6]]
            table = debug[strings[4]:strings[4] + strings[5]]
            for offset in range(section[4], section[4] + section[5], 16):
                name, value, _, _, _, defined = struct.unpack_from('<IIIBBH', debug, offset)
                if name and defined:
                    text = table[name:table.index(b'\0', name)].decode()
                    self.elf.symbols[text] = value
        self.m = Machine(image)
        self.uc = self.m.uc
        self.uc.reg_write(UC_ARM_REG_C1_C0_2, 0xf00000)
        self.uc.reg_write(UC_ARM_REG_FPEXC, 0x40000000)
        self.uc.mem_map(STACK - 0x80000, 0x78000)
        self.uc.mem_map(0x10000000, 64 * 1024 * 1024)
        self.heap = 0x10000000
        self.allocations = {}
        self.peak_bytes = 0
        self.externals = {}
        self.properties = {}
        self.property_writes = []
        self.cpu_read = False
        self.once_returns = []
        self.decode_calls = 0
        self.window_calls = []
        self.window_buffer = None
        for section in self.elf.sections:
            if section[1] != 9:
                continue
            symbols = self.elf.sections[section[6]]
            strings = self.elf.sections[symbols[6]]
            table = image[strings[4]:strings[4] + strings[5]]
            for offset in range(section[4], section[4] + section[5], 8):
                address, info = struct.unpack_from('<II', image, offset)
                kind, index = info & 255, info >> 8
                if kind == 23:
                    continue
                if kind not in (21, 22):
                    raise AssertionError(f'Unexpected relocation {kind}')
                name_at, value, _, _, _, defined = struct.unpack_from('<IIIBBH', image, symbols[4] + index * 16)
                name = table[name_at:table.index(b'\0', name_at)].decode()
                if defined:
                    self.m.put(address, value)
                else:
                    target = RETURN + 0x100 + len(self.externals) * 4
                    self.externals[target] = name
                    self.m.put(address, target | 1)
        self.hook = self.uc.hook_add(UC_HOOK_CODE, self.external, begin=RETURN, end=RETURN + 4095)
        self.intercept('avcodec_send_packet', self.codec_entered)

    def intercept(self, symbol, callback):
        matches = {value & ~1 for name, value in self.elf.symbols.items() if symbol in name}
        if len(matches) != 1:
            raise AssertionError(f'Expected one native boundary for {symbol}, found {matches}')
        address = matches.pop()
        return self.uc.hook_add(UC_HOOK_CODE, callback, begin=address, end=address)

    def codec_entered(self, uc, address, size, context):
        self.decode_calls += 1

    def allocate(self, size):
        pointer = self.heap
        self.heap += (max(size, 1) + 15) & ~15
        if self.heap >= 0x14000000:
            raise AssertionError('Decoder exceeded bounded test heap')
        self.allocations[pointer] = size
        self.peak_bytes = max(self.peak_bytes, sum(self.allocations.values()))
        return pointer

    def text(self, pointer):
        value = bytearray()
        while True:
            byte = bytes(self.uc.mem_read(pointer + len(value), 1))
            if byte == b'\0': return bytes(value)
            value += byte

    def external(self, uc, address, size, context):
        if address == RETURN:
            uc.emu_stop()
            return
        if address == RETURN + 0xe00:
            self.m.set(14, self.once_returns.pop())
            self.m.external_return(0)
            return
        name = self.externals[address]
        a, b, c = (self.m.get(i) for i in range(3))
        result = 0
        if name in ('malloc', 'calloc'):
            result = self.allocate(a if name == 'malloc' else a * b)
            if name == 'calloc': uc.mem_write(result, bytes(a * b))
        elif name == 'free':
            if a: self.allocations.pop(a)
        elif name == 'posix_memalign':
            raw = self.allocate(c + b - 1)
            pointer = (raw + b - 1) & ~(b - 1)
            self.allocations.pop(raw)
            self.allocations[pointer] = c
            self.m.put(a, pointer)
        elif name == 'realloc':
            if b:
                result = self.allocate(b)
                if a: uc.mem_write(result, bytes(uc.mem_read(a, min(b, self.allocations[a]))))
            if a: self.allocations.pop(a)
        elif name == 'getauxval':
            # ARMv7 with NEON and VFPv3; otherwise FFmpeg falls back to scalar.
            result = (1 << 12) | (1 << 13) | (1 << 6) if a == 16 else 0
        elif name == 'pthread_once':
            if not self.m.words(a, 1)[0]:
                self.m.put(a, 1)
                self.once_returns.append(self.m.get(14))
                self.m.set(14, RETURN + 0xe01)
                uc.reg_write(UC_ARM_REG_PC, b)
                return
        elif name in ('llrint', 'frexp', 'ldexp', 'scalbn', 'sin', 'cos', 'sincos', 'pow',
                      'exp', 'exp2', 'log', 'sqrt', 'floor', 'ceil', 'round', 'trunc',
                      'atan', 'atan2', 'acos', 'asin', 'sinh', 'cosh', 'tanh', 'tan', 'fabs', 'hypot', 'fmod'):
            value = struct.unpack('<d', struct.pack('<II', a, b))[0]
            if name == 'llrint':
                packed = struct.pack('<q', round(value))
            elif name == 'sincos':
                uc.mem_write(c, struct.pack('<d', math.sin(value)))
                uc.mem_write(self.m.get(3), struct.pack('<d', math.cos(value)))
                self.m.external_return(0)
                return
            else:
                if name == 'frexp':
                    output, exponent = math.frexp(value)
                    self.m.put(c, exponent & 0xffffffff)
                elif name in ('ldexp', 'scalbn'):
                    output = math.ldexp(value, struct.unpack('<i', struct.pack('<I', c))[0])
                elif name in ('pow', 'atan2', 'hypot', 'fmod'):
                    second = struct.unpack('<d', struct.pack('<II', c, self.m.get(3)))[0]
                    output = getattr(math, name)(value, second)
                elif name == 'round':
                    output = math.copysign(math.floor(abs(value) + 0.5), value)
                else:
                    output = getattr(math, name)(value)
                packed = struct.pack('<d', output)
            low, high = struct.unpack('<II', packed)
            self.m.external_return(low)
            self.m.set(1, high)
            return
        elif name == 'bsearch':
            # H.264 uses FFmpeg's descriptor table keyed by the first int in each record.
            stride = self.m.get(3)
            assert self.m.words(self.m.get(13), 1)[0] == self.elf.symbol('descriptor_compare')
            key = self.m.words(a, 1)[0]
            lo, hi = 0, c
            while lo < hi:
                mid = (lo + hi) // 2
                pointer = b + stride * mid
                value = self.m.words(pointer, 1)[0]
                if key == value:
                    result = pointer
                    break
                if key > value: lo = mid + 1
                else: hi = mid
        elif name == 'sscanf':
            assert self.text(b) == b'x264 - core %d'
            match = re.match(rb'x264\s*-\s*core\s*([+-]?\d+)', self.text(a))
            if match:
                self.m.put(c, int(match[1]) & 0xffffffff)
                result = 1
        elif name == 'clock_gettime':
            self.m.put(b, 1, 0)
        elif name == '__errno':
            result = OBJECT + 512
        elif name in ('getenv', 'isatty'):
            pass
        elif name in ('memchr', 'strchr'):
            data = bytes(uc.mem_read(a, c)) if name == 'memchr' else self.text(a) + b'\0'
            index = data.find(bytes([b & 255]))
            result = a + index if index >= 0 else 0
        elif name in ('memcpy', 'memmove') or name.startswith(('__aeabi_memcpy', '__aeabi_memmove')):
            uc.mem_write(a, bytes(uc.mem_read(b, c)))
            result = a
        elif name.startswith('__aeabi_memclr'):
            uc.mem_write(a, bytes(b))
        elif name.startswith('__aeabi_memset'):
            uc.mem_write(a, bytes([c & 255]) * b)
        elif name == 'memset':
            uc.mem_write(a, bytes([b & 255]) * c)
            result = a
        elif name == 'gettimeofday':
            self.m.put(a, 1, 0)
        elif name == 'vsnprintf':
            # No codec decisions depend on log text.
            if b: uc.mem_write(a, b'\0')
        elif name == 'fprintf':
            pass
        elif name == 'snprintf':
            arguments = iter([self.m.get(3), *self.m.words(self.m.get(13), 20)])
            def substitute(match):
                value = next(arguments)
                if match[1] == b's':
                    return self.text(value)
                if match[1] == b'd' and value & 0x80000000:
                    value -= 0x100000000
                return str(value).encode('ascii')
            formatted = re.sub(rb'%([sdu])', substitute, self.text(c))
            if b: uc.mem_write(a, formatted[:b - 1] + b'\0')
            result = len(formatted)
        elif name == '__system_property_get':
            value = self.properties.get(self.text(a).decode(), '').encode()
            uc.mem_write(b, value + b'\0')
            result = len(value)
        elif name == '__system_property_set':
            key, value = self.text(a).decode(), self.text(b).decode()
            if len(value.encode()) >= 92:
                raise AssertionError('Property exceeds API19 value limit')
            self.properties[key] = value
            self.property_writes.append((key, value))
        elif name == 'fopen':
            if self.text(a) != b'/proc/cpuinfo': raise AssertionError('Unexpected filesystem access')
            result = 0x1234
            self.cpu_read = False
        elif name == 'fgets':
            if not self.cpu_read:
                uc.mem_write(a, b'Features\t: neon vfpv3 \n\0')
                result = a
                self.cpu_read = True
        elif name == 'fclose':
            pass
        elif name == 'ANativeWindow_fromSurface':
            self.window_calls.append('acquire')
            result = 0x1234
        elif name == 'ANativeWindow_release':
            self.window_calls.append('release')
        elif name == 'ANativeWindow_setBuffersGeometry':
            self.window_calls.append('geometry')
            result = -1 if self.window_buffer is None else 0
        elif name == 'ANativeWindow_lock':
            self.window_calls.append('lock')
            width, height, stride, pixels = self.window_buffer
            self.m.put(b, width, height, stride, 1, pixels)
        elif name == 'ANativeWindow_unlockAndPost':
            self.window_calls.append('post')
        elif name == 'strlen':
            result = len(self.text(a))
        elif name == 'strncpy':
            uc.mem_write(a, self.text(b)[:c].ljust(c, b'\0'))
            result = a
        elif name == 'memcmp':
            left, right = bytes(uc.mem_read(a, c)), bytes(uc.mem_read(b, c))
            result = (left > right) - (left < right)
        elif name == 'strstr':
            offset = self.text(a).find(self.text(b))
            result = a + offset if offset >= 0 else 0
        elif name == 'sched_getaffinity':
            uc.mem_write(c, bytes(b))
            self.m.put(c, 1)
        elif name == '__sched_cpucount':
            result = 1
        elif name in ('pthread_mutex_init', 'pthread_mutex_destroy', 'pthread_mutex_lock',
                      'pthread_mutex_unlock', 'pthread_cond_init', 'pthread_cond_destroy',
                      'pthread_cond_signal', 'pthread_cond_broadcast',
                      'sem_init', 'sem_destroy', '__cxa_atexit', '__cxa_finalize'):
            pass
        else:
            raise AssertionError('Unexpected external call: ' + name)
        self.m.external_return(result & 0xffffffff)

    def call(self, name, *args):
        self.m.set(13, STACK)
        for index, value in enumerate(args):
            if index < 4:
                self.m.set(index, value & 0xffffffff)
            else:
                self.m.put(STACK + (index - 4) * 4, value & 0xffffffff)
        self.m.set(14, RETURN | 1)
        self.uc.emu_start(self.elf.symbol(name), RETURN + 4096, timeout=8_000_000, count=130_000_000)
        if self.uc.reg_read(UC_ARM_REG_PC) != RETURN:
            raise AssertionError('Decoder did not return within bounded execution')
        result = self.m.get(0)
        return result - 0x100000000 if result & 0x80000000 else result

    def picture(self):
        y, u, v, width, height, ys, cs = self.m.words(OBJECT, 7)
        result = bytearray()
        for pointer, stride, w, h in ((y, ys, width, height), (u, cs, width // 2, height // 2), (v, cs, width // 2, height // 2)):
            for row in range(h): result += self.uc.mem_read(pointer + row * stride, w)
        return width, height, bytes(result)


class CodecTests(unittest.TestCase):
    def test_actual_arm_baseline_main_high(self):
        with tempfile.TemporaryDirectory(prefix='homeroutes-codec-') as temporary:
            folder = Path(temporary)
            for profile in ('baseline', 'main', 'high'):
                with self.subTest(profile=profile):
                    bitstream, reference = folder / (profile + '.h264'), folder / (profile + '.yuv')
                    subprocess.run(['ffmpeg', '-v', 'error', '-f', 'lavfi', '-i',
                                    'testsrc2=size=32x32:rate=6', '-frames:v', '6', '-an',
                                    '-c:v', 'libx264', '-profile:v', profile, '-pix_fmt', 'yuv420p',
                                    '-x264-params', 'aud=1:threads=1:keyint=6:scenecut=0:bframes=' + ('0' if profile == 'baseline' else '2'),
                                    '-f', 'h264', str(bitstream)], check=True)
                    subprocess.run(['ffmpeg', '-v', 'error', '-i', str(bitstream), '-f', 'rawvideo',
                                    '-pix_fmt', 'yuv420p', str(reference)], check=True)
                    probe = json.loads(subprocess.check_output([
                        'ffprobe', '-v', 'error', '-show_entries', 'stream=profile:frame=pict_type',
                        '-of', 'json', str(bitstream)]))
                    self.assertEqual(probe['streams'][0]['profile'],
                                     {'baseline': 'Constrained Baseline', 'main': 'Main', 'high': 'High'}[profile])
                    if profile != 'baseline':
                        self.assertIn('B', [frame['pict_type'] for frame in probe['frames']])
                    encoded = bitstream.read_bytes()
                    boundaries = [match.start() for match in re.finditer(b'\x00\x00\x00\x01\x09', encoded)]
                    self.assertEqual(len(boundaries), 6)
                    boundaries.append(len(encoded))
                    decoder = DecoderMachine()
                    handle = decoder.call('hr_decoder_create', 32, 32)
                    self.assertNotEqual(handle, 0)
                    scratch = decoder.allocate(len(encoded))
                    decoded = bytearray()
                    try:
                        for begin, end in zip(boundaries, boundaries[1:]):
                            packet = encoded[begin:end]
                            if begin == 0:
                                starts = list(re.finditer(b'\x00\x00(?:\x00)?\x01', packet))
                                header, access_unit = bytearray(), bytearray()
                                for index, match in enumerate(starts):
                                    stop = starts[index + 1].start() if index + 1 < len(starts) else len(packet)
                                    destination = header if packet[match.end()] & 31 in (7, 8) else access_unit
                                    destination += packet[match.start():stop]
                                decoder.uc.mem_write(scratch, bytes(header))
                                self.assertEqual(decoder.call('hr_decoder_decode', handle, scratch, len(header), OBJECT), 0)
                                packet = bytes(access_unit)
                            decoder.uc.mem_write(scratch, packet)
                            status = decoder.call('hr_decoder_decode', handle, scratch, len(packet), OBJECT)
                            self.assertGreaterEqual(status, 0)
                            if status:
                                width, height, pixels = decoder.picture()
                                self.assertEqual((width, height), (32, 32))
                                decoded += pixels
                        for _ in range(6):
                            status = decoder.call('hr_decoder_decode', handle, 0, 0, OBJECT)
                            self.assertGreaterEqual(status, 0)
                            if not status: break
                            decoded += decoder.picture()[2]
                        self.assertEqual(bytes(decoded), reference.read_bytes())
                    finally:
                        decoder.call('hr_decoder_destroy', handle)
                    order = decoder.properties['sys.ehr.order']
                    self.assertRegex(order, r'^end au=6 idr=1 last=1 out=6 seq=[1-6] g/b/d/u=\d+/\d+/0/0$')
                    if profile == 'baseline':
                        self.assertTrue(order.endswith('seq=6 g/b/d/u=0/0/0/0'), order)
                    else:
                        self.assertGreater(int(order.split('g/b/d/u=')[-1].split('/')[1]), 0, order)
                    decoder.allocations.pop(scratch)
                    self.assertFalse(decoder.allocations, 'Decoder leaked native allocations')
                    print(f'{profile}: 6 exact-reference frames, peak native allocations {decoder.peak_bytes} bytes (32x32 fixture)')

    def test_sps_preflight_profiles_scaling_poc_vui_and_minimal_padding(self):
        fixtures = [
            (32, 32, sps(profile=profile, poc=poc, scaling=profile == 100, vui=True))
            for profile in (66, 77, 100) for poc in (0, 1, 2)
        ]
        fixtures += [(30, 30, sps(crop=(0, 1, 0, 1))),
                     (32, 32, sps(profile=100, scaling='default')),
                     (832, 720, sps(width=832, height=720))]
        fixtures += [(32, 32, sps(vui=True, sar=sar)) for sar in ((0, 1), (1, 0), (0, 0))]
        for width, height, packet in fixtures:
            with self.subTest(width=width, height=height, packet=packet):
                decoder = DecoderMachine()
                handle = decoder.call('hr_decoder_create', width, height)
                self.assertNotEqual(handle, 0)
                scratch = decoder.allocate(len(packet))
                decoder.uc.mem_write(scratch, packet)
                try:
                    self.assertEqual(decoder.call('hr_decoder_decode', handle, scratch, len(packet), OBJECT), 0)
                finally:
                    decoder.call('hr_decoder_destroy', handle)
                decoder.allocations.pop(scratch)
                self.assertFalse(decoder.allocations)

    def test_multi_cpb_hrd_is_bounded_by_preflight(self):
        decoder = DecoderMachine()
        handle = decoder.call('hr_decoder_create', 32, 32)
        scratch = decoder.allocate(4096)
        try:
            for count in (2, 32):
                for nal_cpb, vcl_cpb in ((count, 0), (0, count), (count, count)):
                    with self.subTest(nal_cpb=nal_cpb, vcl_cpb=vcl_cpb):
                        packet = sps(vui=True, nal_cpb=nal_cpb, vcl_cpb=vcl_cpb)
                        decoder.uc.mem_write(scratch, packet)
                        self.assertEqual(decoder.call('hr_decoder_decode', handle, scratch, len(packet), OBJECT), 0)
                        for truncated in (packet[:len(packet) // 2], packet[:-1]):
                            decoder.uc.mem_write(scratch, truncated)
                            calls, heap = decoder.decode_calls, decoder.heap
                            self.assertLess(decoder.call('hr_decoder_decode', handle, scratch, len(truncated), OBJECT), 0)
                            self.assertEqual(decoder.decode_calls, calls)
                            self.assertEqual(decoder.heap, heap)
            for nal_cpb, vcl_cpb in ((33, 0), (0, 33), (33, 33)):
                with self.subTest(invalid_nal_cpb=nal_cpb, invalid_vcl_cpb=vcl_cpb):
                    packet = sps(vui=True, nal_cpb=nal_cpb, vcl_cpb=vcl_cpb)
                    decoder.uc.mem_write(scratch, packet)
                    calls, heap = decoder.decode_calls, decoder.heap
                    self.assertLess(decoder.call('hr_decoder_decode', handle, scratch, len(packet), OBJECT), 0)
                    self.assertEqual(decoder.decode_calls, calls)
                    self.assertEqual(decoder.heap, heap)
        finally:
            decoder.call('hr_decoder_destroy', handle)
        decoder.allocations.pop(scratch)
        self.assertFalse(decoder.allocations)

    def test_configuration_prefix_is_bounded_before_copying(self):
        decoder = DecoderMachine()
        handle = decoder.call('hr_decoder_create', 32, 32)
        packet = b'\x00\x00\x00\x01\x0c' + b'\xff' * (65536 - 6) + b'\x80'
        scratch = decoder.allocate(len(packet))
        decoder.uc.mem_write(scratch, packet)
        try:
            self.assertEqual(decoder.call('hr_decoder_decode', handle, scratch, len(packet), OBJECT), 0)
            heap = decoder.heap
            self.assertLess(decoder.call('hr_decoder_decode', handle, scratch, len(packet), OBJECT), 0)
            self.assertEqual(decoder.heap, heap)
            self.assertEqual(decoder.decode_calls, 0)
        finally:
            decoder.call('hr_decoder_destroy', handle)
        decoder.allocations.pop(scratch)
        self.assertFalse(decoder.allocations)

    def test_vcl_count_budget_accepts_real_boundary_and_rejects_excess_before_decode(self):
        with tempfile.TemporaryDirectory(prefix='homeroutes-slices-') as temporary:
            for width, height in ((16, 16), (30, 30)):
                with self.subTest(width=width, height=height):
                    bitstream = Path(temporary) / f'{width}x{height}.h264'
                    subprocess.run(['ffmpeg', '-v', 'error', '-f', 'lavfi', '-i',
                                    f'testsrc2=size={width}x{height}:rate=2', '-frames:v', '2', '-an',
                                    '-c:v', 'libx264', '-profile:v', 'baseline', '-pix_fmt', 'yuv420p',
                                    '-x264-params', 'aud=1:threads=1:keyint=2:scenecut=0:bframes=0:slice-max-mbs=1',
                                    '-f', 'h264', str(bitstream)], check=True)
                    encoded = bitstream.read_bytes()
                    boundaries = [match.start() for match in re.finditer(b'\x00\x00\x00\x01\x09', encoded)]
                    self.assertEqual(len(boundaries), 2)
                    boundaries.append(len(encoded))
                    decoder = DecoderMachine()
                    handle = decoder.call('hr_decoder_create', width, height)
                    self.assertNotEqual(handle, 0)
                    scratch = decoder.allocate(len(encoded) * 2)
                    first_slice = None
                    try:
                        for frame, (begin, end) in enumerate(zip(boundaries, boundaries[1:])):
                            packet = encoded[begin:end]
                            starts = list(re.finditer(b'\x00\x00(?:\x00)?\x01', packet))
                            slices = []
                            for index, match in enumerate(starts):
                                stop = starts[index + 1].start() if index + 1 < len(starts) else len(packet)
                                if packet[match.end()] & 31 in (1, 5):
                                    self.assertEqual(packet[match.end()] & 31, 5 if frame == 0 else 1)
                                    slices.append(packet[match.start():stop])
                            self.assertEqual(len(slices), ((width + 15) // 16) * ((height + 15) // 16))
                            if first_slice is None: first_slice = slices[0]
                            # Also counts mixed type-1/type-5 input rather than giving each type its own budget.
                            excessive = packet + first_slice
                            decoder.uc.mem_write(scratch, excessive)
                            calls, heap = decoder.decode_calls, decoder.heap
                            self.assertLess(decoder.call('hr_decoder_decode', handle, scratch, len(excessive), OBJECT), 0)
                            self.assertEqual(decoder.decode_calls, calls)
                            self.assertEqual(decoder.heap, heap)
                            decoder.uc.mem_write(scratch, packet)
                            self.assertEqual(decoder.call('hr_decoder_decode', handle, scratch, len(packet), OBJECT), 1)
                            self.assertEqual(decoder.decode_calls, calls + 1)
                            self.assertEqual(decoder.picture()[:2], (width, height))
                    finally:
                        decoder.call('hr_decoder_destroy', handle)
                    decoder.allocations.pop(scratch)
                    self.assertFalse(decoder.allocations)

    def test_rejected_parameter_sets_never_enter_allocating_decoder(self):
        valid = sps()
        complex_sps = sps(profile=100, scaling=True, poc=1, vui=True)
        rejected = [
            ('initial oversized', 832, 720, sps(width=1920, height=1088)),
            ('coded size hidden by crop', 832, 720,
             sps(width=848, height=720, crop=(0, 8, 0, 0))),
            ('unnecessary padding', 30, 30, sps(width=48, crop=(0, 9, 0, 1))),
            ('output mismatch', 32, 32, sps(width=16)),
            ('empty crop', 32, 32, sps(crop=(0, 16, 0, 0))),
            ('crop overflow', 32, 32, sps(crop=(0, 0x7fffffff, 0, 0))),
            ('interlaced', 32, 32, sps(interlaced=True)),
            ('high bit depth', 32, 32, sps(profile=100, depth=2)),
            ('wrong chroma', 32, 32, sps(profile=100, chroma=0)),
            ('scaling delta overflow', 32, 32, sps(profile=100, scaling=128)),
            ('invalid picture order', 32, 32, sps(poc=3)),
            ('unsupported profile', 32, 32, sps(profile=88)),
            ('unsupported subset SPS', 32, 32, valid[:3] + b'\x6f' + valid[4:]),
            ('unsupported extension SPS', 32, 32, valid[:3] + b'\x6d' + valid[4:]),
            ('forbidden bit', 32, 32, valid[:3] + b'\xe7' + valid[4:]),
            ('zero NAL ref idc', 32, 32, valid[:3] + b'\x07' + valid[4:]),
            ('overlong Exp-Golomb', 32, 32, valid[:7] + b'\0' * 8 + b'\x80'),
            ('invalid emulation prevention', 32, 32, valid[:7] + b'\0\0\x03\x04\x80'),
            ('truncated emulation prevention', 32, 32, valid[:7] + b'\0\0\x03'),
            ('junk after RBSP', 32, 32, valid + b'\x80'),
        ]
        for fixture in (valid, complex_sps):
            rejected.extend(('truncated SPS %d/%d' % (length, len(fixture)), 32, 32, fixture[:length])
                            for length in range(1, len(fixture)))
        decoder = DecoderMachine()
        scratch = decoder.allocate(4096)
        handles = {}
        try:
            for label, width, height, packet in rejected:
                with self.subTest(case=label):
                    if (width, height) not in handles:
                        handles[width, height] = decoder.call('hr_decoder_create', width, height)
                    handle = handles[width, height]
                    self.assertNotEqual(handle, 0)
                    decoder.uc.mem_write(scratch, packet)
                    calls, heap = decoder.decode_calls, decoder.heap
                    self.assertLess(decoder.call('hr_decoder_decode', handle, scratch, len(packet), OBJECT), 0)
                    self.assertEqual(decoder.decode_calls, calls, 'Rejected bytes reached libavcodec')
                    self.assertEqual(decoder.heap, heap, 'Rejected bytes allocated decoder memory')
        finally:
            for handle in handles.values():
                decoder.call('hr_decoder_destroy', handle)

    def test_all_in_band_sps_are_checked_before_any_bytes_are_decoded(self):
        decoder = DecoderMachine()
        handle = decoder.call('hr_decoder_create', 32, 32)
        scratch = decoder.allocate(4096)
        valid = sps()
        decoder.uc.mem_write(scratch, valid)
        self.assertEqual(decoder.call('hr_decoder_decode', handle, scratch, len(valid), OBJECT), 0)
        try:
            for bad in (sps(width=848, height=720), sps(width=48, crop=(0, 8, 0, 0)), valid[:-1]):
                # An already valid SPS and slice cannot be processed before the later replacement is checked.
                packet = valid + b'\x00\x00\x01\x65\x80' + bad
                decoder.uc.mem_write(scratch, packet)
                calls, heap = decoder.decode_calls, decoder.heap
                self.assertLess(decoder.call('hr_decoder_decode', handle, scratch, len(packet), OBJECT), 0)
                self.assertEqual(decoder.decode_calls, calls)
                self.assertEqual(decoder.heap, heap)
            decoder.uc.mem_write(scratch, valid)
            self.assertEqual(decoder.call('hr_decoder_decode', handle, scratch, len(valid), OBJECT), 0)
        finally:
            decoder.call('hr_decoder_destroy', handle)

    def test_creation_rejects_unsupported_dimensions_without_allocating(self):
        decoder = DecoderMachine()
        for width, height in ((0, 720), (832, 0), (-2, 32), (834, 720), (832, 722), (31, 32), (32, 31),
                              (1280, 720)):
            with self.subTest(width=width, height=height):
                heap = decoder.heap
                self.assertEqual(decoder.call('hr_decoder_create', width, height), 0)
                self.assertEqual(decoder.call('Java_ev_homeroutes_Video_decoderCreate',
                                              0, 0, 0, width, height), 0)
                self.assertEqual(decoder.heap, heap)

    def test_auxiliary_rejects_other_wide_dimensions_before_allocation(self):
        decoder = DecoderMachine()
        for width, height in ((834, 720), (1264, 720), (1280, 704), (1280, 736), (1296, 720)):
            with self.subTest(width=width, height=height):
                heap = decoder.heap
                self.assertEqual(decoder.call('hr_decoder_create_aux', width, height), 0)
                self.assertEqual(decoder.call('Java_ev_homeroutes_Video_decoderCreateAa',
                                              0, 0, 1, width, height), 0)
                self.assertEqual(decoder.heap, heap)
                self.assertFalse(decoder.window_calls)

    def test_carplay_reduced_picture_excludes_coded_padding(self):
        # A 540-line picture occupies 544 coded rows. Only the visible rows belong on Home.
        packet = subprocess.check_output([
            'ffmpeg', '-v', 'error', '-f', 'lavfi', '-i', 'smptebars=size=624x540',
            '-frames:v', '1', '-c:v', 'libx264', '-profile:v', 'baseline',
            '-x264-params', 'threads=1', '-f', 'h264', 'pipe:1'])
        decoder = DecoderMachine()
        handle = decoder.call('hr_decoder_create', 624, 540)
        self.assertNotEqual(handle, 0)
        try:
            scratch = decoder.allocate(len(packet))
            decoder.uc.mem_write(scratch, packet)
            self.assertEqual(decoder.call('hr_decoder_decode', handle, scratch, len(packet), OBJECT), 1)
            self.assertEqual(decoder.picture()[:2], (624, 540))
        finally:
            decoder.call('hr_decoder_destroy', handle)

    def test_auxiliary_decodes_720p_only_with_matching_sps(self):
        packet = subprocess.check_output([
            'ffmpeg', '-v', 'error', '-f', 'lavfi', '-i', 'color=black:size=1280x720',
            '-frames:v', '1', '-c:v', 'libx264', '-profile:v', 'baseline',
            '-x264-params', 'threads=1', '-f', 'h264', 'pipe:1'])
        decoder = DecoderMachine()
        handle = decoder.call('hr_decoder_create_aux', 1280, 720)
        self.assertNotEqual(handle, 0)
        scratch = decoder.allocate(len(packet))
        try:
            for invalid in (sps(832, 720), sps(1280, 704), sps(1296, 720, crop=(0, 8, 0, 0))):
                decoder.uc.mem_write(scratch, invalid)
                self.assertLess(decoder.call('hr_decoder_decode', handle, scratch, len(invalid), OBJECT), 0)
            decoder.uc.mem_write(scratch, packet)
            self.assertEqual(decoder.call('hr_decoder_decode', handle, scratch, len(packet), OBJECT), 1)
            self.assertEqual(decoder.m.words(OBJECT + 12, 2), (1280, 720))
        finally:
            decoder.call('hr_decoder_destroy', handle)

    def test_decoded_output_mismatch_is_not_exposed(self):
        decoder = DecoderMachine()
        handle = decoder.call('hr_decoder_create', 32, 32)
        plane = decoder.allocate(48 * 32)
        def wrong_output(uc, address, size, context):
            frame = decoder.m.get(1)
            decoder.m.put(frame, plane, plane, plane)
            decoder.m.put(frame + 32, 48, 24, 24)
            decoder.m.put(frame + 68, 48, 32, 0, 0)  # ARM AVFrame: dimensions, samples, I420
            decoder.m.external_return(0)
        hook = decoder.intercept('avcodec_receive_frame', wrong_output)
        try:
            self.assertLess(decoder.call('hr_decoder_decode', handle, 0, 0, OBJECT), 0)
            self.assertEqual(decoder.m.words(OBJECT, 7), (0,) * 7)
        finally:
            decoder.uc.hook_del(hook)
            decoder.call('hr_decoder_destroy', handle)

    def test_invalid_planes_and_strides_are_not_exposed_to_diagnostics(self):
        decoder = DecoderMachine()
        handle = decoder.call('hr_decoder_create', 32, 32)
        plane = decoder.allocate(32 * 32)
        for planes, stride in (((0, plane, plane), (32, 16)), ((plane, 0, plane), (32, 16)),
                               ((plane, plane, 0), (32, 16)), ((plane, plane, plane), (31, 16)),
                               ((plane, plane, plane), (32, 15))):
            with self.subTest(planes=planes, stride=stride):
                def wrong_output(uc, address, size, context):
                    frame = decoder.m.get(1)
                    decoder.m.put(frame, *planes)
                    decoder.m.put(frame + 32, stride[0], stride[1], stride[1])
                    decoder.m.put(frame + 68, 32, 32, 0, 0)
                    decoder.m.external_return(0)
                hook = decoder.intercept('avcodec_receive_frame', wrong_output)
                try:
                    self.assertLess(decoder.call('hr_decoder_decode', handle, 0, 0, OBJECT), 0)
                    self.assertEqual(decoder.m.words(OBJECT, 7), (0,) * 7)
                finally:
                    decoder.uc.hook_del(hook)
        decoder.call('hr_decoder_destroy', handle)

    def test_color_signal_is_retained_only_for_accepted_sps(self):
        decoder = DecoderMachine()
        handle = decoder.call('hr_decoder_create', 32, 32)
        scratch = decoder.allocate(1024)
        def feed(packet):
            decoder.uc.mem_write(scratch, packet)
            return decoder.call('hr_decoder_decode', handle, scratch, len(packet), OBJECT)
        key = 'sys.ehr.colors'
        try:
            self.assertEqual(feed(sps()), 0)
            self.assertEqual(decoder.properties[key], 'fmt=-1 full=-1 pri=-1 trc=-1 mat=-1')
            packet = sps(vui=True, color=(1, 9, 16, 6))
            self.assertEqual(feed(packet), 0)
            self.assertEqual(decoder.properties[key], 'fmt=5 full=1 pri=9 trc=16 mat=6')
            self.assertLess(feed(sps(vui=True) + b'\x00\x00\x01\x6f\x80'), 0)
            self.assertEqual(feed(packet), 0)
            seen = [value for name, value in decoder.property_writes if name == key]
            self.assertEqual(seen, ['fmt=-1 full=-1 pri=-1 trc=-1 mat=-1', 'fmt=5 full=1 pri=9 trc=16 mat=6'])
        finally:
            decoder.call('hr_decoder_destroy', handle)

    def test_auxiliary_720p_surface_posts_without_consuming_carplay_calibration(self):
        d = DecoderMachine()
        width, height = 1280, 720
        pixels = width * height
        y, u, v, output = (d.allocate(size) for size in (pixels, pixels // 4, pixels // 4, pixels * 4))
        d.uc.mem_write(y, b'\x10' * pixels)
        for plane in (u, v): d.uc.mem_write(plane, b'\x80' * (pixels // 4))
        d.window_buffer = width, height, width, output
        def picture(uc, address, size, context):
            d.m.put(d.m.get(3), y, u, v, width, height, width, width//2, 0)
            d.m.external_return(1)
        hook = d.intercept('hr_decoder_decode', picture)
        prefix = 'Java_ev_homeroutes_Video_decoder'
        d.properties.update({'sys.ehr.pattern':'1','sys.ehr.codec':'carplay'})
        handle = d.call(prefix+'CreateAa', 0, 0, 1, width, height)
        try:
            self.assertNotEqual(handle, 0)
            self.assertEqual(d.call(prefix+'Decode', 0, 0, handle, 0, 0, 0), 1)
            self.assertEqual(bytes(d.uc.mem_read(output, 4)), b'\x00\x00\x00\xff')
            self.assertEqual(bytes(d.uc.mem_read(output + (pixels - 1) * 4, 4)), b'\x00\x00\x00\xff')
            self.assertEqual(d.properties['sys.ehr.pattern'], '1')
            self.assertEqual(d.properties['sys.ehr.codec'], 'carplay')
            self.assertTrue(d.properties['sys.ehr.aa.codec'].startswith('posted '))
        finally:
            d.call(prefix+'Destroy', 0, 0, handle)
            d.uc.hook_del(hook)

    def test_calibration_uses_normal_producer_buffer_and_returns_to_live_pixels(self):
        d = DecoderMachine()
        width, height, stride = 32, 32, 40
        y, u, v, output = (d.allocate(size) for size in (1024, 256, 256, stride*height*4))
        d.uc.mem_write(y, b'\x10' * 1024)
        for plane in (u, v): d.uc.mem_write(plane, b'\x80' * 256)
        d.window_buffer = width, height, stride, output
        def supply_picture(uc, address, size, context):
            d.m.put(d.m.get(3), y, u, v, width, height, width, width//2, 0)
            d.m.external_return(1)
        hook = d.intercept('hr_decoder_decode', supply_picture)
        prefix = 'Java_ev_homeroutes_Video_decoder'
        handle = d.call(prefix+'Create', 0, 0, 1, width, height)
        d.uc.mem_write(output, b'\xa5' * (stride*height*4))
        def frame():
            return d.call(prefix+'Decode', 0, 0, handle, 0, 0, 0)
        def pixel(x,y=16):
            return bytes(d.uc.mem_read(output+(y*stride+x)*4, 4))
        try:
            self.assertEqual(frame(), 1)
            self.assertEqual(pixel(0), b'\x00\x00\x00\xff')
            d.properties['sys.ehr.pattern'] = '1'
            self.assertEqual(frame(), 2)
            self.assertEqual(d.properties['sys.ehr.pattern'], '')
            self.assertEqual(pixel(0), b'\x20\x70\xf0\xff')
            for _ in range(12): self.assertEqual(frame(), 2)
            self.assertEqual(pixel(0), b'\xe0\x80\x20\xff')
            self.assertEqual(pixel(5), b'\x20\x70\xf0\xff')
            self.assertEqual(pixel(width), b'\xa5'*4)
            for _ in range(51): self.assertEqual(frame(), 2)
            self.assertEqual(frame(), 1, 'Calibration outlived its frame bound')
            d.properties['sys.ehr.pattern'] = '1'
            self.assertEqual(frame(), 2)
            d.call(prefix+'EndCalibration', 0, 0, handle)
            self.assertEqual(frame(), 1, 'Timeout did not restore live video')
            self.assertEqual(pixel(5), b'\x00\x00\x00\xff')
        finally:
            d.uc.hook_del(hook)
            d.call(prefix+'Destroy', 0, 0, handle)

    def test_surface_checks_output_before_window_geometry(self):
        decoder = DecoderMachine()
        handle = decoder.call('Java_ev_homeroutes_Video_decoderCreate', 0, 0, 1, 32, 32)
        self.assertNotEqual(handle, 0)
        def wrong_picture(uc, address, size, context):
            picture = decoder.m.get(3)
            decoder.m.put(picture, 0, 0, 0, 48, 32, 48, 24, 0)
            decoder.m.external_return(1)
        hook = decoder.intercept('hr_decoder_decode', wrong_picture)
        try:
            self.assertLess(decoder.call('Java_ev_homeroutes_Video_decoderDecode',
                                         0, 0, handle, 0, 0, 0), 0)
            self.assertEqual(decoder.window_calls, ['acquire'])
        finally:
            decoder.uc.hook_del(hook)
            decoder.call('Java_ev_homeroutes_Video_decoderDestroy', 0, 0, handle, 0)
        self.assertEqual(decoder.window_calls, ['acquire', 'release'])

    def test_rgba_strides_and_rejected_bounds(self):
        decoder = DecoderMachine()
        y, u, v, pixels = (decoder.allocate(size) for size in (12, 4, 4, 48))
        decoder.uc.mem_write(y, bytes([16, 235, 81, 81, 9, 9] * 2))
        decoder.uc.mem_write(u, bytes([128, 90, 9, 9]))
        decoder.uc.mem_write(v, bytes([128, 240, 9, 9]))
        decoder.uc.mem_write(pixels, b'\xa5' * 48)
        decoder.m.put(OBJECT, y, u, v, 4, 2, 6, 4, 0)
        self.assertEqual(decoder.call('hr_picture_rgba', OBJECT, pixels, 6), 0)
        expected = bytes([0, 0, 0, 255, 255, 255, 255, 255, 255, 0, 0, 255, 255, 0, 0, 255])
        self.assertEqual(bytes(decoder.uc.mem_read(pixels, 48)), (expected + b'\xa5' * 8) * 2)
        decoder.uc.mem_write(pixels, b'\xa5' * 48)
        self.assertEqual(decoder.call('hr_picture_rgba', OBJECT, pixels, 3), -1)
        self.assertEqual(bytes(decoder.uc.mem_read(pixels, 48)), b'\xa5' * 48)
        decoder.m.put(OBJECT + 20, 3, 4)
        self.assertEqual(decoder.call('hr_picture_rgba', OBJECT, pixels, 6), -1)
        self.assertEqual(bytes(decoder.uc.mem_read(pixels, 48)), b'\xa5' * 48)

    def test_rgba_full_range_preserves_levels_and_uses_signaled_matrix(self):
        d = DecoderMachine()
        y, u, v, rgba = (d.allocate(n) for n in (8, 2, 2, 32))
        d.uc.mem_write(y, bytes([16, 235, 100, 100] * 2))
        d.uc.mem_write(u, bytes([128, 180]))
        d.uc.mem_write(v, bytes([128, 80]))
        expected = {1: (33, 116, 192), 3: (24, 113, 196)}
        for mode, colored_pixel in expected.items():
            with self.subTest(mode=mode):
                d.m.put(OBJECT, y, u, v, 4, 2, 4, 2, mode)
                self.assertEqual(d.call('hr_picture_rgba', OBJECT, rgba, 4), 0)
                self.assertEqual(bytes(d.uc.mem_read(rgba, 12)),
                                 bytes([16, 16, 16, 255, 235, 235, 235, 255, *colored_pixel, 255]))

    def test_invalid_input_and_repeated_lifetime(self):
        decoder = DecoderMachine()
        for _ in range(3):
            handle = decoder.call('hr_decoder_create', 32, 32)
            self.assertNotEqual(handle, 0)
            self.assertLess(decoder.call('hr_decoder_decode', handle, 0, 10, OBJECT), 0)
            self.assertLess(decoder.call('hr_decoder_decode', handle, OBJECT, 4 * 1024 * 1024 + 1, OBJECT), 0)
            decoder.call('hr_decoder_destroy', handle)
            self.assertFalse(decoder.allocations)
        decoder.call('hr_decoder_destroy', 0)

    def test_retained_codec_diagnostic_distinguishes_decode_and_post(self):
        decoder = DecoderMachine()
        stats = decoder.allocate(struct.calcsize('<12I?3x'))  # HrCodecStats includes the auxiliary flag
        luma = decoder.allocate(12)
        decoder.uc.mem_write(luma, bytes([16, 16, 235, 235, 255, 255] * 2))
        decoder.m.put(OBJECT, luma, 0, 0, 4, 2, 6, 2)
        event = lambda kind, result=0, picture=0: decoder.call('hr_codec_event', stats, kind, result, picture)
        event(1)  # input
        event(2)  # buffered, no picture
        self.assertEqual(decoder.properties['sys.ehr.codec'], 'buffered 0 1/0/0 0x0 0/0 -1/-1/-1')
        event(3, picture=OBJECT)  # decoded, not yet posted
        self.assertEqual(decoder.properties['sys.ehr.codec'], 'decoded 0 1/1/0 4x2 6/2 16/235/125')
        event(8, -22)  # native window lock failed
        event(12)  # terminal snapshot retains error location and code
        self.assertEqual(decoder.properties['sys.ehr.codec'], 'end.lock -22 1/1/0 4x2 6/2 16/235/125')
        event(4)  # successful producer post is a separate milestone
        self.assertEqual(decoder.properties['sys.ehr.codec'], 'posted 0 1/1/1 4x2 6/2 16/235/125')
        for key, value in decoder.property_writes:
            self.assertEqual(key, 'sys.ehr.codec')
            self.assertRegex(value, r'^(?:end\.)?[a-z]+ -?\d+ \d+/\d+/\d+ \d+x\d+ \d+/\d+ -?\d+/-?\d+/-?\d+$')

    def test_codec_diagnostics_are_bounded_and_probe_preserves_last_session(self):
        decoder = DecoderMachine()
        stats = decoder.allocate(struct.calcsize('<12I?3x'))  # HrCodecStats includes the auxiliary flag
        luma = decoder.allocate(4)
        decoder.uc.mem_write(luma, bytes([16] * 4))
        decoder.m.put(OBJECT, luma, 0, 0, 2, 2, 2, 1)
        event = lambda kind, result=0, picture=0: decoder.call('hr_codec_event', stats, kind, result, picture)
        event(1)
        event(3, picture=OBJECT)
        event(4)
        writes = len(decoder.property_writes)
        # No aggregation or publication between checkpoints: this luma address cannot be read.
        decoder.m.put(OBJECT, 0xdead0000)
        for _ in range(254):
            event(1)
            event(3, picture=OBJECT)
            event(4)
        self.assertEqual(len(decoder.property_writes), writes)
        decoder.m.put(OBJECT, luma)
        decoder.uc.mem_write(luma, bytes([235] * 4))
        event(1)
        event(3, picture=OBJECT)
        event(4)
        self.assertEqual(decoder.properties['sys.ehr.codec'], 'posted 0 256/256/256 2x2 2/1 235/235/235')
        decoder.m.put(stats, 999999, 999999, 999999, 65535, 65535, 65535, 65535, 0, 255, 255)
        event(7, -2147483648)  # longest result, geometry failure
        event(12)
        retained = decoder.properties['sys.ehr.codec']
        self.assertLess(len(retained.encode()), 92)
        self.assertTrue(retained.endswith('0/255/255'))
        writes = len(decoder.property_writes)
        handle = decoder.call('Java_ev_homeroutes_Video_decoderCreate', 0, 0, 0, 832, 720)
        self.assertNotEqual(handle, 0)
        decoder.call('Java_ev_homeroutes_Video_decoderDestroy', 0, 0, handle, 0)
        self.assertEqual(len(decoder.property_writes), writes)
        self.assertEqual(decoder.properties['sys.ehr.codec'], retained)

    def test_android19_dependency_closure(self):
        stock = Path(os.environ.get('HOMEROUTES_STOCK', 'C:/temp/hud-research/system-full')) / 'lib'
        image = LIBRARY.read_bytes()
        elf = Elf(image)
        self.assertEqual(set(elf.symbols), {
            'Java_ev_homeroutes_Video_decoderCreate',
            'Java_ev_homeroutes_Video_decoderCreateAa',
            'Java_ev_homeroutes_Video_decoderDecode',
            'Java_ev_homeroutes_Video_decoderEndCalibration',
            'Java_ev_homeroutes_Video_decoderDestroy',
        })
        dynamic = next(section for section in elf.sections if section[1] == 6)
        strings = elf.sections[dynamic[6]]
        table = image[strings[4]:strings[4] + strings[5]]
        dependencies = []
        for offset in range(dynamic[4], dynamic[4] + dynamic[5], 8):
            kind, value = struct.unpack_from('<II', image, offset)
            if kind == 1: dependencies.append(table[value:table.index(b'\0', value)].decode())
        self.assertEqual(set(dependencies), {'libandroid.so', 'liblog.so', 'libm.so', 'libdl.so', 'libc.so'})
        exports = set()
        for name in dependencies: exports.update(Elf((stock / name).read_bytes()).symbols)
        symbols = next(section for section in elf.sections if section[1] == 11)
        strings = elf.sections[symbols[6]]
        table = image[strings[4]:strings[4] + strings[5]]
        unresolved = []
        for offset in range(symbols[4], symbols[4] + symbols[5], 16):
            name, _, _, info, _, defined = struct.unpack_from('<IIIBBH', image, offset)
            if name and not defined and info >> 4 != 2:
                symbol = table[name:table.index(b'\0', name)].decode()
                if symbol not in exports: unresolved.append(symbol)
        self.assertEqual(unresolved, [])


if __name__ == '__main__':
    unittest.main()
