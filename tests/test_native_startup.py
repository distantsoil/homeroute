# Copyright 2026 distantsoil
# Includes work adapted from Nyx-Asteria's K5 port. See NOTICE.
# SPDX-License-Identifier: AGPL-3.0-only AND Apache-2.0
"""Execute receiver startup and listener lifecycle as ARM.

Uses existing NDK/Unicorn and private ELF export metadata, with syscall doubles
for listener races; never executes OEM transport/security routines.
HOMEROUTES_STOCK may override the local stock path.
"""
import io
import os
from pathlib import Path
import re
import struct
import subprocess
import tempfile
import unittest

from tests.test_gates import Machine, ROOT, OBJECT, RETURN, STACK, FAMILY_B, receiver_images, UC_ARM_REG_PC
from native_patch import Elf

CORE_PROFILE = ('AirPlayReceiverSessionSetup', 'AirPlayReceiverSessionScreen_Create')


class Startup:
    def __init__(self, image, libraries, runtime=None):
        self.machine = Machine(image)
        self.elf = Elf(image)
        self.libraries = libraries
        self.missing = None
        self.missing_method = None
        self.missing_library = None
        self.pending_exception = False
        self.methods = []
        self.properties = {}
        self.opens = []
        self.bindings = []
        self.externals = {}
        m = self.machine
        # JNI table slots are fixed by JNI 1.6 (not host pointer width).
        m.put(OBJECT, OBJECT + 0x400)
        for slot, callback in ((21, self.global_ref), (113, self.method), (219, self.java_vm)):
            m.put(OBJECT + 0x400 + slot * 4, self.external(callback))
        self.error = OBJECT + 0x900
        m.uc.mem_write(self.error, b'undefined symbol\0')
        imports = {'dlopen': self.open, 'dlsym': self.symbol, 'dladdr': self.address,
                   'dlerror': lambda: self.error, '__android_log_print': lambda: 0,
                   '__system_property_set': self.property}
        imports.update(runtime or {})
        # Resolve the compiled receiver's dynamic imports, not its source text.
        for section in self.elf.sections:
            if section[1] != 9:  # SHT_REL
                continue
            symbols = self.elf.sections[section[6]]
            strings = self.elf.sections[symbols[6]]
            table = image[strings[4]:strings[4] + strings[5]]
            for offset in range(section[4], section[4] + section[5], 8):
                address, info = struct.unpack_from('<II', image, offset)
                kind, index = info & 255, info >> 8
                if kind == 23:  # R_ARM_RELATIVE, image is mapped at base zero.
                    continue
                if kind not in (21, 22):
                    raise AssertionError(f'Unexpected relocation {kind}')
                name_at = struct.unpack_from('<I', image, symbols[4] + index * 16)[0]
                name = table[name_at:table.index(b'\0', name_at)].decode('ascii')
                m.put(address, self.external(imports.get(name, self.unexpected)))

    def external(self, callback, *, wide=False):
        address = RETURN + 0x100 + len(self.externals) * 4
        def invoke(m):
            result = callback()
            m.external_return(result & 0xffffffff if wide else result)
            if wide:  # AAPCS returns int64 in r0:r1.
                m.set(1, result >> 32)
        self.externals[address] = invoke
        return address | 1

    def text(self, address):
        data = bytearray()
        while True:
            byte = self.machine.uc.mem_read(address + len(data), 1)
            if byte == b'\0':
                return data.decode('ascii')
            data.extend(byte)

    def unexpected(self):
        raise AssertionError('Startup called an unrelated runtime/transport function')

    def open(self):
        name = self.text(self.machine.get(0))
        self.opens.append(name)
        return 0 if name == self.missing_library else self.libraries[name][0]

    def symbol(self):
        handle, name = self.machine.get(0), self.text(self.machine.get(1))
        self.bindings.append((handle, name))
        # API 19 does NOT follow DT_NEEDED here. Only defined exports count.
        for library_handle, base, elf in self.libraries.values():
            if handle == library_handle:
                value = elf.symbols.get(name)
                return base + value if value is not None and name != self.missing else 0
        raise AssertionError('Unknown library handle')

    def address(self):
        _, base, core = self.libraries['libCarPlayCore.so']
        if self.machine.get(0) not in (base + core.symbol(name) for name in CORE_PROFILE):
            raise AssertionError('Receiver base resolved using the wrong owner')
        self.machine.put(self.machine.get(1), 0, base, 0, 0)
        return 1

    def property(self):
        self.properties[self.text(self.machine.get(0))] = self.text(self.machine.get(1))
        return 0

    def java_vm(self):
        if self.pending_exception:
            raise AssertionError('JNI called with a pending lookup exception')
        self.machine.put(self.machine.get(1), OBJECT + 0x200)
        return 0

    def global_ref(self):
        if self.pending_exception:
            raise AssertionError('JNI called with a pending lookup exception')
        return self.machine.get(1)

    def method(self):
        if self.pending_exception:
            raise AssertionError('JNI called with a pending lookup exception')
        name = self.text(self.machine.get(2))
        descriptor = self.text(self.machine.get(3))
        expected = {'frame': '(Ljava/nio/ByteBuffer;Ljava/nio/ByteBuffer;IIIZJ)I',
                    'started': '()J', 'stopped': '(J)V'}
        if descriptor != expected[name]:
            raise AssertionError(f'Unexpected JNI descriptor: {name}{descriptor}')
        self.methods.append(name)
        self.pending_exception = name == self.missing_method
        return 0 if self.pending_exception else 0x100 + len(self.methods)

    def initialize(self):
        m = self.machine
        m.set(0, OBJECT)
        m.set(1, OBJECT + 0x100)
        m.set(13, STACK)
        m.set(14, RETURN | 1)
        entry = next(value for name, value in self.elf.symbols.items()
                     if name.startswith('Java_') and name.endswith('_Bridge_initialize'))
        m.run(entry, {RETURN}, self.externals)
        return m.get(0)


