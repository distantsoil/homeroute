# Copyright 2026 distantsoil
# SPDX-License-Identifier: AGPL-3.0-only
"""Host-only Bridge/Video lifecycle checks: python tests/test_lifecycle.py.

Production compiles against the installed Android SDK, never the test doubles.
A fresh JVM per case holds the GL queue and skips hardware initialization.
This checks lifecycle visibility/resource ownership, not rendered pixels or a car.
"""
from pathlib import Path
import os
import shutil
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]


def jdk_tool(name):
    suffix = '.exe' if os.name == 'nt' else ''
    homes = [Path(os.environ['JAVA_HOME'])] if os.environ.get('JAVA_HOME') else []
    if os.name == 'nt':
        homes.extend(sorted((Path(os.environ.get('ProgramFiles', 'C:/Program Files')) /
                             'Eclipse Adoptium').glob('jdk-17*'), reverse=True))
    for home in homes:
        tool = home / 'bin' / (name + suffix)
        if tool.is_file():
            return str(tool)
    tool = shutil.which(name)
    if tool:
        return tool
    raise RuntimeError('An installed JDK is required; set JAVA_HOME (no installation is performed)')


class LifecycleTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        sdk = os.environ.get('ANDROID_HOME') or os.environ.get('ANDROID_SDK_ROOT')
        if not sdk:
            local = os.environ.get('LOCALAPPDATA')
            if not local:
                raise RuntimeError('Set ANDROID_HOME to the installed Android SDK')
            sdk = str(Path(local) / 'Android/Sdk')
        android = Path(sdk) / 'platforms/android-30/android.jar'
        if not android.is_file():
            raise RuntimeError(f'Installed Android 30 SDK jar not found: {android}')
        cls.java = jdk_tool('java')
        javac = jdk_tool('javac')
        temporary = tempfile.TemporaryDirectory(prefix='homeroutes-lifecycle-')
        cls.addClassCleanup(temporary.cleanup)
        work = Path(temporary.name)
        production, host = work / 'production', work / 'host'
        production.mkdir()
        host.mkdir()
        sources = sorted((ROOT / 'native/java').rglob('*.java'))
        subprocess.run([javac, '--release', '8', '-classpath', str(android),
                        '-d', str(production), *map(str, sources)], check=True, timeout=30, cwd=work)
        fixtures = sorted((ROOT / 'tests/host').rglob('*.java'))
        subprocess.run([javac, '--release', '8', '-classpath',
                        os.pathsep.join(map(str, (production, android))), '-d', str(host),
                        *map(str, fixtures), str(ROOT / 'tests/LifecycleTest.java')],
                       check=True, timeout=30, cwd=work)
        cls.classpath = os.pathsep.join(map(str, (host, production, android)))

    def run_case(self, case):
        subprocess.run([self.java, '-ea', '-classpath', self.classpath,
                        'ev.homeroutes.LifecycleTest', case], check=True, timeout=10)

    def test_old_owner_completion(self):
        self.run_case('owner')

    def test_resize_same_owner_new_surface(self):
        self.run_case('resize')

    def test_launcher_dies_during_resize(self):
        self.run_case('owner-dies-during-resize')

    def test_failed_callback_releases_target_before_death_without_resetting_decoder(self):
        self.run_case('callback')

    def test_end_and_native_stop_session_ownership(self):
        self.run_case('ending')

    def test_queued_packet_rejected_and_producer_released(self):
        self.run_case('packet')

    def test_closed_and_replaced_session_presentation(self):
        self.run_case('frames')

    def test_delayed_stop_cannot_release_new_decoder(self):
        self.run_case('stop')


if __name__ == '__main__':
    unittest.main()
