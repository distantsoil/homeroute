# Copyright 2026 distantsoil
# SPDX-License-Identifier: AGPL-3.0-only
"""Exercise release admission in a disposable Git repository, without GitHub access."""
import os
from pathlib import Path
import subprocess
import tempfile
import unittest

SCRIPT = Path(__file__).resolve().parents[1] / 'tools/release.sh'


class ReleaseTests(unittest.TestCase):
    def setUp(self):
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.root = Path(directory.name)
        self.metadata = self.root / 'package/NEMESIS.data'
        self.metadata.parent.mkdir()
        self.metadata.write_bytes(b'[nemesis]\npackage-version=1.2.3\n')
        self.git('init', '-q')
        self.git('add', 'package')
        self.git('-c', 'user.name=Test', '-c', 'user.email=test@example.org',
                 'commit', '-qm', 'candidate')
        self.git('update-ref', 'refs/remotes/origin/stable', 'HEAD')
        self.git('tag', 'v1.2.3')

    def git(self, *args):
        subprocess.run(['git', *args], cwd=self.root, check=True)

    def admitted(self, event='push', ref='refs/tags/v1.2.3'):
        result = subprocess.run(['bash', SCRIPT, 'check'], cwd=self.root,
                                env=dict(os.environ, GITHUB_EVENT_NAME=event, GITHUB_REF=ref),
                                capture_output=True, text=True)
        return result.returncode == 0

    def test_manual_build_and_matching_tag(self):
        self.assertTrue(self.admitted('workflow_dispatch', 'refs/heads/test'))
        self.assertTrue(self.admitted())

    def test_wrong_version_or_event(self):
        for ref in ('refs/heads/v1.2.3', 'refs/tags/v1.2.5', 'refs/tags/v1.2.3-rc1'):
            self.assertFalse(self.admitted(ref=ref))
        self.assertFalse(self.admitted(event='pull_request'))
        self.metadata.write_text('[nemesis]\npackage-version=1.2.2\n')
        self.assertFalse(self.admitted())
        self.assertFalse(self.admitted('workflow_dispatch'))

    def test_unmerged_tag(self):
        self.git('-c', 'user.name=Test', '-c', 'user.email=test@example.org',
                 'commit', '--allow-empty', '-qm', 'unmerged')
        self.git('tag', '-f', 'v1.2.3')
        self.assertFalse(self.admitted())
