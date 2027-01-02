# Copyright 2026 distantsoil
# SPDX-License-Identifier: AGPL-3.0-only
"""Build and stage the private ARMv7/API 19 FFmpeg decoder (no downloads)."""
from __future__ import annotations
import argparse
import hashlib
import json
import os
from pathlib import Path
import shlex
import shutil
import subprocess
import sys
import tarfile
import zipfile

ROOT = Path(__file__).resolve().parents[1]
SOURCE = ROOT / 'native/codec'
NDK = ROOT / '.local/toolchain/android-ndk-r21e/toolchains/llvm/prebuilt/windows-x86_64'
TARGET = '--target=armv7a-linux-androideabi19'
STRIP_DYNAMIC = ROOT.parent / 'projection.carplay-aa/native/livepatch/strip_gnu_dynamic.py'
MANIFEST = json.loads((SOURCE / 'source.json').read_text(encoding='utf8'))
FFMPEG = 'ffmpeg-' + MANIFEST['version']
ARCHIVE = ROOT / '.local' / (FFMPEG + '.tar.xz')
ARCHIVES = ('libavcodec/libavcodec.a', 'libavutil/libavutil.a')


def verify_archive(archive):
    with archive.open('rb') as stream:
        if hashlib.file_digest(stream, 'sha256').hexdigest() != MANIFEST['archive_sha256']:
            raise ValueError('FFmpeg source archive SHA-256 mismatch: ' + str(archive))


def msys_path(path):
    path = path.resolve().as_posix()
    return '/' + path[0].lower() + path[2:]


def build_ffmpeg(ndk, archive, bash, make, work):
    verify_archive(archive)
    source = work / FFMPEG
    build = work / 'arm-api19'
    for directory in (source, build):
        if directory.exists():
            shutil.rmtree(directory)
    with tarfile.open(archive, 'r:xz') as release:
        release.extractall(work, filter='data')
    build.mkdir()
    toolchain = ndk / 'bin'
    configure = [msys_path(source / 'configure'), '--target-os=android', '--arch=arm', '--cpu=armv7-a',
                 '--enable-cross-compile', '--cc=' + msys_path(toolchain / 'clang.exe'),
                 *['--' + tool + '=' + msys_path(toolchain / ('llvm-' + tool + '.exe'))
                   for tool in ('ar', 'nm', 'ranlib', 'strip')],
                 '--extra-cflags=' + TARGET + ' -ffunction-sections -fdata-sections',
                 '--extra-ldflags=' + TARGET + ' -Wl,--hash-style=sysv,-z,max-page-size=4096',
                 '--disable-everything', '--disable-autodetect', '--disable-network', '--disable-programs',
                 '--disable-doc', '--disable-avdevice', '--disable-avfilter', '--disable-avformat',
                 '--disable-postproc', '--disable-swscale', '--disable-swresample', '--disable-debug',
                 # Disable recovery tables as well as concealment; FFmpeg 6.1 otherwise consults
                 # those tables for single-threaded multi-slice pictures even with enable_er=0.
                 '--disable-error-resilience', '--disable-gpl', '--disable-nonfree',
                 '--enable-pic', '--enable-small', '--enable-static',
                 '--disable-shared', '--enable-neon', '--enable-decoder=h264', '--pkg-config=false']
    make = shlex.quote(msys_path(make)) if make else 'make'
    shell = 'export PATH=/usr/bin:"$PATH"; ' + shlex.join(configure) + ' && ' + make
    run(bash, '--noprofile', '--norc', '-c', shell + ' -j8 ' + shlex.join(ARCHIVES), cwd=build)
    return source, build, configure


def run(*args, cwd=ROOT):
    subprocess.run([str(arg) for arg in args], cwd=cwd, check=True)


def build(ndk, output, archive, bash, make, strip_dynamic):
    work = ROOT / '.local/build/codec'
    work.mkdir(parents=True, exist_ok=True)
    output.parent.mkdir(parents=True, exist_ok=True)
    source, ffbuild, configure = build_ffmpeg(ndk, archive, bash, make, work)
    stage_decoder(ndk, output, archive, work, source, ffbuild, configure, strip_dynamic)


