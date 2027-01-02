# Copyright 2026 distantsoil
# SPDX-License-Identifier: AGPL-3.0-only
"""Manual 1.2.2 candidate build from the pinned 1.2.1 installer, without OEM material.

Only for this Java-only change. This does not replace the full release build, stock
Porter replay, or native gate tests. Never use an unpacked or re-zipped input.
"""
import argparse
import configparser
import copy
import hashlib
import io
import os
from pathlib import Path
import shutil
import sys
import tempfile
import zipfile

from build import ROOT, require_closed, run

BASE = '08dcdded720da724e6bd82cb7b8bdbb2c51ae8faf98410229e7aa7e68ddb4223'
APPS = ('HKMC_DiPO', 'HKMC_GPM')
META = 'NEMESIS.data'


def check(condition, message):
    if not condition:
        raise ValueError(message)


def validate(archive):
    check(len(archive.infolist()) == len(set(archive.namelist())) == 36, 'Unexpected installer contents')
    check(archive.testzip() is None, 'Corrupt installer')
    for name in archive.namelist():
        if name.endswith('.zip'):
            with zipfile.ZipFile(io.BytesIO(archive.read(name))) as nested:
                check(nested.testzip() is None, 'Corrupt nested archive ' + name)


def metadata(baseline):
    old = configparser.ConfigParser(interpolation=None)
    new = configparser.ConfigParser(interpolation=None)
    old.read_string(baseline.decode())
    data = (ROOT / 'package' / META).read_bytes()
    new.read_string(data.decode())
    check(b'\r' not in data and new['nemesis']['package-version'] == '1.2.2', 'Wrong version or EOL')
    # Pin the MapHost choice and its default. All existing settings must match 1.2.1.
    old['setting.5'] = {
        'key': 'ccnc-map', 'type': 'choice', 'default': 'on', 'choices': 'off:Off|on:Allow',
        'applies': 'connect', 'title': 'Share map with ccNC Home',
        'summary': "ccNC Home can display your phone's location and route on its Map card. Reconnect after changing.",
    }
    for key in ('package-version', 'changelog'):
        old['nemesis'][key] = new['nemesis'][key]
    check(old == new, 'Changed installation contract')
    return data


def compile_classes(work, android, tools, jars, porter):
    classes, dex = work / 'classes', work / 'dex'
    classes.mkdir()
    dex.mkdir()
    run('javac', '--release', '8', '-cp', android, '-d', classes,
        *sorted((ROOT / 'native/java').rglob('*.java')))
    run('jar', 'cf', work / 'classes.jar', '-C', classes, '.')
    run('java', '-cp', tools / 'lib/d8.jar', 'com.android.tools.r8.D8', '--release',
        '--min-api', '17', '--lib', android, '--output', dex, work / 'classes.jar')
    run('java', '-cp', jars / '*', 'org.jf.baksmali.Main', 'd', '-j', '2', '-a', '17',
        '-o', work / 'smali', dex / 'classes.dex')
    run('javac', '--release', '8', '-cp', jars / '*', '-d', work / 'porter',
        *sorted((porter / 'src').rglob('*.java')), ROOT / 'tools/Refresh.java')


def rebuild(args, work):
    raw = args.base.read_bytes()
    check(hashlib.sha256(raw).hexdigest() == BASE, 'Not the verified HomeRoute 1.2.1 installer')
    # Refuse to freeze modified native or OEM integration code into an apparent update.
    run('git', 'diff', '--exit-code', '--quiet', 'v1.2.1', '--', 'native', ':!native/java')
    run('git', 'diff', '--exit-code', '--quiet', 'v1.2.1', '--',
        'native/java/ev/homeroutes/HomeSurface.java', 'tools/build.py', 'tools/Pack.java',
        'tools/build_codec.py', 'tools/native_patch.py', 'LICENSE', 'NOTICE')
    pack = work / 'package'
    core = ROOT.parent / 'hmg_nemesis/NEMESIS Source'
    with zipfile.ZipFile(io.BytesIO(raw)) as base:
        validate(base)
        base.extractall(pack)
        for path in (ROOT / 'package').rglob('*'):
            if path.is_file() and path.name != META and 'files' not in path.relative_to(ROOT/'package').parts:
                check(path.read_bytes() == base.read(path.relative_to(ROOT / 'package').as_posix()),
                      'Package file changed ' + path.name)
        (pack / META).write_bytes(metadata(base.read(META)))
        compile_classes(work, args.android, args.tools, args.jars, core / 'porter')
        changes = {META}
        for app in APPS:
            rel = 'files/porter/delta/' + app + '.delta'
            changes.add(rel)
            group = work / app
            selected = sorted((work / 'smali/ev/homeroutes').glob('*.smali'))
            if app == 'HKMC_DiPO':
                selected = [p for p in selected if not p.name.startswith('HomeSurface')]
            require_closed(app, selected)
            for path in selected:
                out = group / path.relative_to(work / 'smali')
                out.parent.mkdir(parents=True, exist_ok=True)
                shutil.copyfile(path, out)
            original = work / (app + '.base')
            original.write_bytes(base.read(rel))
            cp = os.pathsep.join(map(str, (work / 'porter', args.jars / '*')))
            run('java', '-XX:ActiveProcessorCount=2', '-cp', cp, 'porter.Refresh',
                original, group, pack / rel)
        staged = work / 'staged.zip'
        run(sys.executable, core / 'tools/make_nemesis_package.py', pack, '-o', staged)
        candidate = work / 'homeroute-1.2.2.zip'
        # Preserve 1.2.1 entry attributes, including those of the recovery and install scripts.
        with zipfile.ZipFile(staged) as z, zipfile.ZipFile(candidate, 'w') as dst:
            check(sorted(z.namelist()) == sorted(base.namelist()), 'Unexpected package manifest')
            for info in base.infolist():
                dst.writestr(copy.copy(info), z.read(info.filename))
        with zipfile.ZipFile(candidate) as result:
            validate(result)
            diff = {n for n in result.namelist() if result.read(n) != base.read(n)}
            check(diff == changes, 'Unexpected changed files ' + str(diff))
            for name in result.namelist():
                check(result.getinfo(name).external_attr == base.getinfo(name).external_attr, name)
    output = ROOT / 'dist' / candidate.name
    output.parent.mkdir(exist_ok=True)
    if output.exists() and output.read_bytes() != candidate.read_bytes():
        raise FileExistsError('Preserve existing candidate before rebuilding: ' + str(output))
    candidate.replace(output)
    print(hashlib.sha256(output.read_bytes()).hexdigest(), output)


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    for arg in ('base', 'android', 'tools', 'jars'):
        parser.add_argument('--' + arg, required=True, type=lambda x: Path(x).resolve())
    params = parser.parse_args()
    (ROOT / '.local').mkdir(exist_ok=True)
    with tempfile.TemporaryDirectory(dir=ROOT / '.local', prefix='candidate-') as directory:
        rebuild(params, Path(directory))
