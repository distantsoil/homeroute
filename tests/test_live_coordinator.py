"""Live source arbitration and private launcher protocol. No Android IPC or vehicle evidence."""
import os
from pathlib import Path
import subprocess
import tempfile
import unittest

from tests.test_lifecycle import ROOT, jdk_tool


class LiveCoordinatorTests(unittest.TestCase):
    def test_live_handoff(self):
        sdk = Path(os.environ.get('ANDROID_HOME') or os.environ.get('ANDROID_SDK_ROOT', ''))
        android = sdk / 'platforms/android-30/android.jar'
        self.assertTrue(android.is_file(), 'Set ANDROID_HOME to an SDK with platform 30')
        with tempfile.TemporaryDirectory(prefix='homeroute-live-') as directory:
            root = Path(directory)
            classes = root / 'production'
            host = root / 'host'
            classes.mkdir()
            host.mkdir()
            compiler = [jdk_tool('javac'), '--release', '8']
            sources = sorted((ROOT / 'native/java').rglob('*.java'))
            sources += sorted((ROOT / 'sdk/src').rglob('*.java'))
            subprocess.run(compiler + ['-cp', str(android), '-d', str(classes), *map(str, sources)],
                           check=True, timeout=30)
            fixtures = sorted((ROOT / 'tests/host').rglob('*.java'))
            fixtures = [p for p in fixtures if p.name not in ('Surface.java', 'Context.java')]
            fixtures += sorted((ROOT / 'tests/live').rglob('*.java'))
            fixtures += sorted((ROOT / 'sdk/tests/android/graphics').glob('*.java'))
            fixtures += [ROOT / 'sdk/tests/android/view/View.java', ROOT / 'sdk/tests/LiveClientTest.java',
                         ROOT / 'tests/LiveBootstrapTest.java', ROOT / 'tests/LiveAdmissionTest.java', ROOT / 'tests/LiveHandoffTest.java']
            cp = os.pathsep.join(map(str, (classes, android)))
            subprocess.run(compiler + ['-cp', cp, '-d', str(host), *map(str, fixtures),
                                       str(ROOT / 'tests/LiveCoordinatorTest.java')],
                           check=True, timeout=30)
            for name in ('LiveCoordinatorTest', 'LiveHandoffTest', 'LiveAdmissionTest'):
                subprocess.run([jdk_tool('java'), '-ea', '-cp', str(host) + os.pathsep + cp,
                                'ev.homeroutes.' + name], check=True, timeout=10)
            for source in ('cp', 'aa'):
                subprocess.run([jdk_tool('java'), '-ea', '-cp', str(host) + os.pathsep + cp,
                                'ev.homeroutes.LiveBootstrapTest', source], check=True, timeout=10)