class DisplayStartup(Startup):
    """Run the real ARM display builder with CF container boundaries modeled."""
    def __init__(self, image, libraries):
        self.settings = None
        self.settings_pos = 0
        self.settings_handle = 0x60500000
        super().__init__(image, libraries, {
            'fopen': self.settings_open, 'fgets': self.settings_read, 'fclose': self.settings_close,
        })
        self.objects = {}
        self.cf = {
            'CFGetTypeID': lambda: 1 if isinstance(self.objects[self.machine.get(0)], dict) else 2,
            'CFDictionaryGetTypeID': lambda: 1,
            'CFArrayGetTypeID': lambda: 2,
            'CFDictionaryCreateMutable': lambda: self.object({}),
            'CFArrayCreateMutable': lambda: self.object([]),
            'CFDictionaryGetValue': self.get_value,
            'CFDictionarySetValue': self.set_value,
            'CFDictionaryGetInt64': self.get_number,
            'CFDictionarySetInt64': self.set_number,
            'CFArrayGetCount': lambda: len(self.objects[self.machine.get(0)]),
            'CFArrayGetValueAtIndex': lambda: self.objects[self.machine.get(0)][self.machine.get(1)],
            'CFArrayAppendValue': self.append,
            'CFRelease': lambda: 0,
            'CFEqual': lambda: int(self.text(self.machine.get(0) + 8) == self.key()),
        }

    def settings_open(self):
        m = self.machine
        if self.text(m.get(0)) != '/data/nemesis/settings/homeroute' or self.text(m.get(1)) != 'r':
            raise AssertionError('Opened an unexpected settings file')
        if self.settings is None:
            return 0
        self.settings_pos = 0
        return self.settings_handle

    def settings_read(self):
        m = self.machine
        buffer, size, handle = m.get(0), m.get(1), m.get(2)
        if handle != self.settings_handle:
            raise AssertionError('Read an unrelated settings file')
        if self.settings is None or size <= 1 or self.settings_pos >= len(self.settings):
            return 0
        end = self.settings.find('\n', self.settings_pos)
        end = len(self.settings) if end < 0 else end + 1
        line = self.settings[self.settings_pos:min(end, self.settings_pos + size - 1)]
        self.settings_pos += len(line)
        m.uc.mem_write(buffer, line.encode('utf-8') + b'\0')
        return buffer

    def settings_close(self):
        if self.machine.get(0) != self.settings_handle:
            raise AssertionError('Closed an unrelated settings file')
        return 0

    def object(self, value):
        pointer = OBJECT + 0x2000 + len(self.objects) * 4
        self.objects[pointer] = value
        return pointer

    def key(self):
        return self.text(self.machine.get(1) + 8)

    def get_value(self):
        return self.objects[self.machine.get(0)].get(self.key(), 0)

    def set_value(self):
        value = self.machine.get(2)
        self.objects[self.machine.get(0)][self.key()] = value if value in self.objects else self.text(value + 8)
        return 0

    def get_number(self):
        value = self.objects[self.machine.get(0)].get(self.key(), 0)
        self.machine.put(self.machine.get(2), 0)
        return value

    def set_number(self):
        self.objects[self.machine.get(0)][self.key()] = self.machine.get(2)
        return 0

    def append(self):
        self.objects[self.machine.get(0)].append(self.machine.get(1))
        return 0

    def symbol(self):
        name = self.text(self.machine.get(1))
        callback = self.cf.get(name)
        if not callback:
            return super().symbol()
        return self.external(callback, wide=name == 'CFDictionaryGetInt64')

    def call(self, name, *arguments):
        for register, value in enumerate(arguments):
            self.machine.set(register, value)
        self.machine.set(13, STACK)
        self.machine.set(14, RETURN | 1)
        self.machine.run(self.elf.symbol(name), {RETURN}, self.externals)
        return self.machine.get(0)


class ListenerLifecycle(Startup):
    """Run receive and subsequent retirement; OEM calls stay explicit doubles."""
    def __init__(self, image, libraries, error=None, *, expiry=None, owner=0):
        self.events = []
        self.freed = []
        self.outer = OBJECT + 0x1000
        self.expiry = expiry
        self.owner = owner
        self.monotonic_ns = 123_450_000_000
        self.accept_error = error
        self.attach_error = False
        self.poll_error = False
        self.network_error = False
        self.start_error = False
        self.process_error = False
        self.stop_after_accept = False
        self.locked = set()
        self.closed = set()
        self.joined = False
        self.stop_pointer = OBJECT + 0x800
        self.errno_pointer = OBJECT + 0x804
        self.network = OBJECT + 0xb00
        self.original_read = 0x12345679
        self.core_queue = OBJECT + 0xc10
        self.idle_event = OBJECT + 0xd00
        self.queued = None
        super().__init__(image, libraries, {
            'poll': self.poll, 'accept': self.accept, 'clock_gettime': self.clock_gettime,
            '__errno': lambda: self.errno_pointer,
            'pthread_mutex_lock': self.lock, 'pthread_mutex_unlock': self.unlock,
            'pthread_mutex_destroy': self.destroy,
            'pthread_join': self.join, 'close': self.close, 'shutdown': self.shutdown,
            'malloc': lambda: self.idle_event, 'free': self.free,
        })
        if owner and not self.initialize():
            raise AssertionError('Renderer JNI initialization failed')
        self.machine.put(OBJECT + 0x200, OBJECT + 0x400)
        for slot, callback in ((4, self.attach), (5, lambda: self.event('detach')),
                               (6, lambda: 0xfffffffe)):
            self.machine.put(OBJECT + 0x400 + slot * 4, self.external(callback))
        callbacks = (self.cleanup, self.network_create, self.network_delete,
                     self.clock, self.start, self.process, self.delete_screen,
                     lambda: self.owner_event('release-owner'), self.retain_owner,
                     self.get_core_queue, self.enqueue, self.update_idle)
        self.machine.put(OBJECT + 0xa00, *(self.external(callback) for callback in callbacks))
        self.call('ehr_test_prepare_listener', OBJECT + 0x200, OBJECT + 0xa00,
                  self.stop_pointer, owner, self.outer)
        if owner:
            self.call('Java_ev_homeroutes_Bridge_ready', OBJECT, OBJECT + 0x100)

    def event(self, name):
        self.events.append(name)
        return 0

    def attach(self):
        self.event('attach')
        return 0xffffffff if self.attach_error else 0

    def lock(self):
        address = self.machine.get(0)
        if address in self.locked:
            raise AssertionError('Recursive stream/control lock')
        self.locked.add(address)
        return 0

    def unlock(self):
        self.locked.remove(self.machine.get(0))
        return 0

    def destroy(self):
        if self.machine.get(0) in self.locked or not self.joined:
            raise AssertionError('Destroyed a live worker lock')
        return self.event('destroy')

    def close(self):
        fd = self.machine.get(0)
        allowed = (37, 38, 39) if self.expiry == 'wrong-peer' else (37, 38)
        if fd not in allowed or fd in self.closed:
            raise AssertionError('Closed an unrelated or already closed descriptor')
        if fd == 37 and not self.locked:
            raise AssertionError('Listener ownership was not synchronized')
        if fd == 38 and not self.joined:
            raise AssertionError('Client closed before worker join')
        self.closed.add(fd)
        return self.event('close:' + str(fd))

    def shutdown(self):
        if self.machine.get(0) != 38 or self.machine.get(1) != 2 or not self.locked:
            raise AssertionError('Shutdown did not preserve synchronized client ownership')
        return self.event('shutdown')

    def join(self):
        if 37 not in self.closed:
            raise AssertionError('Completed worker retained its listener')
        self.joined = True
        return self.event('join')

    def screen_event(self, name):
        if self.machine.get(0) != self.outer:
            raise AssertionError('Touched a different (primary) screen')
        return self.event(name)

    def cleanup(self):
        if 37 not in self.closed:
            raise AssertionError('Worker cleanup retained a listening socket')
        return self.screen_event('cleanup')

    def delete_screen(self):
        if not self.joined:
            raise AssertionError('Screen deleted before worker join')
        return self.screen_event('delete')

    def owner_event(self, name):
        if self.machine.get(0) != self.owner:
            raise AssertionError('Touched an unrelated Core session')
        return self.event(name)

    def retain_owner(self):
        self.owner_event('retain-owner')
        return self.owner

    def get_core_queue(self):
        self.owner_event('get-queue')
        return self.core_queue

    def enqueue(self):
        m = self.machine
        if m.get(0) != self.core_queue or m.get(1) != self.idle_event or self.queued:
            raise AssertionError('Queued an unexpected idle reconciliation')
        self.queued = m.get(2), m.get(1)
        return 0

    def update_idle(self):
        if self.machine.get(1):
            raise AssertionError('Idle reconciliation passed unexpected capabilities')
        return self.owner_event('idle-update')

    def free(self):
        self.freed.append(self.machine.get(0))
        return self.event('free-idle-event' if self.machine.get(0) == self.idle_event else 'free')

    def clock(self):
        return self.screen_event('clock')

    def start(self):
        self.screen_event('start')
        return 0xffffffff if self.start_error else 0

    def process(self):
        if self.machine.get(1) != self.network or self.machine.get(2) != 30:
            raise AssertionError('Processed a different transport')
        self.screen_event('process')
        return 0xffffffff if self.process_error else 0

    def network_create(self):
        m = self.machine
        if m.get(1) != 38 or not self.locked:
            raise AssertionError('Client adoption was not synchronized')
        self.event('network-create')
        if self.stop_after_accept:
            m.put(m.words(self.stop_pointer, 1)[0], 1)
        if self.network_error:
            return 0xffffffff
        m.put(m.get(0), self.network)
        m.put(self.network + 0x14, self.original_read)
        return 0

    def network_delete(self):
        m = self.machine
        if m.get(0) != self.network or not self.joined:
            raise AssertionError('Deleted wrong or live transport')
        if m.words(self.network + 0x14, 1)[0] != self.original_read:
            raise AssertionError('Transport read callback was not restored')
        if 38 in self.closed:
            raise AssertionError('Transport-owned client was already closed')
        self.closed.add(38)
        return self.event('network-delete')

    def clock_gettime(self):
        m = self.machine
        if m.get(0) != 1:  # Android's CLOCK_MONOTONIC
            raise AssertionError('Listener budget is not using the monotonic clock')
        sec, nsec = divmod(self.monotonic_ns, 1_000_000_000)
        m.uc.mem_write(m.get(1), struct.pack('<ii', sec, nsec))
        return 0

    def poll(self):
        m = self.machine
        polls = self.events.count('poll')
        timeout = 50 if self.expiry and polls else 100
        if m.get(1) != 1 or m.get(2) != timeout or m.words(m.get(0), 1)[0] != 37:
            raise AssertionError('Listener poll lost its bounded wait')
        self.event('poll')
        if self.expiry:
            if polls >= 2:
                raise AssertionError('Listener polled after its budget expired')
            # A delayed first poll leaves only 50 ms of the original budget.
            self.monotonic_ns += 50_000_000 if polls else 9_950_000_000
            if self.expiry == 'poll-eintr':
                m.put(self.errno_pointer, 4)
                return 0xffffffff
            if polls or self.expiry == 'quiet':
                return 0
        if self.poll_error:
            m.uc.mem_write(m.get(0) + 6, struct.pack('<H', 8))  # POLLERR
            return 1
        if not polls:
            m.uc.mem_write(m.get(0) + 6, struct.pack('<H', 1))  # POLLIN
            return 1
        m.put(m.words(self.stop_pointer, 1)[0], 1)
        return 0

    def accept(self):
        m = self.machine
        if m.get(0) != 37:
            raise AssertionError('Accepted on a different listener')
        self.event('accept')
        if self.accept_error is not None:
            m.put(self.errno_pointer, self.accept_error)
            return 0xffffffff
        wrong_peer = self.expiry == 'wrong-peer'
        peer = b'\x7f\0\0\x02' if wrong_peer else b'\x7f\0\0\x01'
        m.uc.mem_write(m.get(1), struct.pack('<HH4s8x', 2, 0, peer))
        return 39 if wrong_peer else 38

    def call(self, target, *arguments):
        m = self.machine
        for register, value in enumerate(arguments[:4]):
            m.set(register, value)
        if len(arguments) > 4:
            m.put(STACK, *arguments[4:])
        m.set(13, STACK)
        m.set(14, RETURN | 1)
        address = self.elf.symbol(target) if isinstance(target, str) else target
        m.run(address, {RETURN}, self.externals)
        return m.get(0)

    def receive(self, stopped=False):
        return self.call('ehr_test_receive', int(stopped))

    def alternate(self, operation, owner, dispatch='ehr_dispatch'):
        arguments = OBJECT + 0x808
        self.machine.put(arguments, owner)
        return self.call(dispatch, 1, operation, arguments)

    def retire(self):
        self.call('Java_ev_homeroutes_Bridge_shutdown', OBJECT, OBJECT + 0x100)


