# Copyright 2026 distantsoil
# SPDX-License-Identifier: AGPL-3.0-only
import hashlib
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).parents[1]
FILES = (
    "app/Launcher_WP3.apk", "app/Launcher_WP3.odex", "app/HKMC_DiPO.odex",
    "app/HKMC_GPM.apk", "app/HKMC_GPM.odex",
    "lib/libCarPlay.so", "lib/libCarPlayCore.so", "lib/libCarPlayUtils.so",
    "lib/libCarPlayAndroid.so", "lib/libautoreceiver_infobank.so",
)


class InventoryTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory(prefix="home routes '")
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        self.system = self.root / "system"
        self.bin = self.root / "bin"
        self.bin.mkdir()
        for name in FILES:
            path = self.system / name
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_bytes((name + " fixture\n").encode())
        self.program("print", '#!/bin/sh\nwhile [ "$1" = -r ] || [ "$1" = -- ]; do shift; done\nprintf "%s\\n" "$*"\n')
        self.program("md5", '#!/bin/sh\nexec md5sum "$@"\n')
        self.program("getprop", '''#!/bin/sh
case "$1" in
ro.build.product|ro.build.product2) echo test-firmware ;;
ro.build.version.release) echo 4.4.2 ;;
ro.sf.lcd_density) echo 240 ;;
*) echo "Unexpected private property query" >&2; exit 1 ;;
esac
''')
        self.shell = "C:/Program Files/Git/bin/bash.exe" if os.name == "nt" else shutil.which("bash")
        if not self.shell or not Path(self.shell).is_file():
            self.fail("Bash required for the host toolbox fixture")

    def program(self, name, text):
        path = self.bin / name
        path.write_bytes(text.encode())
        path.chmod(0o755)

    def shell_path(self, path):
        if os.name != "nt":
            return str(path)
        return subprocess.check_output([self.shell, "-c", 'cygpath -u "$1"', "--", str(path)], text=True).strip()

    def run_inventory(self):
        return subprocess.run([
            self.shell, "-c", 'export PATH="$1:$PATH"; shift; exec sh "$@"', "--",
            self.shell_path(self.bin), self.shell_path(ROOT / "tools/inspect.sh"),
            self.shell_path(self.system),
        ], capture_output=True, text=True, timeout=10)

    def test_hashes_inputs_without_changing_them(self):
        before = {name: (self.system / name).read_bytes() for name in FILES}
        result = self.run_inventory()
        self.assertEqual(result.returncode, 0, result.stderr)
        for name, content in before.items():
            self.assertIn(hashlib.md5(content).hexdigest(), result.stdout)
            self.assertEqual((self.system / name).read_bytes(), content)
        self.assertIn("Second-map support remains unverified", result.stdout)
        self.assertEqual(set(p.relative_to(self.system).as_posix()
                             for p in self.system.rglob("*") if p.is_file()), set(FILES))

    def test_missing_input_does_not_report_complete(self):
        (self.system / FILES[0]).unlink()
        result = self.run_inventory()
        self.assertEqual(result.returncode, 2)
        self.assertIn(FILES[0], result.stderr)
        self.assertNotIn("Inventory complete.", result.stdout)
        self.assertIn(hashlib.md5((self.system / FILES[-1]).read_bytes()).hexdigest(), result.stdout)

    def test_fingerprint_failure_is_visible(self):
        self.program("md5", '#!/bin/sh\nexit 1\n')
        result = self.run_inventory()
        self.assertEqual(result.returncode, 2)
        self.assertIn("fingerprint failed", result.stderr)
        self.assertNotIn("Inventory complete.", result.stdout)

    def test_unset_firmware_property_does_not_report_complete(self):
        self.program("getprop", '#!/bin/sh\n[ "$1" = ro.build.product2 ] || echo fixture\n')
        result = self.run_inventory()
        self.assertEqual(result.returncode, 2)
        self.assertIn("unavailable property: ro.build.product2", result.stderr)
        self.assertNotIn("Inventory complete.", result.stdout)

    def test_property_failure_is_visible(self):
        self.program("getprop", '#!/bin/sh\nexit 1\n')
        result = self.run_inventory()
        self.assertEqual(result.returncode, 2)
        self.assertIn("unavailable property", result.stderr)
        self.assertNotIn("Inventory complete.", result.stdout)


if __name__ == "__main__":
    unittest.main()
