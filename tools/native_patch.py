# Copyright 2026 distantsoil
# Includes work adapted from Nyx-Asteria's K5 port. See NOTICE.
# SPDX-License-Identifier: AGPL-3.0-only AND Apache-2.0
"""Build exact-input LivePatch deltas; no OEM library is included in the package."""
from __future__ import annotations
import hashlib
import re
import struct
from pathlib import Path
import zipfile


LIBRARIES = {'core': 'libCarPlayCore.so', 'utils': 'libCarPlayUtils.so'}

# Effective CarPlay/AA 1.0.27 files, not the unpatched factory libraries.
SUPPORTED_INPUTS = {
    'a': {
        'core': '1132fd7348ffe3d32352b1f4f91e3e80ebe3c9773efb7f4e77d2ca03ae030755',
        'utils': '6a033458fbba03471a32d3e55800f9da2cbf198cbfd42bb6af17cb0add8f13a5',
    },
    'b': {
        'core': 'cf830c64e41af69430873a9f981782da55c8e65e40e7045b7af6ce77da5bbcc3',
        'utils': 'a06339351dcd9362d04e90ac1ec249bb57e907e410704dc97d7e4e83a1f5baa8',
    },
}


def receiver_inputs(directory: Path, family: str = 'a') -> dict[str, bytes]:
    """Admit the effective core and utils as one reviewed pair."""
    try:
        inputs = {kind: (directory/name).read_bytes() for kind, name in LIBRARIES.items()}
    except OSError as exc:
        raise ValueError('Missing or unreadable receiver pair: core and utils required') from exc
    digests = {kind: hashlib.sha256(data).hexdigest() for kind, data in inputs.items()}
    if digests != SUPPORTED_INPUTS.get(family):
        raise ValueError('Unsupported receiver pair: exact reviewed core and utils required')
    return inputs


class Elf:
    def __init__(self, data: bytes):
        self.data = data
        if len(data) < 52 or data[:7] != b'\x7fELF\x01\x01\x01' or struct.unpack_from('<HH', data, 16) != (3, 40):
            raise ValueError('Expected ARM32 little-endian shared library')
        self.phoff = struct.unpack_from('<I', data, 28)[0]
        self.phsize, self.phnum, self.shsize, self.shnum, self.shstr = struct.unpack_from('<HHHHH', data, 42)
        self.shoff = struct.unpack_from('<I', data, 32)[0]
        if self.phsize != 32 or not 1 <= self.phnum <= 16 or self.phoff + self.phnum * 32 > len(data):
            raise ValueError('Invalid program headers')
        self.ph = [struct.unpack_from('<8I', data, self.phoff + 32*i) for i in range(self.phnum)]
        self.symbols = {}
        self.sections = []
        if self.shsize != 40 or self.shoff + self.shnum*40 > len(data):
            raise ValueError('Invalid section headers')
        self.sections = [struct.unpack_from('<10I', data, self.shoff+40*i) for i in range(self.shnum)]
        for section in self.sections:
            if section[1] != 11:
                continue
            strings = self.sections[section[6]]
            table = data[strings[4]:strings[4]+strings[5]]
            for offset in range(section[4], section[4]+section[5], 16):
                name, value, size, info, other, index = struct.unpack_from('<IIIBBH', data, offset)
                text = table[name:table.index(b'\0', name)].decode('ascii')
                if index and text:
                    self.symbols[text] = value

    def offset(self, address: int) -> int:
        for p in self.ph:
            if p[0] == 1 and p[2] <= address < p[2]+p[4]:
                return p[1]+address-p[2]
        raise ValueError(f'Unmapped address {address:#x}')

    def symbol(self, name: str) -> int:
        return self.symbols[name]

    def expect(self, address: int, expected: bytes):
        at = self.offset(address)
        if self.data[at:at+len(expected)] != expected:
            raise ValueError(f'Unexpected instructions at {address:#x}')