def family_b_libraries():
    stock = FAMILY_B.parents[1] / 'porter-inputs/sept-us-k5/stock/lib'
    return {
        'libCarPlayCore.so': (1, 0x10000000, Elf(receiver_images('b')['core'][1])),
        'libCarPlayCoreUtils.so': (2, 0x20000000, Elf((stock / 'libCarPlayCoreUtils.so').read_bytes())),
    }


def map_family_b(startup):
    """Map both packaged receiver images at nonzero bases and model loader resolution."""
    m = startup.machine
    _, core, elf = startup.libraries['libCarPlayCore.so']
    utils = 0x30000000
    image = receiver_images('b')['utils'][1]
    m.map_image(elf.data, core)
    m.map_image(image, utils)
    width = utils + Elf(image).symbol('ScreenStreamSetWidthHeight')
    def resolve(cpu):
        if cpu.get(0) != 0xffffffff:
            raise AssertionError('Unexpected symbol scope')
        cpu.external_return(startup.elf.symbol(startup.text(cpu.get(1))))
    startup.externals[core + 0x67e0] = lambda cpu: cpu.uc.reg_write(UC_ARM_REG_PC, width)
    startup.externals[utils + 0x139c4] = resolve
    return core, utils


class NativeStartupTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        ndk = ROOT / '.local/toolchain/android-ndk-r21e/toolchains/llvm/prebuilt/windows-x86_64'
        stock = Path(os.environ.get('HOMEROUTES_STOCK', 'C:/temp/hud-research/system-full'))
        cls.libraries = {
            'libCarPlayCore.so': (1, 0x10000000, Elf(receiver_images('a')['core'][1])),
            'libCarPlayCoreUtils.so': (2, 0x20000000, Elf((stock / 'lib/libCarPlayCoreUtils.so').read_bytes())),
        }
        temporary = tempfile.TemporaryDirectory(prefix='homeroutes-native-startup-')
        cls.addClassCleanup(temporary.cleanup)
        output = Path(temporary.name) / 'receiver.so'
        source = Path(temporary.name) / 'receiver.c'
        source.write_text('#include "' + (ROOT / 'native/receiver.c').as_posix() + '"\n' + r'''
static struct stream listener;
EXPORT void ehr_test_prepare_listener(JavaVM *java_vm, void **callbacks, atomic_int **stop, void *owner, void *outer) {
    listener.listener = 37; listener.client = -1; listener.screen = outer;
    listener.peer.ss_family = AF_INET;
    ((struct sockaddr_in *)&listener.peer)->sin_addr.s_addr = htonl(0x7f000001);
    listener.core_session = owner;
    atomic_store(&alternate_owner, owner);
    if (owner) registered = &listener;
    vm = java_vm; current = &listener;
    AirPlayReceiverSessionScreen_StopSession = (void *)callbacks[0];
    NetSocket_CreateWithNative = (void *)callbacks[1];
    NetSocket_Delete = (void *)callbacks[2];
    AirPlayReceiverSessionScreen_SetTimeSynchronizer = (void *)callbacks[3];
    AirPlayReceiverSessionScreen_StartSession = (void *)callbacks[4];
    AirPlayReceiverSessionScreen_ProcessFrames = (void *)callbacks[5];
    AirPlayReceiverSessionScreen_Delete = (void *)callbacks[6];
    CFRelease = (void *)callbacks[7];
    CFRetain = (void *)callbacks[8];
    AirPlayReceiverSessionGetDispatchQueue = (void *)callbacks[9];
    dispatch_async_f = (void *)callbacks[10];
    idle_update = (void *)callbacks[11];
    *stop = &listener.stop;
}
EXPORT int ehr_test_receive(int stop_first) {
    if (stop_first) atomic_store(&listener.stop, 1);
    receive(&listener);
    return listener.listener;
}
''', encoding='utf-8')
        subprocess.run([str(ndk / 'bin/clang.exe'), '--target=armv7a-linux-androideabi19',
                        '-mthumb', '-Os', '-Wall', '-Wextra', '-Werror', '-fno-stack-protector',
                        '-shared', '-fPIC', '-fvisibility=hidden', '-Wl,--hash-style=sysv',
                        '-Wl,-z,max-page-size=4096', '-Wl,--no-undefined',
                        str(source), '-o', str(output), '-llog', '-ldl'],
                       check=True, timeout=30)
        cls.image = output.read_bytes()

    def test_listener_stale_readiness_and_interruption_remain_stoppable(self):
        # Android/Linux EAGAIN and EWOULDBLOCK both equal 11; EINTR equals 4.
        for error in (11, 4):
            with self.subTest(errno=error):
                listener = ListenerLifecycle(self.image, self.libraries, error)
                self.assertEqual(listener.receive(), 0xffffffff)
                self.assertEqual(listener.events, ['attach', 'poll', 'accept', 'poll',
                                                  'close:37', 'cleanup', 'detach'])
                self.assertEqual(listener.properties['sys.ehr.status'], 'loaded')
                listener.retire()
                self.assertEqual(listener.events[-4:], ['join', 'delete', 'destroy', 'free'])
                self.assertEqual(listener.closed, {37})
                self.assertFalse(listener.locked)

    def test_listener_expires_without_a_matching_connection(self):
        for scenario, first_poll in (
                ('quiet', []),
                ('wrong-peer', ['accept', 'close:39']),
                ('poll-eintr', []),
                ('accept-eintr', ['accept'])):
            with self.subTest(scenario=scenario):
                error = 4 if scenario == 'accept-eintr' else None
                listener = ListenerLifecycle(self.image, self.libraries, error, expiry=scenario)
                self.assertEqual(listener.receive(), 0xffffffff)
                expected = ['attach', 'poll', *first_poll, 'poll', 'close:37', 'cleanup', 'detach']
                self.assertEqual(listener.events, expected)
                self.assertEqual(listener.properties['sys.ehr.status'], 'loaded')
                listener.retire()
                self.assertEqual(listener.events, expected + ['join', 'delete', 'destroy', 'free'])
                self.assertEqual(listener.closed, {37, 39} if scenario == 'wrong-peer' else {37})
                self.assertFalse(listener.locked)

    def test_accepted_worker_exit_ends_connection_before_join_releases_it(self):
        for failure in (None, 'network_error', 'start_error', 'process_error', 'stop_after_accept'):
            with self.subTest(failure=failure):
                listener = ListenerLifecycle(self.image, self.libraries)
                if failure:
                    setattr(listener, failure, True)
                self.assertEqual(listener.receive(), 0xffffffff)
                expected = ['attach', 'poll', 'accept', 'network-create']
                if failure not in ('network_error', 'stop_after_accept'):
                    expected += ['clock', 'start']
                    if failure != 'start_error':
                        expected += ['process']
                expected += ['shutdown', 'close:37', 'cleanup', 'detach']
                self.assertEqual(listener.events, expected)
                self.assertEqual(listener.closed, {37})
                self.assertEqual(listener.properties['sys.ehr.status'], 'loaded')
                listener.retire()
                release = 'close:38' if failure == 'network_error' else 'network-delete'
                self.assertEqual(listener.events, expected + ['join', release,
                                                             'delete', 'destroy', 'free'])
                self.assertEqual(listener.closed, {37, 38})
                self.assertFalse(listener.locked)
                listener.retire()
                self.assertEqual(listener.events.count('join'), 1)
                self.assertEqual(listener.events.count('free'), 1)

    def test_worker_early_exit_and_stopped_worker_release_listener_before_retirement(self):
        for failure in ('attach_error', 'poll_error', 'accept_error', 'stopped'):
            with self.subTest(failure=failure):
                listener = ListenerLifecycle(self.image, self.libraries)
                if failure == 'accept_error':
                    listener.accept_error = 9  # EBADF is fatal, unlike stale readiness.
                elif failure != 'stopped':
                    setattr(listener, failure, True)
                self.assertEqual(listener.receive(stopped=failure == 'stopped'), 0xffffffff)
                expected = ['attach']
                if failure not in ('attach_error', 'stopped'):
                    expected += ['poll']
                    if failure == 'accept_error':
                        expected += ['accept']
                expected += ['close:37', 'cleanup']
                if failure != 'attach_error':
                    expected += ['detach']
                self.assertEqual(listener.events, expected)
                self.assertEqual(listener.properties['sys.ehr.status'], 'loaded')
                listener.retire()
                self.assertEqual(listener.events, expected + ['join', 'delete', 'destroy', 'free'])
                self.assertEqual(listener.closed, {37})
                self.assertFalse(listener.locked)
                listener.retire()
                self.assertEqual(listener.events.count('join'), 1)

    def test_secondary_screen_callbacks_use_cores_inner_stream_through_stop(self):
        self._exercise_screen_callbacks()

    def test_family_b_display_delivers_frames_to_native_renderer(self):
        from tests.test_codec import DecoderMachine
        from tests.test_lifecycle import jdk_tool

        # Feed an independently encoded frame at Home's full map resolution.
        encoded = subprocess.check_output([
            'ffmpeg', '-v', 'error', '-f', 'lavfi', '-i', 'smptebars=size=832x720:rate=15',
            '-frames:v', '1', '-an', '-c:v', 'libx264', '-profile:v', 'baseline',
            '-pix_fmt', 'yuv420p', '-x264-params', 'threads=1:keyint=1:bframes=0',
            '-f', 'h264', 'pipe:1'], timeout=10)
        reference = subprocess.check_output([
            'ffmpeg', '-v', 'error', '-f', 'h264', '-i', 'pipe:0', '-frames:v', '1',
            '-f', 'rawvideo', '-pix_fmt', 'yuv420p', 'pipe:1'], input=encoded, timeout=10)
        units = re.split(b'\x00\x00\x00?\x01', encoded)[1:]
        sps, pps, idr = [unit for unit in units if unit[0] & 31 in (7, 8, 5)]
        header = b'\0\0\0\1' + sps + b'\0\0\0\1' + pps
        record = (b'\1' + sps[1:4] + b'\xff\xe1' + struct.pack('>H', len(sps)) + sps
                  + b'\1' + struct.pack('>H', len(pps)) + pps)
        self.assertLessEqual(len(header), 64)
        self.assertLess(len(idr), 65536)
        frames = self._exercise_screen_callbacks((record, header, struct.pack('>I', len(idr)) + idr))

        with tempfile.TemporaryDirectory() as classes:
            subprocess.run([jdk_tool('javac'), '--release', '8', '-d', classes,
                            ROOT / 'native/java/ev/homeroutes/Avc.java', ROOT / 'tests/FrameReplay.java'],
                           check=True, timeout=20)
            converted = io.BytesIO(subprocess.check_output(
                [jdk_tool('java'), '-cp', classes, 'ev.homeroutes.FrameReplay'],
                input=frames, timeout=10))

        decoder = DecoderMachine()
        scratch = decoder.allocate(len(encoded) + 16)
        for width in (4, 2):
            with self.subTest(nal_bytes=width):
                handle = decoder.call('hr_decoder_create', 832, 720)
                self.assertNotEqual(handle, 0)
                try:
                    for is_picture in (False, True):
                        size, = struct.unpack('>I', converted.read(4))
                        self.assertLessEqual(size, len(encoded) + 16)
                        packet = converted.read(size)
                        self.assertEqual(len(packet), size)
                        decoder.uc.mem_write(scratch, packet)
                        status = decoder.call('hr_decoder_decode', handle, scratch, size, OBJECT)
                        self.assertEqual(status, int(is_picture))
                    w, h, pixels = decoder.picture()
                    self.assertEqual((w, h), (832, 720))
                    self.assertTrue(pixels == reference, 'Decoded Home pixels differ from FFmpeg')
                finally:
                    decoder.call('hr_decoder_destroy', handle)
        self.assertEqual(converted.read(), b'')

    def _exercise_screen_callbacks(self, sample=None):
        family_b = sample is not None
        owner, inner, other = OBJECT + 0xc00, OBJECT + 0x1400, OBJECT + 0x1500
        libraries = family_b_libraries() if family_b else self.libraries
        listener = ListenerLifecycle(self.image, libraries, owner=owner)
        m = listener.machine
        start, process_data, stop = 'ehr_screen_start', 'ehr_screen_process', 'ehr_screen_stop'
        if family_b:
            core, base = map_family_b(listener)
            utils = Elf(receiver_images('b')['utils'][1])
            def entry(name):
                return base + utils.symbol('ScreenStream' + name)
            start, process_data, stop = entry('Start'), entry('ProcessData'), entry('Stop')
            # Execute Core's lifecycle, including its ownership and cleanup order.
            # Only socket creation, allocation, release and loader boundaries are modeled.
            exports = libraries['libCarPlayCore.so'][2]
            session_start = core + exports.symbol('AirPlayReceiverSessionScreen_StartSession')
            session_stop = core + exports.symbol('AirPlayReceiverSessionScreen_StopSession')
            released = []
            def create(cpu):
                cpu.put(cpu.get(0), inner)
                cpu.external_return(0)
            def loopback(cpu):
                cpu.put(cpu.get(0), 43)
                cpu.external_return(0)
            def release(cpu):
                self.assertEqual(cpu.get(0), inner)
                self.assertEqual(cpu.words(inner + 12, 1), (0,))
                released.append(inner)
                cpu.external_return(0)
            def close(cpu):
                self.assertEqual(cpu.get(0), 43)
                released.append(43)
                cpu.external_return(0)
            listener.externals.update({
                core + 0x6528: loopback, core + 0x67f8: create,
                core + 0x6804: lambda cpu: cpu.uc.reg_write(UC_ARM_REG_PC, entry('SetDelegateContext')),
                core + 0x6810: lambda cpu: cpu.uc.reg_write(UC_ARM_REG_PC, start),
                core + 0x6798: lambda cpu: cpu.uc.reg_write(UC_ARM_REG_PC, stop),
                core + 0x5c4c: release, core + 0x645c: close,
            })
        else:
            m.put(listener.outer + 0x2f0, inner)
        config, packet = OBJECT + 0x1600, OBJECT + 0x1700
        frames = bytearray()
        if family_b:
            record, header, payload = sample
            packet = 0x40000000
            m.uc.mem_map(packet, 0x11000)
        else:
            header = bytes.fromhex('00000001 6742001ff40680b720 00000001 68ce3c80')
            payload = bytes.fromhex('00000002 6522')
        nal_bytes = 4
        m.uc.mem_write(packet, payload)
        if family_b:
            # Run both stock format converters, not a pre-filled ScreenStream.
            _, helpers, lib = libraries['libCarPlayCoreUtils.so']
            m.map_image(lib.data, helpers)
            convert = helpers + lib.symbol('H264ConvertAVCCtoAnnexBHeader')
            allocations = iter((config, config + 0x40))
            def allocate(cpu):
                self.assertEqual(cpu.get(0), len(header))
                cpu.external_return(next(allocations))
            def copy(cpu):
                dst, src, size = cpu.get(0), cpu.get(1), cpu.get(2)
                cpu.uc.mem_write(dst, bytes(cpu.uc.mem_read(src, size)))
                cpu.external_return(dst)
            listener.externals.update({
                base + 0x13970: lambda cpu: cpu.uc.reg_write(UC_ARM_REG_PC, convert),
                base + 0x1397c: allocate,
                base + 0x13934: lambda cpu: cpu.external_return(listener.free()),
                helpers + 0xea60: copy,
            })
            avcc = OBJECT + 0x1800
            m.uc.mem_write(avcc, record)
            listener.call(entry('SetDelegateContext'), other, 1)
            for screen in (inner, other):
                listener.call(entry('SetWidthHeight'), screen, 832, 720)
        else:
            for screen, address in ((inner, config), (other, config + 0x40)):
                m.uc.mem_write(address, header)
                m.put(screen + 8, 1, address, len(header), 0, 4, 832, 720)

        token = 0x123456789abcdef0
        calls, completed, buffers = [], [], {}

        def get_env():
            m.put(m.get(1), OBJECT)
            return 0

        def check_method(name):
            self.assertEqual((m.get(0), m.get(1), m.get(2)),
                             (OBJECT, OBJECT + 0x100, 0x101 + listener.methods.index(name)))

        def started():
            check_method('started')
            calls.append('started')
            return token

        def direct_buffer():
            ref = m.get(1) + 0x200
            buffers[ref] = (m.get(1), m.get(2) | m.get(3) << 32)
            return ref

        def delete_local():
            del buffers[m.get(1)]
            return 0

        def frame():
            check_method('frame')
            # Header in r3; the final jlong is 8-byte aligned after five stack words.
            data, nal, width, height, first, session = struct.unpack('<5I4xQ', m.uc.mem_read(m.get(13), 32))
            self.assertEqual(buffers[m.get(3)], (config, len(header)))
            self.assertEqual(m.uc.mem_read(config, len(header)), header)
            self.assertEqual(buffers[data], (packet, len(payload)))
            self.assertEqual((nal, width, height), (nal_bytes, 832, 720))
            if family_b and first:
                frames.append(nal)
                for ref in (m.get(3), data):
                    address, length = buffers[ref]
                    frames.extend(struct.pack('>I', length))
                    frames.extend(m.uc.mem_read(address, length))
            calls.append(('frame', first, session))
            return 0

        def stopped():
            check_method('stopped')
            # Three fixed JNI arguments leave only r3, so the jlong starts at SP.
            calls.append(('stopped', struct.unpack('<Q', m.uc.mem_read(m.get(13), 8))[0]))
            return 0

        for slot, callback in ((6, get_env), (23, delete_local), (129, frame), (132, started),
                               (141, stopped), (228, lambda: 0), (229, direct_buffer)):
            m.put(OBJECT + 0x400 + slot * 4, listener.external(callback, wide=slot == 132))
        completion = listener.external(lambda: completed.append(m.get(0)) or 0)

        def process(screen):
            result = listener.call(process_data, screen, packet, len(payload), 0,
                                   123, 456, 0, completion, screen)
            self.assertEqual(completed, [screen])
            completed.clear()
            self.assertFalse(buffers)
            return result

        rejected = -6700 & 0xffffffff
        self.assertEqual(listener.call(start, other), rejected)
        if family_b:
            self.assertEqual(listener.call(session_start, listener.outer, 1), 0)
            self.assertEqual(m.words(listener.outer + 0x2f0, 1), (inner,))
            self.assertEqual(process(inner), rejected)
            self.assertEqual(listener.call(entry('SetAVCC'), inner, avcc, len(record)), 0)
        else:
            self.assertEqual(listener.call(start, inner), 0)
        self.assertEqual(process(inner), 0)
        self.assertEqual(listener.properties['sys.ehr.status'], 'receiving')
        self.assertEqual(process(other), rejected)
        listener.call(stop, other)
        self.assertNotIn(config, listener.freed)
        self.assertEqual(process(inner), 0)
        expected = ['started', ('frame', 1, token), ('frame', 0, token)]
        self.assertEqual(calls, expected)

        if family_b:
            # A truncated replacement must leave the current decoder configuration usable.
            self.assertNotEqual(listener.call(entry('SetAVCC'), inner, avcc, len(record) - 1), 0)
            self.assertNotIn(config, listener.freed)
            self.assertEqual(process(inner), 0)
            expected.append(('frame', 0, token))
            nal_bytes = 2
            payload = payload[2:]
            m.uc.mem_write(packet, payload)
            m.uc.mem_write(avcc + 4, b'\xfd')
            self.assertEqual(listener.call(entry('SetAVCC'), inner, avcc, len(record)), 0)
            self.assertEqual(listener.freed.count(config), 1)
            config += 0x40
            self.assertEqual(process(inner), 0)
            expected.append(('frame', 1, token))
            self.assertEqual(calls, expected)
            for who, kind, handled in ((owner, 110, False), (other, 111, False), (owner, 111, True)):
                m.set(13, STACK)
                m.set(5, who)
                m.set(12, kind)
                target = m.run(core + 0xf766, {core + 0xf76a, core + 0xf786}, listener.externals)
                self.assertEqual(target, core + (0xf786 if handled else 0xf76a))
                self.assertEqual(listener.alternate(4, owner, 'ehr_dispatch_b'), int(not handled))
        else:
            self.assertEqual(listener.alternate(5, owner), 1)
        self.assertEqual(listener.call(start, inner), rejected)
        self.assertEqual(process(inner), rejected)
        self.assertEqual(calls, expected)
        if family_b:
            listener.call(session_stop, listener.outer)
            listener.call(session_stop, listener.outer)
            self.assertEqual(released, [inner, 43])
            self.assertEqual(m.words(listener.outer + 0x2ec, 2), (0xffffffff, 0))
        else:
            listener.call(stop, inner)
            listener.call(stop, inner)
            m.put(listener.outer + 0x2f0, 0)
        self.assertEqual(m.words(inner + 12, 1), (0,))
        self.assertEqual(calls, expected + [('stopped', token)])
        listener.receive()  # The worker's fallback must not stop the same token again.
        self.assertEqual(listener.freed.count(config), 1)
        self.assertEqual(calls, expected + [('stopped', token)])
        self.assertEqual(listener.properties['sys.ehr.status'], 'loaded')
        return frames

    def test_explicit_stop_only_consumes_the_matching_registration(self):
        owner, unrelated = OBJECT + 0xc00, OBJECT + 0xc04
        listener = ListenerLifecycle(self.image, self.libraries, owner=owner)
        self.assertEqual(listener.alternate(4, owner), 1)
        self.assertEqual(listener.alternate(4, unrelated), 0)
        self.assertEqual(listener.alternate(5, unrelated), 0)
        self.assertEqual(listener.alternate(4, owner), 1)

        self.assertEqual(listener.alternate(5, owner), 1)
        self.assertEqual(listener.alternate(4, owner), 0)
        self.assertEqual(listener.events, [])  # Core's queue must not join the listener.
        self.assertEqual(listener.receive(), 0xffffffff)
        self.assertEqual(listener.events, ['attach', 'close:37', 'cleanup', 'detach'])
        self.assertIsNone(listener.queued)
        listener.retire()
        self.assertTrue(listener.joined)
        self.assertEqual(listener.closed, {37})
        self.assertEqual(listener.alternate(4, owner), 0)

    def test_queued_idle_reconciliation_is_discarded_after_teardown(self):
        owner, unrelated = OBJECT + 0xc00, OBJECT + 0xc04
        for teardown in (None, 'explicit', 'full'):
            with self.subTest(teardown=teardown):
                listener = ListenerLifecycle(self.image, self.libraries, owner=owner)
                self.assertEqual(listener.alternate(4, owner), 1)
                self.assertEqual(listener.receive(), 0xffffffff)
                self.assertIn('process', listener.events)
                self.assertEqual(listener.alternate(4, owner), 0)
                self.assertIsNotNone(listener.queued)
                self.assertNotIn('idle-update', listener.events)
                self.assertEqual(listener.alternate(5, unrelated), 0)
                if teardown == 'explicit':
                    self.assertEqual(listener.alternate(5, owner), 1)
                    self.assertEqual(listener.alternate(5, owner), 0)
                elif teardown == 'full':
                    listener.retire()

                before_delivery = len(listener.events)
                listener.call(*listener.queued)
                expected = [] if teardown else ['idle-update']
                self.assertEqual(listener.events[before_delivery:],
                                 expected + ['release-owner', 'free-idle-event'])
                if teardown != 'full':
                    listener.retire()

    def test_android19_binds_actual_exporters_and_completes_initialization(self):
        for family, libraries in [('a', self.libraries), ('b', family_b_libraries())]:
            with self.subTest(family=family):
                startup = Startup(self.image, libraries)
                self.assertNotIn('CFDictionaryGetValue', libraries['libCarPlayCore.so'][2].symbols)
                self.assertEqual(startup.initialize(), 1)
                self.assertEqual(startup.properties['sys.ehr.status'], 'native-bound')
                self.assertEqual(startup.methods, ['frame', 'started', 'stopped'])
                for export in (*CORE_PROFILE, 'AirPlayReceiverSessionScreen_StopSession',
                               'AirPlayReceiverSessionGetDispatchQueue'):
                    self.assertIn((1, export), startup.bindings)
                self.assertIn((2, 'CFRetain'), startup.bindings)
                self.assertIn((2, 'dispatch_async_f'), startup.bindings)

    def test_mixed_or_non_thumb_profile_fails_before_jni_and_allows_retry(self):
        libraries = family_b_libraries()
        core = libraries['libCarPlayCore.so'][2]
        other = self.libraries['libCarPlayCore.so'][2]
        for name in CORE_PROFILE:
            original = core.symbol(name)
            for offset in (other.symbol(name), original & ~1):
                with self.subTest(name=name, offset=hex(offset)):
                    startup = Startup(self.image, libraries)
                    core.symbols[name] = offset
                    try:
                        self.assertEqual(startup.initialize(), 0)
                        self.assertEqual(startup.properties['sys.ehr.status'], 'unsupported-receiver-profile')
                        self.assertEqual(startup.methods, [])
                    finally:
                        core.symbols[name] = original
                    self.assertEqual(startup.initialize(), 1)

    def test_family_b_stream_refusals_resume_stock_without_changing_reply(self):
        startup = DisplayStartup(self.image, family_b_libraries())
        reads = []
        def read_number():
            reads.append(startup.key())
            return startup.get_number()
        startup.cf['CFDictionaryGetInt64'] = read_number
        self.assertEqual(startup.initialize(), 1)
        core, _ = map_family_b(startup)
        m = startup.machine
        primary = startup.object({'type': 110})
        streams = startup.object([primary])
        reply = startup.object({'streams': streams})
        for ready, kind, connection in [(False, 111, 1), (True, 110, 1), (True, 111, 0)]:
            with self.subTest(ready=ready, kind=kind, connection=connection):
                if ready:
                    startup.call('Java_ev_homeroutes_Bridge_ready', OBJECT, OBJECT + 0x100)
                m.set(11, OBJECT + 0xc00)
                m.set(7, startup.object({'streamConnectionID': connection}))
                m.set(10, kind)
                m.put(STACK + 0x58, reply)
                before = m.registers()
                target = m.run(core + 0x117a0, {core + 0x117a4, core + 0x117ac}, startup.externals)
                self.assertEqual(target, core + 0x117a4)
                self.assertEqual(reads, ['streamConnectionID'] if ready and kind == 111 else [])
                before[0] = core + 0x200c8
                self.assertEqual(m.registers(), before)
                self.assertEqual(startup.objects[reply], {'streams': streams})
                self.assertEqual(startup.objects[streams], [primary])
                self.assertEqual(startup.objects[primary], {'type': 110})

    def test_family_b_display_selection_and_feature_offer_through_both_gates(self):
        startup = DisplayStartup(self.image, family_b_libraries())
        self.assertEqual(startup.initialize(), 1)
        core, _ = map_family_b(startup)
        m = startup.machine
        startup.call('Java_ev_homeroutes_Bridge_ready', OBJECT, OBJECT + 0x100)
        primary = {'type': 110, 'widthPixels': 1920, 'heightPixels': 720}
        main = startup.object(dict(primary))
        for choice, suffix in [('map', '/map'), ('card', '/instructioncard'), ('both', '')]:
            startup.settings = 'map-content=' + choice
            info = startup.object({'displays': startup.object([main])})
            startup.externals[core + 0x91fc] = lambda cpu: cpu.external_return(info)
            for _ in range(2):
                m.run(core + 0x9c20, {core + 0x9c24}, startup.externals)
                self.assertEqual(m.get(0), info)
                self.assertEqual(m.get(13), STACK)
                first, second = startup.objects[startup.objects[info]['displays']]
                self.assertEqual(first, main)
                self.assertEqual(startup.objects[main], primary)
                self.assertEqual(startup.objects[second]['type'], 111)
                self.assertEqual(startup.objects[second]['initialURL'], 'maps:/car/instrumentcluster' + suffix)

        old, alt = OBJECT + 0x1200, OBJECT + 0x1300
        m.uc.mem_write(old + 8, b'other\0')
        m.uc.mem_write(alt + 8, b'altScreen\0')
        for offer in (False, True):
            request = startup.object({'features': startup.object([old, alt] if offer else [old])})
            reply = startup.object({'enabledFeatures': startup.object([old])})
            m.put(STACK + 0x70, request)
            m.put(STACK + 0x58, reply)
            for _ in range(2):
                m.run(core + 0x124b8, {core + 0x124be}, startup.externals)
                self.assertEqual(m.get(0), core + 0x200c8)
                self.assertEqual(m.get(13), STACK)
                enabled = startup.objects[startup.objects[reply]['enabledFeatures']]
                self.assertEqual([startup.text(p + 8) for p in enabled],
                                 ['other', 'altScreen'] if offer else ['other'])

    def test_family_b_idle_and_full_teardown_preserve_the_primary_display(self):
        owner = OBJECT + 0xc00
        listener = ListenerLifecycle(self.image, family_b_libraries(), owner=owner)
        core, _ = map_family_b(listener)
        m = listener.machine
        for who, primary, expected in [(owner, 0, 1), (OBJECT, 0, 0), (OBJECT, 7, 7)]:
            m.set(0, OBJECT)
            m.set(10, who)
            m.put(OBJECT + 0x16c4, primary)
            m.run(core + 0xd97a, {core + 0xd980}, listener.externals)
            self.assertEqual(m.get(6), expected)
            self.assertEqual(m.words(OBJECT + 0x16c4, 1), (primary,))
        for who in (OBJECT, owner):
            m.set(5, who)
            m.set(9, 0x12345)
            m.run(core + 0xf802, {core + 0xf806}, listener.externals)
            self.assertEqual(m.registers()[:2], [who, 0x12345])
            self.assertEqual(m.get(13), STACK)
            self.assertEqual(listener.alternate(4, owner, 'ehr_dispatch_b'), int(who != owner))

    def test_secondary_map_selection_preserves_primary_and_is_idempotent(self):
        startup = DisplayStartup(self.image, self.libraries)
        self.assertEqual(startup.initialize(), 1)
        startup.settings = 'cp-resolution=540p\n'
        primary = {'type': 110, 'uuid': 'existing-main', 'initialURL': 'existing-main-content',
                   'widthPixels': 1920, 'heightPixels': 720, 'features': 10}
        main = startup.object(dict(primary))
        original = startup.object([main])
        info = startup.object({'displays': original, 'unrelated': 47})
        startup.call('ehr_dispatch', 1, 1, info)
        self.assertEqual(startup.objects[info]['displays'], original)  # Disabled until renderer ready.
        startup.call('Java_ev_homeroutes_Bridge_ready', OBJECT, OBJECT + 0x100)
        startup.call('ehr_dispatch', 1, 1, info)
        displays = startup.objects[info]['displays']
        added = startup.objects[displays]
        self.assertEqual(len(added), 2)
        self.assertEqual(added[0], main)
        self.assertEqual(startup.objects[main], primary)
        self.assertEqual(startup.objects[original], [main])
        self.assertEqual(startup.objects[info]['unrelated'], 47)
        alternate = startup.objects[added[1]]
        self.assertEqual(alternate['type'], 111)
        self.assertEqual(alternate['initialURL'], 'maps:/car/instrumentcluster/map')
        self.assertEqual(alternate['primaryInputDevice'], 0)
        self.assertEqual((alternate['widthPixels'], alternate['heightPixels']), (624, 540))
        startup.settings = 'cp-resolution=native\n'
        startup.call('ehr_dispatch', 1, 1, info)
        self.assertEqual(startup.objects[info]['displays'], displays)
        self.assertEqual(len(startup.objects[displays]), 2)

    def _info_display(self, startup, settings):
        startup.settings = settings
        info = startup.object({'displays': startup.object([])})
        startup.call('ehr_dispatch', 1, 1, info)
        added = startup.objects[startup.objects[info]['displays']]
        self.assertEqual(len(added), 1)
        return startup.objects[added[0]]

    def test_secondary_content_setting_selects_initial_url(self):
        startup = DisplayStartup(self.image, self.libraries)
        self.assertEqual(startup.initialize(), 1)
        startup.call('Java_ev_homeroutes_Bridge_ready', OBJECT, OBJECT + 0x100)
        cases = (
            (None, 'maps:/car/instrumentcluster/map'),
            ('#changed map-content\nmap-content=map\n', 'maps:/car/instrumentcluster/map'),
            ('map-content=card\n', 'maps:/car/instrumentcluster/instructioncard'),
            ('map-content=both\n', 'maps:/car/instrumentcluster'),
            ('other=both\nmap-content=card', 'maps:/car/instrumentcluster/instructioncard'),
            ('map-content=both\nother=card\n', 'maps:/car/instrumentcluster'),
        )
        baseline = None
        for settings, url in cases:
            with self.subTest(settings=settings):
                display = self._info_display(startup, settings)
                self.assertEqual(display['initialURL'], url)
                fields = {key: value for key, value in display.items() if key != 'initialURL'}
                if baseline is None:
                    baseline = fields
                else:
                    self.assertEqual(fields, baseline)
        self.assertEqual(baseline, {
            'uuid': '6e5ec292-3498-4ae7-9669-29760fba4321',
            'type': 111, 'widthPixels': 832, 'heightPixels': 720, 'maxFPS': 15,
            'widthPhysical': 105, 'heightPhysical': 92, 'features': 0,
            'primaryInputDevice': 0,
        })

    def test_secondary_resolution_and_content_are_reread_in_either_order(self):
        startup = DisplayStartup(self.image, self.libraries)
        self.assertEqual(startup.initialize(), 1)
        startup.call('Java_ev_homeroutes_Bridge_ready', OBJECT, OBJECT + 0x100)
        for choice, suffix in [('map', '/map'), ('card', '/instructioncard'), ('both', '')]:
            content = f'map-content={choice}\n'
            for resolution, size in [('540p', (624, 540)), ('native', (832, 720))]:
                pixels = f'cp-resolution={resolution}\r\n'
                for settings in (content + pixels, pixels + content):
                    with self.subTest(settings=settings):
                        display = self._info_display(startup, settings)
                        self.assertEqual(display['type'], 111)
                        self.assertEqual(display['initialURL'], 'maps:/car/instrumentcluster' + suffix)
                        self.assertEqual((display['widthPixels'], display['heightPixels']), size)
                        self.assertEqual((display['widthPhysical'], display['heightPhysical']), (105, 92))
                        self.assertEqual(display['maxFPS'], 15)

    def test_secondary_settings_default_independently_and_first_match_wins(self):
        startup = DisplayStartup(self.image, self.libraries)
        self.assertEqual(startup.initialize(), 1)
        startup.call('Java_ev_homeroutes_Bridge_ready', OBJECT, OBJECT + 0x100)
        cases = (
            ('map-content=card x\ncp-resolution=540p \t', '/map', (624, 540)),
            ('cp-resolution=unknown\nmap-content=card', '/instructioncard', (832, 720)),
            ('cp-resolution=540P\nmap-content=both', '', (832, 720)),
            ('map-content=both\ncp-resolution=540p extra\n', '', (832, 720)),
            ('aa-resolution=540p\ncp-resolution=\n', '/map', (832, 720)),
            ('cp-resolution=native\ncp-resolution=540p\n', '/map', (832, 720)),
            ('map-content=card\nmap-content=both\ncp-resolution=540p', '/instructioncard', (624, 540)),
            (None, '/map', (832, 720)),
        )
        for settings, suffix, size in cases:
            with self.subTest(settings=settings):
                display = self._info_display(startup, settings)
                self.assertEqual(display['initialURL'], 'maps:/car/instrumentcluster' + suffix)
                self.assertEqual((display['widthPixels'], display['heightPixels']), size)

    def test_secondary_content_change_applies_on_next_info_call(self):
        startup = DisplayStartup(self.image, self.libraries)
        self.assertEqual(startup.initialize(), 1)
        startup.call('Java_ev_homeroutes_Bridge_ready', OBJECT, OBJECT + 0x100)
        first = self._info_display(startup, 'map-content=card\n')
        second = self._info_display(startup, 'map-content=both\n')
        self.assertEqual(first['initialURL'], 'maps:/car/instrumentcluster/instructioncard')
        self.assertEqual(second['initialURL'], 'maps:/car/instrumentcluster')
        first.pop('initialURL')
        second.pop('initialURL')
        self.assertEqual(first, second)

    def test_invalid_or_unrelated_content_setting_keeps_map_url(self):
        startup = DisplayStartup(self.image, self.libraries)
        self.assertEqual(startup.initialize(), 1)
        startup.call('Java_ev_homeroutes_Bridge_ready', OBJECT, OBJECT + 0x100)
        for settings in (None, '', 'other=both\n', 'map-content=\n',
                         'map-content=other\n', 'map-content=Card\n',
                         'map-content=cards\n', 'map-content=card x\n',
                         'map-content=bothx\n', 'map-content=bothxxxxxxxxx\n',
                         'map-content=-1\n'):
            with self.subTest(settings=settings):
                display = self._info_display(startup, settings)
                self.assertEqual(display['initialURL'], 'maps:/car/instrumentcluster/map')

    def test_existing_secondary_display_is_not_replaced(self):
        startup = DisplayStartup(self.image, self.libraries)
        self.assertEqual(startup.initialize(), 1)
        original = {'type': 111, 'uuid': 'another-display', 'initialURL': 'other-content'}
        alternate = startup.object(dict(original))
        displays = startup.object([alternate])
        info = startup.object({'displays': displays})
        startup.call('Java_ev_homeroutes_Bridge_ready', OBJECT, OBJECT + 0x100)
        startup.call('ehr_dispatch', 1, 1, info)
        self.assertEqual(startup.objects[info]['displays'], displays)
        self.assertEqual(startup.objects[alternate], original)
        self.assertEqual(startup.objects[displays], [alternate])

    def test_missing_export_fails_closed_with_retained_name_then_retries(self):
        for symbol in ('CFDictionaryGetValue', *CORE_PROFILE,
                       'AirPlayReceiverSessionScreen_StopSession',
                       'AirPlayReceiverSessionGetDispatchQueue', 'CFRetain', 'dispatch_async_f',
                       'kCFLArrayCallBacksCFLTypes', 'kCFLDictionaryKeyCallBacksCFLTypes',
                       'kCFLDictionaryValueCallBacksCFLTypes'):
            with self.subTest(symbol=symbol):
                startup = Startup(self.image, self.libraries)
                startup.missing = symbol
                self.assertEqual(startup.initialize(), 0)
                self.assertEqual(startup.properties['sys.ehr.status'], 'missing:' + symbol)
                self.assertEqual(startup.methods, [])
                startup.missing = None
                self.assertEqual(startup.initialize(), 1)
                self.assertEqual(startup.opens, ['libCarPlayCore.so', 'libCarPlayCoreUtils.so'])

    def test_missing_library_reports_owner_then_retries(self):
        for library, status in (('libCarPlayCore.so', 'core-open-failed'),
                                ('libCarPlayCoreUtils.so', 'coreutils-open-failed')):
            with self.subTest(library=library):
                startup = Startup(self.image, self.libraries)
                startup.missing_library = library
                self.assertEqual(startup.initialize(), 0)
                self.assertEqual(startup.properties['sys.ehr.status'], status)
                startup.missing_library = None
                self.assertEqual(startup.initialize(), 1)

    def test_failed_jni_lookup_never_publishes_partial_initialization(self):
        for method in ('frame', 'started', 'stopped'):
            with self.subTest(method=method):
                startup = Startup(self.image, self.libraries)
                startup.missing_method = method
                self.assertEqual(startup.initialize(), 0)
                self.assertEqual(startup.properties['sys.ehr.status'], 'jni:' + method)
                # The caller handles the Java exception; a repeated failure must stay failed.
                startup.pending_exception = False
                self.assertEqual(startup.initialize(), 0)
                startup.pending_exception = False
                startup.missing_method = None
                self.assertEqual(startup.initialize(), 1)
                self.assertEqual(startup.properties['sys.ehr.status'], 'native-bound')


if __name__ == '__main__':
    unittest.main()
