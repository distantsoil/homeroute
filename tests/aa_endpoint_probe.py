# Copyright 2026 distantsoil
# SPDX-License-Identifier: AGPL-3.0-only
"""Off-car endpoint transaction: python -m tests.aa_endpoint_probe <HomeRoute native .so>.

Runs the compiled JNI bridge and stock EV6 registration/discovery in Unicorn.
JNI, protobuf, stock close, focus and ACK transport are doubles; no phone runs.
"""
import argparse
import hashlib
from pathlib import Path

from tests.aa_router_probe import REVIEWED, check
from unicorn.arm_const import UC_ARM_REG_C1_C0_2, UC_ARM_REG_FPEXC
from tests.test_gates import ROOT, OBJECT, RETURN, STACK, UC_HOOK_CODE, UC_ARM_REG_PC
from tests.test_native_startup import Startup, Elf

STOCK = 0x10000000
ROUTER, MAIN, VIDEO, INPUT = (OBJECT + offset for offset in (0xc00, 0xb00, 0xb80, 0x1b00))
GAL_JAVA, VIDEO_JAVA, INPUT_JAVA = (OBJECT + offset for offset in (0x1600, 0x1604, 0x1608))
SLOT_VIDEO, SLOT_INPUT = (ROUTER + 0x100 + channel * 4 for channel in (14, 15))
JAVA_NATIVE = {GAL_JAVA: ROUTER, VIDEO_JAVA: VIDEO, INPUT_JAVA: INPUT}
FIELDS = {'mNativeGalReceiver': GAL_JAVA, 'mNativeVideoSink': VIDEO_JAVA,
          'mNativeInputSource': INPUT_JAVA}


