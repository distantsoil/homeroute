# Copyright 2026 distantsoil
# SPDX-License-Identifier: AGPL-3.0-only
"""Compile and exercise the standalone launcher SDK preview."""
from pathlib import Path
import os
import subprocess
import tempfile
import unittest
import xml.etree.ElementTree as ET

from tests.test_lifecycle import ROOT, jdk_tool


SDK = ROOT / 'sdk'
PACKAGE = SDK / 'src/ev/homeroute/sdk'
MODEL = [PACKAGE / 'HomeRouteState.java', PACKAGE / 'MapSession.java']
VIEW = PACKAGE / 'HomeRouteView.java'
PRODUCER = SDK / 'simulator/src/ev/homeroute/sdk'


def compile_java(output, sources, classpath=None):
    command = [jdk_tool('javac'), '--release', '8', '-d', str(output)]
    if classpath is not None:
        command += ['-classpath', str(classpath)]
    subprocess.run([*command, *map(str, sources)], check=True, timeout=30)


def run_java(output, name):
    subprocess.run(
        [jdk_tool('java'), '-ea', '-classpath', str(output), f'ev.homeroute.sdk.{name}'],
        check=True, timeout=10,
    )


def android_jar():
    if os.environ.get('ANDROID_JAR'):
        return Path(os.environ['ANDROID_JAR'])
    sdk = os.environ.get('ANDROID_HOME') or os.environ.get('ANDROID_SDK_ROOT')
    if not sdk and os.environ.get('LOCALAPPDATA'):
        sdk = Path(os.environ['LOCALAPPDATA']) / 'Android/Sdk'
    if not sdk:
        raise RuntimeError('Set ANDROID_JAR or ANDROID_HOME to compile the Android preview')
    return Path(sdk) / 'platforms/android-30/android.jar'


class LauncherSdkTests(unittest.TestCase):
    def test_state_and_events(self):
        with tempfile.TemporaryDirectory(prefix='homeroute-sdk-state-') as work:
            output = Path(work)
            compile_java(output, [*MODEL, SDK / 'tests/MapSessionTest.java'])
            run_java(output, 'MapSessionTest')

    def test_view_lifecycle(self):
        with tempfile.TemporaryDirectory(prefix='homeroute-sdk-view-') as work:
            output = Path(work)
            fixtures = sorted((SDK / 'tests/android').rglob('*.java'))
            compile_java(output, [*MODEL, VIEW, PACKAGE / 'SimulatedMap.java',
                                  SDK / 'tests/RemoteDisplay.java', *fixtures,
                                  SDK / 'tests/HomeRouteViewTest.java'])
            run_java(output, 'HomeRouteViewTest')

    def test_simulator_boundary(self):
        android = '{http://schemas.android.com/apk/res/android}'
        producer = ET.parse(SDK / 'simulator/AndroidManifest.xml').getroot()
        demo = ET.parse(SDK / 'example/AndroidManifest.xml').getroot()
        self.assertNotEqual(producer.get('package'), demo.get('package'))
        permission = producer.find('permission')
        self.assertEqual(permission.get(android + 'protectionLevel'), 'signature')
        self.assertEqual(permission.get(android + 'name'), 'ev.homeroute.simulator.BIND')
        self.assertEqual(demo.find('uses-permission').get(android + 'name'), permission.get(android + 'name'))
        service, = producer.findall('application/service')
        self.assertEqual(service.get(android + 'permission'), permission.get(android + 'name'))
        self.assertEqual(service.get(android + 'name'), 'ev.homeroute.sdk.SimulatorService')
        self.assertEqual(service.get(android + 'exported'), 'true')
        self.assertFalse(producer.findall('uses-permission'))
        self.assertFalse(producer.findall('application/receiver'))

    def test_simulator_ownership(self):
        with tempfile.TemporaryDirectory(prefix='homeroute-sdk-owner-') as work:
            output = Path(work)
            compile_java(output, [PRODUCER / 'OutputLease.java', SDK / 'tests/LeaseTest.java'])
            run_java(output, 'LeaseTest')

    def test_android_sdk_and_example_compile_without_fixtures(self):
        android = android_jar()
        self.assertTrue(android.is_file(), f'Android platform jar not found: {android}')
        with tempfile.TemporaryDirectory(prefix='homeroute-sdk-android-') as work:
            example = SDK / 'example/src/ev/homeroute/sdk/example/MapPreviewActivity.java'
            compile_java(Path(work), [*sorted(PACKAGE.glob('*.java')), example,
                                     *sorted(PRODUCER.glob('*.java'))], classpath=android)
