# Copyright 2026 distantsoil
# SPDX-License-Identifier: AGPL-3.0-only
"""Off-car Android Auto router probe: python -m tests.aa_router_probe <stock receiver.so>.

Runs channel registration, discovery enumeration and codec callback selection
in the reviewed EV6 receiver. Native endpoint objects and outgoing calls are
fixtures; no device, phone or transport.
"""
import argparse
import hashlib
from pathlib import Path

from tests.test_gates import Elf, Machine, OBJECT, RETURN, UC_ARM_REG_PC, UC_HOOK_CODE

REVIEWED = {
    'eff8c509b0534950b5e7eeac9e4505e3ab92eb5e4cace27371c254281baa2840',  # stock EV6 260507
    'cdc8af8cd89a8caefc568122932cde930518226d51002d1d69664bae7584617a',  # + Turn-by-Turn 1.4.6, EV Routing 1.3.4
}


def check(ok, message):
    if not ok:
        raise AssertionError(message)


def probe(image):
    if hashlib.sha256(image).hexdigest() not in REVIEWED:
        raise ValueError('Expected a reviewed EV6 260507 Android Auto receiver')
    elf = Elf(image)
    register = elf.symbol('_ZN13MessageRouter15registerServiceEP20ProtocolEndpointBase')
    populate = elf.symbol('_ZN13MessageRouter32populateServiceDiscoveryResponseEP24ServiceDiscoveryResponse')
    machine = Machine(image)
    router, vtable, response = OBJECT + 0x100, OBJECT + 0x600, OBJECT + 0x700
    callback = RETURN + 0x100
    machine.put(vtable + 28, callback | 1)

    def endpoint(index, channel):
        address = OBJECT + 0x800 + 0x20 * index
        machine.put(address, vtable)
        machine.uc.mem_write(address + 12, bytes([channel]))
        return address

    main, aux, inputs, duplicate, reserved, wifi = (
        endpoint(i, channel) for i, channel in enumerate((1, 14, 15, 1, 255, 18)))

    def add(address, success):
        machine.set(0, router)
        machine.set(1, address)
        machine.set(14, RETURN | 1)
        machine.run(register, {RETURN})
        check(machine.get(0) == success, f'Unexpected registration result for endpoint {address:#x}')

    def discover(expected):
        observed = []

        def visit(uc, address, length, unused):
            if address == callback:
                check(machine.get(1) == response, 'Descriptor callback got the wrong response')
                observed.append(machine.get(0))
                machine.external_return(0)

        machine.set(0, router)
        machine.set(1, response)
        machine.set(14, RETURN | 1)
        hook = machine.uc.hook_add(UC_HOOK_CODE, visit, begin=callback, end=callback)
        try:
            machine.uc.emu_start(populate | 1, RETURN, count=4000)
        finally:
            machine.uc.hook_del(hook)
        check(machine.uc.reg_read(UC_ARM_REG_PC) == RETURN, 'Discovery did not return')
        check(observed == expected, 'Discovery omitted, replaced or reordered an endpoint')

    add(main, 1)
    discover([main])
    # GalReceiver creates WifiProjectionEndpoint on channel 0x12 before start().
    add(wifi, 1)
    discover([main, wifi])
    add(aux, 1)
    add(inputs, 1)
    add(duplicate, 0)
    add(reserved, 0)
    discover([main, aux, inputs, wifi])
    probe_codec_dispatch(machine, elf)


def probe_codec_dispatch(machine, elf):
    # This method branches to a sink-local renderer or callback using one GOT byte.
    codec = elf.symbol('_ZN9VideoSink17handleCodecConfigEPvj') & ~1
    renderer = elf.symbol('_ZN18ProjectionRenderer17handleCodecConfigEPhj') & ~1
    # Resolve the logging import, then fix up the branch's single data relocation.
    log_call = codec + 0x16
    flag = OBJECT + 0xc00
    got = (codec + 0x20 + machine.words(codec + 0x48, 1)[0]
           + machine.words(codec + 0x4c, 1)[0]) & 0xffffffff
    machine.put(got, flag)
    table, java_call = OBJECT + 0xc20, RETURN + 0x200
    packet = OBJECT + 0xfc0
    machine.put(table + 0x10, java_call | 1)

    def dispatch(flag_value, use_native):
        machine.uc.mem_write(flag, bytes([flag_value]))
        for offset in (0xd00, 0xe00):
            sink = OBJECT + offset
            native, java = sink + 0x50, sink + 0x60
            machine.put(sink + 0x30, native)
            machine.put(sink + 0x3c, java)
            machine.put(java, table)
            delivered = []
            machine.set(0, sink)
            machine.set(1, packet)
            machine.set(2, 12)
            machine.set(14, RETURN | 1)

            def skip_log(machine):
                machine.set(0, 0)
                machine.uc.reg_write(UC_ARM_REG_PC, (log_call + 4) | 1)

            def deliver(machine):
                delivered.append((machine.get(0), machine.get(1), machine.get(2)))
                machine.external_return(0)

            machine.run(codec, {RETURN}, {log_call: skip_log, renderer: deliver, java_call: deliver})
            check(delivered == [(native if use_native else java, packet, 12)],
                  'Codec config did not follow the shared dispatch mode')

    dispatch(0, False)
    dispatch(1, True)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('receiver', type=Path)
    args = parser.parse_args()
    probe(args.receiver.read_bytes())
    print('EV6 260507: primary-only and primary + auxiliary video/input discovery passed; duplicate and reserved channel rejected.')
    print('EV6 260507: both sink objects follow the same codec dispatch flag.')


if __name__ == '__main__':
    main()