class Endpoint(Startup):
    def __init__(self, image, stock, failure=None):
        self.failure = failure
        self.stock = Elf(stock)
        self.registrations = []
        self.metadata = {}
        self.merged = []
        self.calls = []
        self.buffers = []
        self.acks = []
        self.focus = []
        self.requests = []
        self.tickets = []
        self.accept_frame = True
        self.native = dict(JAVA_NATIVE)
        super().__init__(image, {'libautoreceiver_infobank.so': (1, STOCK, self.stock)}, {
            'dlclose': lambda: 0, 'pthread_mutex_lock': lambda: 0,
            'pthread_mutex_unlock': lambda: 0,
            '__aeabi_memcpy4': self.copy, '__aeabi_memclr8': self.clear,
        })
        m = self.machine
        m.uc.reg_write(UC_ARM_REG_C1_C0_2, 0xf00000)
        m.uc.reg_write(UC_ARM_REG_FPEXC, 0x40000000)
        m.map_image(stock, STOCK)
        self.video_vtable = self.stock_symbol('_ZTV9VideoSink') + 8
        self.input_vtable = self.stock_symbol('_ZTV11InputSource') + 8
        m.put(ROUTER + 0x100 + 4, MAIN)
        m.uc.mem_write(ROUTER, b'\0' + b'\xff' * 255)
        m.put(ROUTER + 0x4fc, ROUTER + 0x500)
        self.control = ROUTER + 0xd20
        m.put(ROUTER + 0x100, self.control)
        m.put(self.control + 4, 1, ROUTER, 0)
        for obj, table, channel in ((MAIN, self.video_vtable, 1), (VIDEO, self.video_vtable, 14),
                                    (INPUT, self.input_vtable, 15)):
            m.put(obj, table, 0, ROUTER, channel)
        m.put(VIDEO + 0x14, 3, 0xffffffff, 1)
        # Stock addSupportedConfiguration gives every sink an idle ProjectionRenderer.
        m.put(VIDEO + 0x30, OBJECT + 0x1660)
        m.put(VIDEO + 0x34, 1)
        m.put(VIDEO + 0x40, OBJECT + 0x1640, OBJECT + 0x1648)
        m.put(OBJECT + 0x1640, 0, OBJECT + 0x1650)
        m.put(OBJECT + 0x1650 + 0x24, 1, 2)
        for slot, cb in ((6, lambda: 0x4001), (14, self.throw), (22, lambda: 0),
                         (23, lambda: 0), (24, self.same), (31, lambda: m.get(1)),
                         (94, self.field), (101, self.long_field), (117, self.invoke_bridge), (141, self.invoke_bridge),
                         (228, lambda: int(self.pending_exception)), (229, self.buffer)):
            m.put(OBJECT + 0x400 + 4 * slot, self.external(cb, wide=slot == 101))
        m.put(OBJECT + 0x200, OBJECT + 0x240)
        m.put(OBJECT + 0x240 + 6 * 4, self.external(self.get_env))
        if failure == 'duplicate':
            m.put(SLOT_INPUT, MAIN)
        elif failure == 'unknown':
            m.put(INPUT + 0xc, 255)
        elif failure == 'active':
            m.uc.mem_write(ROUTER + 5, b'\x01')

    def stock_symbol(self, name):
        return STOCK + self.stock.symbol(name)

    def copy(self):
        m = self.machine
        m.uc.mem_write(m.get(0), bytes(m.uc.mem_read(m.get(1), m.get(2))))
        return m.get(0)

    def clear(self):
        m = self.machine
        m.uc.mem_write(m.get(0), bytes(m.get(1)))
        return m.get(0)

    def field(self):
        return FIELDS[self.text(self.machine.get(2))]

    def long_field(self):
        m = self.machine
        check(m.get(1) == m.get(2), 'Wrong field read on endpoint object')
        return self.native[m.get(1)]

    def same(self):
        return int(self.machine.get(1) == self.machine.get(2))

    def method(self):
        name, sig = (self.text(self.machine.get(i)) for i in (2, 3))
        check(sig == {'aaConfig': '(Ljava/nio/ByteBuffer;)V', 'aaFrame': '(Ljava/nio/ByteBuffer;I)Z',
                      'aaStarted': '()V', 'aaStopped': '()V'}[name], 'Wrong Bridge callback ABI')
        self.methods.append(name)
        return len(self.methods)

    def throw(self):
        self.pending_exception = True
        return 0

    def get_env(self):
        self.machine.put(self.machine.get(1), OBJECT)
        return 0

    def buffer(self):
        m = self.machine
        self.buffers.append(bytes(m.uc.mem_read(m.get(1), m.get(2))))
        return len(self.buffers)

    def invoke_bridge(self):
        m = self.machine
        name = self.methods[m.get(2) - 1]
        data = self.buffers[m.get(3) - 1] if name in ('aaConfig', 'aaFrame') else None
        self.calls.append((name, data))
        if name == 'aaFrame':
            self.tickets.append(m.words(m.get(13), 1)[0])
            return int(self.accept_frame)
        return 0

    def ack(self):
        self.acks.append(tuple(self.machine.get(i) for i in range(3)))
        return 0

    def symbol(self):
        name = self.text(self.machine.get(1))
        if 'setVideoFocus' in name:
            check(name in self.stock.symbols, 'No factory VideoSink focus setter')
            def focus():
                self.focus.append(tuple(self.machine.get(i) for i in range(3)))
                return 0
            return self.external(focus)
        if 'ackFrames' in name:
            check(name in self.stock.symbols, f'Unknown stock ACK method: {name}')
            return self.external(self.ack)
        if 'ParsePartialFromArray' in name:
            def parse():
                m = self.machine
                self.metadata[m.get(0)] = bytes(m.uc.mem_read(m.get(1), m.get(2)))
                return 1
            return self.external(parse)
        if any(part in name for part in ('MediaSinkService', 'InputSourceService', 'VideoConfiguration')):
            check(name in self.stock.symbols, f'Protobuf entry point does not exist: {name}')
            if 'MergeFrom' in name:
                def merge():
                    m = self.machine
                    self.merged.append((m.get(0), self.metadata[m.get(1)]))
                    return 0
                return self.external(merge)
            return self.external(lambda: 0)
        return super().symbol()

    def run(self, entry, *arguments):
        m = self.machine
        for i, val in enumerate(arguments[:4]):
            m.set(i, val)
        m.set(13, STACK)
        if len(arguments) > 4:
            m.put(STACK, *arguments[4:])
        m.set(14, RETURN | 1)
        register = self.stock_symbol('_ZN13MessageRouter15registerServiceEP20ProtocolEndpointBase') & ~1

        def trace(uc, address, _size, _user):
            if address in self.externals:
                self.externals[address](m)
            elif address == register:
                self.registrations.append(m.get(1))
                if self.failure == 'second' and m.get(1) == INPUT:
                    m.external_return(0)

        hook = m.uc.hook_add(UC_HOOK_CODE, trace)
        try:
            m.uc.emu_start(entry, RETURN, count=12000)
        finally:
            m.uc.hook_del(hook)
        check(m.uc.reg_read(UC_ARM_REG_PC) == RETURN, 'JNI or virtual call did not return')
        return m.get(0)

    def attach(self, profile=1):
        entry = self.elf.symbols.get('Java_ev_homeroutes_AaSession_nativeAttach')
        check(entry is not None, 'Native auxiliary attach is missing')
        return self.run(entry, OBJECT, 0x4001, GAL_JAVA, VIDEO_JAVA, INPUT_JAVA, profile)

    def detach(self):
        entry = self.elf.symbol('Java_ev_homeroutes_AaSession_nativeDetach')
        self.run(entry, OBJECT, 0x4001, GAL_JAVA)

    def controller_start(self):
        # Run the real Controller::start through the version sender. Stub only allocation,
        # logcat and the outbound transport; offsets are relative to the reviewed sender.
        m = self.machine
        sender = self.stock_symbol('_ZN10Controller18sendVersionRequestEv') & ~1
        transport = self.stock_symbol('_ZN13MessageRouter24queueOutgoingUnencryptedEhPvj') & ~1

        def intercept(uc, address, size, user):
            if address == transport:
                self.requests.append((m.get(0), m.get(1), bytes(uc.mem_read(m.get(2), m.get(3)))))
                m.external_return(0)
            elif address == sender + 8:
                m.set(0, OBJECT + 0x1850)
                uc.reg_write(UC_ARM_REG_PC, (address + 4) | 1)
            elif address in (sender + 0x2c, sender + 0x40):
                uc.reg_write(UC_ARM_REG_PC, (address + 4) | 1)

        hook = m.uc.hook_add(UC_HOOK_CODE, intercept)
        try:
            self.run(self.stock_symbol('_ZN10Controller5startEv'), self.control)
        finally:
            m.uc.hook_del(hook)

    def discovery(self, expected='10003001380240828004', resolution=1, codec='5003'):
        m = self.machine
        # Reuse proto storage already allocated by the caller, exercising the
        # OEM addDiscoveryInfo branches without faking a C++ allocator.
        # The controller itself contributes no discovery service.
        m.put(ROUTER + 0x100, 0)
        base = (OBJECT & ~4095) + 0x2000
        m.uc.mem_map(base, 4096)
        response, services = base, base + 0x100
        service = [base + 0x200 + i * 0x60 for i in range(3)]
        primary_media, aux_media, aux_input = [base + 0x400 + i * 0x60 for i in range(3)]
        primary_config, aux_config = base + 0x600, base + 0x660
        config_entries = base + 0x700
        m.put(response + 0x24, services, 0, 3, 3)
        m.put(services, *service)
        for i, media, config in ((0, primary_media, primary_config), (1, aux_media, aux_config)):
            entries = config_entries + 4 * i
            m.put(service[i] + 0x28, media)
            m.put(media + 0x3c, entries, 0, 1, 1)
            m.put(entries, config)
        m.put(service[2] + 0x2c, aux_input)
        m.put(MAIN + 0x14, 3)
        m.put(MAIN + 0x40, base + 0x800, base + 0x808)
        m.put(base + 0x800, 0, base + 0x820)
        m.put(base + 0x820 + 0x24, 3, 1)
        m.put(INPUT + 0x44, INPUT + 0x3c)
        m.put(INPUT + 0x74, INPUT + 0x6c)
        populate = self.stock_symbol('_ZN13MessageRouter32populateServiceDiscoveryResponseEP24ServiceDiscoveryResponse')
        video = self.stock_symbol('_ZN9VideoSink16addDiscoveryInfoEP24ServiceDiscoveryResponse')
        inputs = self.stock_symbol('_ZN11InputSource16addDiscoveryInfoEP24ServiceDiscoveryResponse')
        # These stock JUMP_SLOT / vtable entries need relocation on this ARM fixture.
        m.put(STOCK + 0x1b8d64, self.external(lambda: 0))
        m.put(self.video_vtable + 7 * 4, video)
        m.put(self.input_vtable + 7 * 4, inputs)
        self.run(populate, ROUTER, response)
        check([m.words(obj + 0x58, 1)[0] for obj in service] == [1, 14, 15] and
              m.words(response + 0x28, 1)[0] == 3, 'Stock descriptors not emitted in channel order')
        check(m.words(primary_config + 0x24, 2) == (3, 1) and
              m.words(aux_config + 0x24, 2) == (resolution, 2), 'Primary or aux geometry was changed')
        check(dict(self.merged) == {obj: bytes.fromhex(wire) for obj, wire in (
            (primary_media, '30003800'), (aux_media, expected),
            (aux_input, '2801'), (aux_config, codec),
        )}, 'Display metadata did not merge into the expected real stock descriptor locations')

    def media(self):
        m = self.machine
        table = self.tables()[1]
        codec, data, start, stop = m.words(table + 9 * 4, 4)
        sample, buffer, shared = (OBJECT + offset for offset in (0x16c0, 0x16e0, 0x1700))
        m.uc.mem_write(sample, b'abcdFRAME')
        m.put(buffer, sample, 9, 1, 9)
        m.put(shared, 0, buffer)
        m.uc.mem_write(VIDEO + 4, b'\x01\x07')
        m.put(VIDEO + 0x18, 8)
        self.run(codec, VIDEO, sample, 4)
        self.run(data, VIDEO, 0, 0, 0, shared, 3)
        self.run(start, VIDEO, 8)
        self.run(data, VIDEO, 0, 0, 0, shared, 3)
        finish = self.elf.symbol('Java_ev_homeroutes_Video_aaConsumed')
        ticket, = self.tickets
        check(ticket and not self.acks, 'Released credit before consuming the frame')
        self.run(finish, OBJECT, 0x4001, ticket, 1)
        self.run(finish, OBJECT, 0x4001, ticket, 1)
        check(self.acks == [(VIDEO, 8, 1)], 'Completion must return exactly one credit')
        m.put(VIDEO + 0x18, 9)
        self.run(data, VIDEO, 0, 0, 0, shared, 3)
        self.run(stop, VIDEO, 8)
        m.put(VIDEO + 0x18, 8)
        self.run(data, VIDEO, 0, 0, 0, shared, 3)
        check(self.calls == [('aaConfig', b'abcd'), ('aaStarted', None),
                             ('aaFrame', b'FRAME'), ('aaStopped', None)],
              'Auxiliary callback order or IoBuffer payload was wrong')
        check(self.acks == [(VIDEO, 8, 1)], 'ACK was sent for an inactive or unrelated session')
        self.run(start, VIDEO, 8)
        self.accept_frame = False
        self.run(data, VIDEO, 0, 0, 0, shared, 3)
        check(self.acks == [(VIDEO, 8, 1)] * 2, 'Refusing a packet starved the stream')
        self.accept_frame = True
        self.run(data, VIDEO, 0, 0, 0, shared, 3)
        stale = self.tickets[-1]
        self.run(stop, VIDEO, 8)
        self.run(start, VIDEO, 8)
        self.run(data, VIDEO, 0, 0, 0, shared, 3)
        self.run(finish, OBJECT, 0x4001, stale, 1)
        check(len(self.acks) == 2, 'Stale completion credited a reused media session')
        self.run(finish, OBJECT, 0x4001, self.tickets[-1], 1)
        check(self.acks == [(VIDEO, 8, 1)] * 3, 'Restarted stream lost its credit')
        self.run(data, VIDEO, 0, 0, 0, shared, 3)
        raced = self.tickets[-1]
        self.run(data, VIDEO, 0, 0, 0, shared, 3)
        check(len(self.acks) == 3, 'Spare slot ACKed an unconsumed picture')
        self.run(finish, OBJECT, 0x4001, raced, 1)
        check(self.acks == [(VIDEO, 8, 1)] * 4, 'An arrival racing completion lost or doubled a credit')
        self.run(finish, OBJECT, 0x4001, self.tickets[-1], 1)
        for _ in range(8):
            self.run(data, VIDEO, 0, 0, 0, shared, 3)
        check(len(self.acks) == 5, 'Queued burst was credited before it was consumed')
        for ticket in self.tickets[-8:]:
            self.run(finish, OBJECT, 0x4001, ticket, 1)
            self.run(finish, OBJECT, 0x4001, ticket, 1)
        check(self.acks == [(VIDEO, 8, 1)] * 13, 'Queued burst lost or doubled a credit')

        focus = self.elf.symbol('Java_ev_homeroutes_Video_aaFocus')
        cycle = [(VIDEO, 2, 1), (VIDEO, 1, 1)]

        def request(ticket, resume=False):
            return self.run(focus, OBJECT, 0x4001, ticket, int(resume))

        def frame(idr=False, accepted=False):
            m.uc.mem_write(sample + 4, b'\0\0\0\1\x65' if idr else b'\0\0\0\1\x41')
            self.accept_frame = accepted
            before = len(self.tickets)
            self.run(data, VIDEO, 0, 0, 0, shared, 3)
            check(len(self.tickets) == before + 1, 'Active frame did not reach Java')
            return self.tickets[-1]

        unsolicited = frame()
        self.run(stop, VIDEO, 8)
        check(not request(unsolicited) and not self.focus, 'Unsolicited STOP started a recovery')
        self.run(start, VIDEO, 8)
        loss = frame()
        check(not request(stale) and not request(unsolicited), 'Stale loss changed current focus')
        # The first pause can be throttled while a replacement IDR decodes without output.
        blank = frame(idr=True, accepted=True)
        self.run(finish, OBJECT, 0x4001, blank, 0)
        check(not request(blank) and request(loss) and not request(loss),
              'Queued IDR without a latch cancelled the first pause or authorized its own ticket')
        pending = frame(accepted=True)
        self.run(stop, VIDEO, 7)
        check(self.focus == cycle[:1], 'Unrelated STOP resumed the display')
        self.run(stop, VIDEO, 8)
        check(self.focus == cycle, 'Matching STOP did not immediately resume the display')
        self.run(stop, VIDEO, 8)
        check(not request(loss, True) and self.focus == cycle, 'Duplicate STOP or timeout resumed twice')

        # No START: only the outstanding ticket may retry on this open channel.
        check(not request(unsolicited) and request(loss), 'Stopped stream lost retry ownership')
        check(request(loss, True), 'Missing STOP stranded the display')
        self.run(stop, VIDEO, 8)
        check(not request(loss, True) and self.focus == cycle * 2, 'Late STOP repeated timeout resume')
        m.put(VIDEO + 0x18, 9)
        self.run(start, VIDEO, 9)
        self.run(finish, OBJECT, 0x4001, pending, 1)
        delta = frame()
        frame()
        check(self.acks == [(VIDEO, 8, 1)] * 16 + [(VIDEO, 9, 1)] * 2, 'Restart credited the wrong session')
        check(not request(delta) and request(loss), 'Refused deltas replaced the original recovery')
        self.run(stop, VIDEO, 8)
        check(request(loss, True) and self.focus == cycle * 3, 'Old STOP consumed the new timeout')
        fresh = frame(idr=True, accepted=True)
        self.run(finish, OBJECT, 0x4001, fresh, 1)
        check(not request(loss) and not request(delta), 'Latched frame left an obsolete loss eligible')
        check(self.acks == [(VIDEO, 8, 1)] * 16 + [(VIDEO, 9, 1)] * 3, 'Fresh frame lost its new credit')

        delayed = frame()
        picture = frame(idr=True, accepted=True)
        self.run(finish, OBJECT, 0x4001, picture, 1)
        check(not request(delayed), 'A fresh latch before the first pause was ignored')

        frame()
        keyframe = frame(idr=True)
        check(request(keyframe), 'Earlier delta masked keyframe loss')
        queued = frame(idr=True, accepted=True)
        self.run(finish, OBJECT, 0x4001, queued, 0)
        check(request(keyframe, True) and request(keyframe), 'Queueing without a latch cancelled retry')
        picture = frame(accepted=True)
        second = frame()
        check(not request(second), 'New overrun reset the outstanding retry budget')
        self.run(finish, OBJECT, 0x4001, picture, 1)
        check(request(keyframe, True) and not request(keyframe), 'Latch cancelled resume or retained retry')
        check(request(second), 'Fallback erased a newer loss')
        self.run(finish, OBJECT, 0x4001, picture, 1)
        check(not request(keyframe, True) and request(second, True) and request(second),
              'Obsolete callback cancelled the new recovery')

        # Stock close invalidates focus even if this channel reopens on the same sink.
        close = m.words(table + 2 * 4, 1)[0]
        def stock_close():
            m.uc.mem_write(VIDEO + 4, b'\0')
            return 1
        m.put(self.video_vtable + 2 * 4, self.external(stock_close))
        self.run(close, VIDEO, 7)
        m.uc.mem_write(VIDEO + 4, b'\x01')
        self.run(start, VIDEO, 9)
        check(not request(second, True) and not request(second), 'Closed channel retained recovery')
        old = frame()
        check(request(old), 'Reopened channel could not recover')
        self.native[GAL_JAVA] = 0
        self.detach()
        check(not request(old, True) and not request(old), 'Detached sink retained recovery')

        # Reuse the fixture addresses so only ticket lifetime separates the two endpoints.
        self.native[GAL_JAVA] = ROUTER
        m.put(SLOT_VIDEO, 0, 0)
        m.uc.mem_write(VIDEO + 4, b'\0')
        check(self.attach(), 'Could not reconnect after detach')
        m.uc.mem_write(VIDEO + 4, b'\x01')
        self.run(start, VIDEO, 9)
        self.run(data, VIDEO, 0, 0, 0, shared, 9)  # malformed, no Java ticket
        check(not request(old) and not request(old, True), 'Old ticket acted on a new endpoint')
        closing = frame()
        check(closing != old and request(closing), 'Reconnect recycled an old ticket')
        pending = frame(idr=True, accepted=True)
        credits, transitions = len(self.acks), len(self.focus)
        self.run(self.elf.symbol('Java_ev_homeroutes_AaSession_nativeClosing'), OBJECT, 0x4001)
        self.run(finish, OBJECT, 0x4001, pending, 1)
        self.run(data, VIDEO, 0, 0, 0, shared, 3)
        self.run(stop, VIDEO, 9)
        check(not request(closing, True) and not request(closing) and
              len(self.acks) == credits and len(self.focus) == transitions, 'Late callback used the closing router')

    def slots(self):
        return self.machine.words(SLOT_VIDEO, 2)

    def tables(self):
        return tuple(self.machine.words(obj, 1)[0] for obj in (MAIN, VIDEO, INPUT))