def stage_decoder(ndk, output, archive, work, source, ffbuild, configure, strip_dynamic):
    compiler = ndk / 'bin/clang++.exe'
    objects = []
    for cpp in sorted(SOURCE.glob('*.cpp')):
        obj = work / (cpp.stem + '.o')
        run(compiler, TARGET, '-std=c++11', '-mthumb', '-O2', '-fPIC', '-fno-exceptions', '-fno-rtti',
            '-nostdlib++', '-fvisibility=hidden', '-fstack-protector-strong', '-ffunction-sections',
            '-fdata-sections', '-idirafter', source, '-I', ffbuild, '-c', cpp, '-o', obj)
        objects.append(obj.name)
    name = 'libhomeroutes_codec.so'
    link = [TARGET, '-shared', '-nostdlib++',
            '-Wl,--no-undefined,--gc-sections,--exclude-libs,ALL,--hash-style=sysv,-z,max-page-size=4096',
            '-Wl,--version-script=exports.map', '-Wl,-soname,' + name, *objects,
            '-Wl,--start-group', *ARCHIVES, '-Wl,--end-group', '-o', name, '-landroid', '-llog', '-lm', '-ldl']
    shutil.copyfile(SOURCE / 'exports.map', work / 'exports.map')
    for relative in ARCHIVES:
        dest = work / relative
        dest.parent.mkdir(exist_ok=True)
        shutil.copyfile(ffbuild / relative, dest)
    run(compiler, *link, cwd=work)
    debug = work / 'libhomeroutes_codec-test.so'
    shutil.copyfile(work / name, debug)
    shutil.copyfile(debug, output)
    run(sys.executable, strip_dynamic, output)
    run(ndk / 'bin/llvm-strip.exe', '--strip-unneeded', output)
    notices = output.parent / 'codec-notices'
    notices.mkdir(exist_ok=True)
    for file in (SOURCE / 'NOTICE', SOURCE / 'LLVM-NOTICE', SOURCE / 'source.json', source / 'COPYING.LGPLv2.1'):
        shutil.copyfile(file, notices / file.name)
    # Static linking is for this private build. Ship corresponding source and relink objects alongside it.
    with zipfile.ZipFile(work / 'ffmpeg-source-and-relink.zip', 'w', zipfile.ZIP_DEFLATED) as bundle:
        bundle.write(archive, ARCHIVE.name, compress_type=zipfile.ZIP_STORED)
        for file in (*objects, 'exports.map'):
            bundle.write(work / file, file)
        for file in notices.iterdir():
            bundle.write(file, file.name)
        bundle.write(strip_dynamic, 'strip_gnu_dynamic.py')
        bundle.writestr('configure.txt', shlex.join([FFMPEG + '/configure', *configure[1:]]) + '\n')
        bundle.writestr('link.rsp', '\n'.join(link) + '\n')
        bundle.writestr('RELINK.txt', 'Extract and configure the included FFmpeg source with configure.txt;\n'
                        'adjust NDK tool paths. Build libavcodec/libavcodec.a and libavutil/libavutil.a\n'
                        'with make and put them at those paths alongside the prebuilt .o files.\n'
                        'Run Android NDK r21e clang++ @link.rsp, then python strip_gnu_dynamic.py\n'
                        'libhomeroutes_codec.so, then llvm-strip --strip-unneeded libhomeroutes_codec.so.\n'
                        'You may modify the FFmpeg source and debug the relinked build.\n')
    print('Built source decoder:', output, output.stat().st_size, 'bytes', flush=True)


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--ndk', type=Path, default=NDK)
    parser.add_argument('--output', type=Path, required=True)
    parser.add_argument('--ffmpeg-archive', type=Path, default=ARCHIVE)
    parser.add_argument('--bash', type=Path, default=Path('C:/Program Files/Git/usr/bin/bash.exe'))
    parser.add_argument('--make', type=Path, default=os.environ.get('HOMEROUTE_MAKE'))
    parser.add_argument('--strip-dynamic', type=Path, default=STRIP_DYNAMIC)
    args = parser.parse_args()
    build(args.ndk, args.output, args.ffmpeg_archive, args.bash, args.make, args.strip_dynamic)
