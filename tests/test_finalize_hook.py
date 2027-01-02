# Copyright 2026 distantsoil
# SPDX-License-Identifier: AGPL-3.0-only
import ast
import itertools
from pathlib import Path
import sys
import unittest

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / 'tools'))
from build import inject

SIGNATURE = 'public onSessionFinalized(I)V'
DIPO = 'Lcom/daudio/app/dipo/telechips/'
SERVICE = DIPO + 'CarPlayService;'
TRANSPORT = DIPO + 'CarPlayTransportType;'
ENDED = 'Lev/homeroutes/Bridge;->ended()V'
HOOK = 'invoke-static {}, ' + ENDED
# Explicit external enum fixtures from the stock CarPlayTransportType.<clinit>.
TRANSPORTS = {'Wired': 0, 'Wireless': 1, 'Unknown': 2}


def method(text):
    return text.split('.method ' + SIGNATURE, 1)[1].split('.end method', 1)[0]


def finalize(text, transport, nonblocking, listeners, handler=True, sent=True, restart=False):
    """Bounded execution of this one stock method, with explicit external-call fixtures."""
    lines = [line.strip() for line in method(text).splitlines()
             if line.strip() and not line.lstrip().startswith(('.', '#'))]
    labels = {line: index for index, line in enumerate(lines) if line.startswith(':')}
    supported = {'sget-object', 'iget-object', 'iget-boolean', 'new-instance',
                 'const-string', 'const/4', 'move', 'move-result', 'move-result-object',
                 'check-cast', 'iput', 'add-int/lit8', 'return-void', 'goto', 'goto/16',
                 'if-lt', 'if-le', 'if-ne', 'if-ge', 'if-eqz', 'if-nez',
                 'invoke-static', 'invoke-direct', 'invoke-virtual', 'invoke-interface'}
    for line in lines:
        if not line.startswith(':') and line.split()[0] not in supported:
            raise AssertionError('Unsupported instruction: ' + line)
    callbacks = None if listeners is None else {'items': listeners}
    service = {SERVICE + '->cbCarPlayServices:Ljava/util/ArrayList;': callbacks,
               SERVICE + '->nonBlockingMode:Z': nonblocking,
               SERVICE + '->restartBonjour:Z': restart,
               SERVICE + '->mCallbackHandler:' + DIPO + 'CarPlayService$CarPlayCallbackHandler;':
                   object() if handler else None}
    static = {TRANSPORT + '->' + name + ':' + TRANSPORT: value
              for name, value in TRANSPORTS.items()}
    static[SERVICE + '->log:' + DIPO + 'CarPlayLogger;'] = object()
    events = []

    def call(target, args):
        if target == ENDED:
            events.append(('ended',))
        elif target == TRANSPORT + '->getValue()I':
            return args[0]
        elif target == TRANSPORT + '->get(I)' + TRANSPORT:
            return args[0]
        elif target == 'Ljava/lang/StringBuilder;-><init>()V':
            pass
        elif target in {'Ljava/lang/StringBuilder;->append(' + kind + ')Ljava/lang/StringBuilder;'
                       for kind in ('I', 'Ljava/lang/String;', 'Ljava/lang/Object;')}:
            return args[0]
        elif target == 'Ljava/lang/StringBuilder;->toString()Ljava/lang/String;':
            return 'log message'
        elif target in {DIPO + 'CarPlayLogger;->' + level + '(Ljava/lang/String;)V'
                       for level in ('i', 'e')}:
            pass
        elif target == SERVICE + '->TccCarPlayNativeMethod_HideDisplay()I':
            events.append(('hide',))
            return 0
        elif target == SERVICE + '->restartBonjour()' + DIPO + 'CarPlayReturn;':
            events.append(('restart',))
            return object()
        elif target == 'Ljava/util/ArrayList;->size()I':
            return len(args[0]['items'])
        elif target == 'Ljava/util/ArrayList;->get(I)Ljava/lang/Object;':
            return args[0]['items'][args[1]]
        elif target == DIPO + 'ICarPlayServiceListener;->onSessionFinalized(' + TRANSPORT + ')V':
            events.append(('listener', *args))
        elif target == 'Landroid/os/Message;->obtain()Landroid/os/Message;':
            events.append(('obtain',))
            return {}
        elif target == 'Landroid/os/Handler;->sendMessage(Landroid/os/Message;)Z':
            events.append(('send', args[1]['Landroid/os/Message;->what:I'],
                           args[1]['Landroid/os/Message;->arg1:I']))
            return sent
        else:
            raise AssertionError('Missing call fixture: ' + target)

    registers = {'p0': service, 'p1': transport}
    result = None
    pc = 0
    for _ in range(1000):
        line = lines[pc]
        pc += 1
        if line.startswith(':'):
            continue
        op, _, operands = line.partition(' ')
        parts = operands.split(', ')
        if op == 'return-void':
            return events
        if op in ('goto', 'goto/16'):
            pc = labels[operands]
        elif op.startswith('if-'):
            left = registers[parts[0]]
            if op in ('if-eqz', 'if-nez'):
                zero = left is None or left == 0
                take = zero if op == 'if-eqz' else not zero
            else:
                right = registers[parts[1]]
                take = {'if-lt': lambda: left < right, 'if-le': lambda: left <= right,
                        'if-ne': lambda: left != right, 'if-ge': lambda: left >= right}[op]()
            if take:
                pc = labels[parts[-1]]
        elif op.startswith('invoke-'):
            args, target = operands.split('}, ')
            result = call(target, [registers[r] for r in args[1:].split(', ') if r])
        elif op == 'sget-object':
            registers[parts[0]] = static[parts[1]]
        elif op in ('iget-object', 'iget-boolean'):
            registers[parts[0]] = registers[parts[1]][parts[2]]
        elif op == 'iput':
            registers[parts[1]][parts[2]] = registers[parts[0]]
        elif op == 'new-instance':
            if parts[1] != 'Ljava/lang/StringBuilder;':
                raise AssertionError('Missing instance fixture: ' + parts[1])
            registers[parts[0]] = object()
        elif op == 'const-string':
            registers[parts[0]] = operands.split(', ', 1)[1]
        elif op == 'const/4':
            registers[parts[0]] = int(parts[1], 0)
        elif op == 'move':
            registers[parts[0]] = registers[parts[1]]
        elif op in ('move-result', 'move-result-object'):
            registers[parts[0]] = result
        elif op == 'add-int/lit8':
            registers[parts[0]] = registers[parts[1]] + int(parts[2], 0)
        elif op == 'check-cast':
            if parts[1] != DIPO + 'ICarPlayServiceListener;':
                raise AssertionError('Unknown cast: ' + parts[1])
        else:
            raise AssertionError('Unsupported instruction: ' + line)
    raise AssertionError('Finalization did not return within 1000 steps')


class FinalizeHookTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.stock = (ROOT / '.local/build/HKMC_DiPO-stock/com/daudio/app/dipo/telechips/'
                     'CarPlayService.smali').read_text()
        # Use the actual build recipe without running compilation or packaging.
        tree = ast.parse((ROOT / 'tools/build.py').read_text())
        calls = [node for node in ast.walk(tree) if isinstance(node, ast.Call)
                 and isinstance(node.func, ast.Name) and node.func.id == 'inject'
                 and len(node.args) == 4 and isinstance(node.args[1], ast.Constant)
                 and node.args[1].value == SIGNATURE]
        recipe, = calls
        cls.patched = inject(cls.stock, *(ast.literal_eval(arg) for arg in recipe.args[1:]))

    def test_valid_and_invalid_finalizations_preserve_stock_flow(self):
        # Stock onCreate enables nonBlockingMode; exercise that path and the blocking fallback.
        cases = itertools.product((-1, *TRANSPORTS.values(), 3), (False, True),
                                  (None, [], ['a'], ['a', None, 'b', 'c']),
                                  (False, True), (False, True), (False, True))
        for transport, nonblocking, listeners, handler, sent, restart in cases:
            args = transport, nonblocking, listeners, handler, sent, restart
            with self.subTest(args=args):
                original = finalize(self.stock, *args)
                actual = finalize(self.patched, *args)
                expected = ([('ended',)] if transport in TRANSPORTS.values() else []) + original
                self.assertEqual(actual, expected)
                if transport not in TRANSPORTS.values() or listeners is None:
                    self.assertEqual(original, [])
                elif nonblocking:
                    self.assertEqual(original, [('obtain',)] +
                                     ([('send', 4, transport)] if handler else []))
                else:
                    expected_stock = [('hide',)]
                    if transport == TRANSPORTS['Wireless'] and restart:
                        expected_stock.append(('restart',))
                    expected_stock += [('listener', item, transport) for item in listeners
                                       if item is not None]
                    self.assertEqual(original, expected_stock)

    def test_rejects_old_blocking_only_hook(self):
        mutant = inject(self.stock, SIGNATURE, ':cond_9c\n    const/4 v0, 0x0', HOOK)
        for listeners in (None, [], ['a', 'b']):
            with self.subTest(listeners=listeners):
                self.assertEqual(finalize(mutant, 0, True, listeners).count(('ended',)), 0)
                self.assertEqual(finalize(self.patched, 0, True, listeners).count(('ended',)), 1)

    def test_rejects_loop_body_hook(self):
        mutant = inject(self.stock, SIGNATURE, '\n    :goto_9e', HOOK)
        self.assertEqual(finalize(mutant, 0, False, ['a', 'b']).count(('ended',)), 3)
        self.assertEqual(finalize(self.patched, 0, False, ['a', 'b']).count(('ended',)), 1)

    def test_unknown_control_instruction_fails(self):
        for instruction in ('packed-switch v0, :cond_29', 'throw v0'):
            with self.subTest(instruction=instruction):
                mutant = inject(self.stock, SIGNATURE, '\n    :cond_29', instruction)
                with self.assertRaisesRegex(AssertionError, 'Unsupported instruction'):
                    finalize(mutant, 0, True, [])


if __name__ == '__main__':
    unittest.main()