def branch(source: int, destination: int) -> bytes:
    displacement = destination-source-4
    if displacement & 1 or not -(1 << 24) <= displacement < (1 << 24):
        raise ValueError('Thumb branch outside range')
    bits = displacement & 0x1ffffff
    sign, i1, i2 = (bits >> 24) & 1, (bits >> 23) & 1, (bits >> 22) & 1
    j1, j2 = 1 ^ i1 ^ sign, 1 ^ i2 ^ sign
    return struct.pack('<HH', 0xf000 | sign << 10 | (bits >> 12) & 0x3ff,
                       0x9000 | j1 << 13 | j2 << 11 | (bits >> 1) & 0x7ff)


def gate_image(path: Path):
    data = path.read_bytes()
    # Linked freestanding ELF is ET_EXEC, not a shared library.
    normalized = bytearray(data); struct.pack_into('<H', normalized, 16, 3)
    elf = Elf(bytes(normalized))
    symbols = {}
    for section in elf.sections:
        if section[1] != 2:
            continue
        strings = elf.sections[section[6]]
        table = data[strings[4]:strings[4]+strings[5]]
        for offset in range(section[4], section[4]+section[5], 16):
            name, value, size, info, other, index = struct.unpack_from('<IIIBBH', data, offset)
            if name and index:
                text = table[name:table.index(b'\0', name)].decode('ascii')
                symbols[text] = value & ~1
    base = 0x30000
    allocated = [s for s in elf.sections if s[2] & 2 and s[5]]
    if len(allocated) != 1 or allocated[0][3] != base:
        raise ValueError('Unexpected gate section layout')
    s = allocated[0]
    if any(s[1] in (4, 9) and s[5] for s in elf.sections):
        raise ValueError('Gate still contains relocations')
    return bytearray(data[s[4]:s[4]+s[5]]), {k:v-base for k,v in symbols.items()}


def _display_layout(elf, resolver):
    width, process, start, stop, delegate = (
        elf.symbol('ScreenStream' + name) & ~1 for name in
        ('SetWidthHeight', 'ProcessData', 'Start', 'Stop', 'SetDelegateContext'))
    elf.expect(delegate, bytes.fromhex('81607047'))
    elf.expect(width, bytes.fromhex('c1610262'))
    elf.expect(process, bytes.fromhex('2de9f04f'))
    elf.expect(stop, bytes.fromhex('10b50446'))
    # Both wrappers call the stock helper 0x98 bytes before Start.
    elf.expect(start, bytes.fromhex('08b5fff7b1ff'))
    table = [resolver, start-0x98+1, start+7, stop+5, process+5, 0, 0]
    sites = [(width,'bridge_gate',4), (process,'process_gate',4),
             (start,'start_gate',6), (stop,'stop_gate',4)]
    return table, sites