def probe(image, stock):
    check(hashlib.sha256(stock).hexdigest() in REVIEWED, 'Not a reviewed EV6 receiver')
    for profile, expected in ((2, '10003001380240888004'), (3, '100030013801')):
        e = Endpoint(image, stock)
        check(e.attach(profile) == 1, 'Alternative display profile refused')
        e.discovery(expected)
    e = Endpoint(image, stock)
    check(e.attach(0) == 0 and e.attach(4) == 0 and not e.registrations, 'Invalid profile registered')
    e.machine.put(VIDEO + 0x1c, 4)
    check(e.attach() == 0 and not e.registrations, 'Admitted more credits than available buffers')
    for profile in (7, 15):
        e = Endpoint(image, stock)
        e.machine.put(OBJECT + 0x1650 + 0x24, 2, 2)
        check(e.attach(profile) == 1, 'HD cluster refused')
        e.controller_start()
        factory = bytes.fromhex('000100010004' if hashlib.sha256(stock).hexdigest().startswith('eff8c509') else '000100010006')
        check(e.requests == [(ROUTER, 0, factory)], 'Factory version request changed or suppressed')
        e.discovery('100030013801', 2)
    e = Endpoint(image, stock)
    for invalid in (9, 17, 19, 23, 31):
        check(not e.attach(invalid) and not e.registrations, 'Unsupported profile options registered')
    for failure in ('duplicate', 'unknown', 'active', 'second', None):
        e = Endpoint(image, stock, failure)
        slots, tables = e.slots(), e.tables()
        accepted = e.attach()
        if failure:
            check(not accepted and e.slots() == slots and e.tables() == tables,
                  f'{failure}: declined attach left a partial registration or stale vtable')
            expected = [VIDEO, INPUT] if failure == 'second' else []
            check(e.registrations == expected, f'{failure}: unexpected stock registration')
        else:
            check(accepted == 1 and e.slots() == (VIDEO, INPUT), 'Pair was not registered')
            check(e.tables()[0] == tables[0] and all(a != b for a, b in zip(e.tables()[1:], tables[1:])),
                  'Attach did not isolate vtable copies from the primary')
            e.discovery()
            wrapped = e.tables()
            check(e.attach() == 0 and e.slots() == (VIDEO, INPUT) and e.tables() == wrapped,
                  'Repeated attach replaced the live pair')
            e.media()
            e.detach()
            check(e.pending_exception and e.tables() == wrapped,
                  'Detach permitted release while stock still owned the router')
            e.pending_exception = False
            e.native[GAL_JAVA] = 0
            e.detach()
            check(not e.pending_exception and e.tables() == tables,
                  'Detach after stock shutdown did not restore the original vtables')


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('homeroute', type=Path)
    parser.add_argument('stock', type=Path, nargs='?', default=ROOT / '.local/aa-stock/ev6-260507/lib/libautoreceiver_infobank.so')
    args = parser.parse_args()
    probe(args.homeroute.read_bytes(), args.stock.read_bytes())
    print('EV6 auxiliary attach: atomic pair, rollback, and instance-only vtables')


if __name__ == '__main__':
    main()