def patch(source: bytes, kind: str, gate: bytearray, symbols: dict[str,int]) -> bytes:
    if kind not in LIBRARIES:
        raise ValueError('Unknown patch kind')
    second = 'family_b' in symbols
    if hashlib.sha256(source).hexdigest() != SUPPORTED_INPUTS['b' if second else 'a'][kind]:
        raise ValueError(f'Unsupported {kind} input: exact reviewed library required')
    if ('stream_gate' if kind == 'core' else 'bridge_gate') not in symbols:
        raise ValueError('Incomplete or mismatched receiver gate')
    elf = Elf(source)
    if kind == 'core':
        loads = [p for p in elf.ph if p[0] == 1]
        if second:
            setup_api, create_api = 0x10f59, 0x1459d
            setup, stream, idle = 0x124b8, 0x117a0, 0xd97a
            teardown, teardown_session, handled = 0xf766, 0xf802, 0xf787
        else:
            setup_api, create_api = 0x10ed1, 0x14515
            setup, stream, idle = 0x12430, 0x11718, 0xd8fa
            teardown, teardown_session, handled = 0xf6be, 0xf75a, 0xf6df
        if (elf.symbol('AirPlayReceiverSessionSetup') != setup_api or
                elf.symbol('AirPlayReceiverSessionScreen_Create') != create_api):
            raise ValueError('Unsupported receiver ABI')
        elf.expect(0xd960 if second else 0xd8e0, bytes.fromhex('2de9f04fd0f8ec33'))
        candidates = [i for i in range(0, loads[0][4]-16, 2)
                      if source[i+4:i+16] == bytes.fromhex('079b0546002b45d1d9f80400')]
        if len(candidates) != 1:
            raise ValueError('Info call is not unique')
        info = candidates[0]
        # Check the branch against its original target by decoding Thumb BL.
        h1,h2 = struct.unpack_from('<HH', source, info)
        if h1 & 0xf800 != 0xf000 or h2 & 0xd000 != 0xd000:
            raise ValueError('Info call is not stock BL')
        sign=(h1>>10)&1
        displacement=(sign<<24)|((1^((h2>>13)&1)^sign)<<23)|((1^((h2>>11)&1)^sign)<<22)|((h1&0x3ff)<<12)|((h2&0x7ff)<<1)
        if sign: displacement-=1<<25
        if info+4+displacement != elf.symbol('AirPlayCopyServerInfo') & ~1:
            raise ValueError('Info call already intercepted')
        elf.expect(setup, bytes.fromhex('dff8f0077844'))
        elf.expect(stream+2, bytes.fromhex('78440668322e'))
        elf.expect(idle, bytes.fromhex('00f5b6500679'))
        elf.expect(teardown, bytes.fromhex('acf1640e'))
        elf.expect(teardown_session, bytes.fromhex('28464946fdf7d3fb' if second else '28464946fdf7e7fb'))
        # Literal references are resolved from the input, never from another module's ASLR address.
        literal = ((stream+4)&~3) + (struct.unpack_from('<H', source, stream)[0]&255)*4
        category = (struct.unpack_from('<i', source, literal)[0]+stream+6)&0xffffffff
        setup_literal = ((setup+4)&~3) + (struct.unpack_from('<H', source, setup+2)[0]&0xfff)
        if (struct.unpack_from('<i', source, setup_literal)[0]+setup+8)&0xffffffff != category:
            raise ValueError('Setup and stream require different literals')
        table = [elf.symbol('AirPlayCopyServerInfo'),info+5,0x67e0,category,
                 setup+7,stream+5,stream+13,idle+7,handled,teardown+5,teardown_session+5]
        sites = [(info,'info_gate',4),(setup,'setup_gate',6),(stream,'stream_gate',4),
                 (idle,'idle_gate',6),(teardown,'teardown_gate',4),
                 (teardown_session,'teardown_session_gate',4)]
    else:
        if second:
            elf.expect(0x139c4, bytes.fromhex('00c68fe25fca8ce244f5bce5'))
        table, sites = _display_layout(elf, 0x139c4 if second else 0x33fc)
    return _install_gates(elf, gate, symbols, table, sites)


def _install_gates(elf, gate, symbols, table, sites):
    source = elf.data
    loads = [p for p in elf.ph if p[0] == 1]
    if len(loads) != 2 or loads[0][1:3] != (0, 0):
        raise ValueError('Unsupported or already-extended library')
    base = (max(len(source),max(p[2]+p[5] for p in loads))+4095)&~4095
    count=elf.phnum+1; code=base+count*32
    table_address=code+symbols['gate_table']
    for i,value in enumerate(table):
        struct.pack_into('<I',gate,symbols['gate_table']+i*4,(value-table_address)&0xffffffff)
    headers=[]
    for p in elf.ph:
        if p[0] == 6:
            p=(6,base,base,base,count*32,count*32,p[6],p[7])
        headers.append(p)
    length=count*32+len(gate)
    headers.append((1,base,base,base,length,length,5,4096))
    result=bytearray(source); result.extend(bytes(base-len(result)))
    result.extend(b''.join(struct.pack('<8I',*p) for p in headers)); result.extend(gate)
    struct.pack_into('<I',result,28,base); struct.pack_into('<H',result,44,count)
    for site,name,size in sites:
        offset=elf.offset(site)
        result[offset:offset+size]=branch(site,code+symbols[name])+bytes.fromhex('00bf')*((size-4)//2)
    return bytes(result)


def delta(source: bytes, result: bytes) -> bytes:
    changes=[]; i=0
    while i<len(source):
        if source[i] == result[i]: i+=1; continue
        start=i
        while i<len(source) and source[i] != result[i]: i+=1
        changes.append((start,result[start:i]))
    if len(result)>len(source): changes.append((len(source),result[len(source):]))
    return b'EHRD0001'+struct.pack('<III',len(source),len(result),len(changes))+b''.join(
        struct.pack('<II',at,len(data))+data for at,data in changes)


def fingerprint(data: bytes) -> str:
    return hashlib.md5(data,usedforsecurity=False).hexdigest()


def _member(archive: zipfile.ZipFile, name: str, limit: int) -> bytes:
    entries = [entry for entry in archive.infolist() if entry.filename == name]
    if len(entries) != 1 or entries[0].file_size > limit:
        raise ValueError(f'Missing, duplicate or oversized {name}')
    try:
        return archive.read(entries[0])
    except zipfile.BadZipFile as exc:
        raise ValueError(f'Corrupt {name}') from exc


def _apply_delta(data: memoryview, source: bytes, expected_size: int) -> bytes:
    # Mirror native/apply.c, but require the entire appended segment in the delta.
    if len(data) < 20:
        raise ValueError('Truncated delta header')
    magic, before, after, count = struct.unpack_from('<8sIII', data)
    if (magic != b'EHRD0001' or before != len(source) or after != expected_size
            or not 52 <= before <= after <= 8*1024*1024 or count > 1024):
        raise ValueError('Invalid delta header')
    image = bytearray(source)
    pos, end = 20, 0
    for _ in range(count):
        if pos + 8 > len(data):
            raise ValueError('Truncated delta record')
        offset, size = struct.unpack_from('<II', data, pos)
        pos += 8
        if (not size or not end <= offset <= len(image) or offset + size > after
                or pos + size > len(data)):
            raise ValueError('Invalid delta record')
        end = offset + size
        image[offset:end] = data[pos:pos+size]
        pos += size
    if pos != len(data) or len(image) != after:
        raise ValueError('Trailing data or incomplete delta')
    return bytes(image)


def packaged_image(archive: zipfile.ZipFile, kind: str, source: bytes, gate_elf: Path) -> bytes:
    """Reconstruct the installed library from the ZIP, not the staged build output."""
    try:
        gate, symbols = gate_image(gate_elf)
        expected = patch(source, kind, gate, symbols)
    except (FileNotFoundError, KeyError, IndexError, struct.error) as exc:
        raise ValueError(f'Missing or invalid {kind} gate: {exc}') from exc

    second = 'family_b' in symbols
    name = kind + ('-b' if second else '')
    data = _member(archive, f'files/{name}.delta', 20 + 1024*8 + len(expected))
    image = _apply_delta(memoryview(data), source, len(expected))
    if kind == 'core':
        # These inputs map code at its file offset. Check independently of patch()'s site list.
        code = len(image) - len(gate)
        sites = (0x117a0, 0xd97a, 0xf766, 0xf802) if second else (0x11718, 0xd8fa, 0xf6be, 0xf75a)
        for site, hook in zip(sites, ('stream_gate', 'idle_gate', 'teardown_gate', 'teardown_session_gate')):
            target = symbols.get(hook, -1)
            if not 0 <= target < len(gate) or image[site:site+4] != branch(site, code + target):
                raise ValueError(f'Expected branch at {site:#x} to {hook}')
    if image != expected:
        raise ValueError(f'Packaged {kind} differs from the current patch')
    rows = _member(archive, 'files/inputs', 320).splitlines(keepends=True)
    identity = f'{name}|{fingerprint(source)}|{fingerprint(image)}\n'.encode('ascii')
    names = {row.partition(b'|')[0] for row in rows}
    if (len(names) != len(rows) or names != {b'core', b'utils', b'core-b', b'utils-b'} or identity not in rows
            or any(not re.fullmatch(rb'[a-z]+(?:-b)?\|[0-9a-f]{32}\|[0-9a-f]{32}\n', row) for row in rows)):
        raise ValueError(f'Invalid files/inputs identity for {kind}')
    return image


if __name__ == '__main__':
    import sys

    package, receiver, build, receiver_b = map(Path, sys.argv[1:])
    with zipfile.ZipFile(package) as archive:
        for family, directory, suffix in (('a', receiver, ''), ('b', receiver_b, '-b')):
            for kind, source in receiver_inputs(directory, family).items():
                packaged_image(archive, kind, source, build/f'{kind}{suffix}.elf')
