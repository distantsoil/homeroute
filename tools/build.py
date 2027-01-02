# Copyright 2026 distantsoil
# SPDX-License-Identifier: AGPL-3.0-only
"""Build HomeRoute for the reviewed receiver inputs. Does not install anything."""
from __future__ import annotations
import argparse
import configparser
import hashlib
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import zipfile
import native_patch

ROOT = Path(__file__).resolve().parents[1]
BUILD = ROOT / '.local/build'
PACKAGE = BUILD / 'package'
PACKAGE_TEXT = ('NEMESIS.data', 'bin/patch', 'bin/status.sh', 'scripts/pre.sh',
                'scripts/preun.sh', 'scripts/postun.sh', 'svc/fw.sh')


def run(*args):
    subprocess.run([str(a) for a in args], check=True, cwd=ROOT)


def inject(text, signature, anchor, addition):
    start = text.index('.method ' + signature)
    end = text.index('.end method', start)
    body = text[start:end]
    if body.count(anchor) != 1:
        raise ValueError('Hook anchor must be unique: ' + signature)
    return text[:start] + body.replace(anchor, anchor + '\n\n    ' + addition) + text[end:]


def patch_launcher(text):
    for style_type, style_arg in (('', ''), ('I', ', p3')):
        signature = f'(Landroid/content/Context;Landroid/util/AttributeSet;{style_type})V'
        text = inject(text, 'public constructor <init>' + signature,
                      f'invoke-direct {{p0, p1, p2{style_arg}}}, Landroid/view/TextureView;-><init>{signature}',
                      'invoke-static {p0}, Lev/homeroutes/HomeSurface;->install(Landroid/view/TextureView;)V')
    # Keep the factory click listener intact so Porter need not merge its model-specific code.
    if any(line.startswith('.method ') and line.endswith(' performClick()Z') for line in text.splitlines()):
        raise ValueError('Stock map already overrides performClick')
    return text.rstrip() + '''

.method public performClick()Z
    .locals 2

    invoke-static {}, Lcom/android/launcher3/utils/n;->dk()Z
    move-result v0
    invoke-static {}, Lcom/android/launcher3/utils/n;->dl()Z
    move-result v1

    invoke-static {p0, v0, v1}, Lev/homeroutes/HomeSurface;->openMaps(Landroid/view/View;ZZ)Z
    move-result v0
    if-nez v0, :done

    invoke-super {p0}, Landroid/view/TextureView;->performClick()Z
    move-result v0

    :done
    return v0
.end method
'''


def patch_gpm(receiver, service, start_receiver):
    start = receiver.index('.method public start()V')
    end = receiver.index('.end method', start)
    body = receiver[start:end]
    native_start = '    invoke-direct {p0, v0}, Lcom/google/android/projection/protocol/GalReceiver;->nativeStart(I)V'
    if body.count(native_start) != 2 or '    .registers 4\n' not in body:
        raise ValueError('Unsupported GPM startup layout')
    # Use the actual session mode, not the legacy nativeStart argument.
    attach = '''    iget v1, p0, Lcom/google/android/projection/protocol/GalReceiver;->mGpmStartMode:I
    invoke-static {p0, v1}, Lev/homeroutes/AaSession;->start(Ljava/lang/Object;I)V

'''
    receiver = receiver[:start] + body.replace(native_start, attach + native_start) + receiver[end:]
    receiver = inject(receiver, 'private versionResponseCallback(II)V', '    .registers 5',
        'invoke-static {p0, p1, p2}, Lev/homeroutes/AaSession;->version(Ljava/lang/Object;II)V')
    receiver = inject(receiver, 'public setVideoFocus(IIZ)V',
        'invoke-virtual {v0, p1, p2, p3}, Lcom/google/android/projection/protocol/VideoSink;->setVideoFocus(IIZ)V',
        'invoke-static {p0, p1}, Lev/homeroutes/AaSession;->primaryFocus(Ljava/lang/Object;I)V')
    # Stop issuing secondary credits before GPM tears down its Wi-Fi endpoint or USB transport.
    receiver = inject(receiver, 'private declared-synchronized doStop(Z)V', '\n    :cond_14',
        'invoke-static {p0}, Lev/homeroutes/AaSession;->closing(Ljava/lang/Object;)V')
    receiver = inject(receiver, 'private declared-synchronized doStop(Z)V',
        'invoke-direct {p0}, Lcom/google/android/projection/protocol/GalReceiver;->nativeShutdown()V',
        'invoke-static {p0}, Lev/homeroutes/AaSession;->stop(Ljava/lang/Object;)V')
    # Both transport branches join here, with p1 still holding the factory session mode.
    service = inject(service, 'public final initSession(I)V', '\n    :goto_c',
        'invoke-static {p0, p1}, Lev/homeroutes/AaSession;->warm(Landroid/content/Context;I)V')
    # Observe only the OEM results, after move-result and before the unchanged branch.
    cable = 'Lcom/google/android/projection/sink/d/d;->b(Landroid/content/Context;)Z'
    device = 'Lcom/google/android/projection/sink/d/d;->k(Ljava/lang/String;)Z'
    start_receiver = inject(start_receiver, 'public onReceive(Landroid/content/Context;Landroid/content/Intent;)V',
        f'invoke-virtual {{v0, p1}}, {cable}\n\n    move-result v0',
        'invoke-static {v0}, Lev/homeroutes/AaSession;->cable(Z)V')
    command = 'public final onStartCommand(Landroid/content/Intent;II)I'
    service = inject(service, command,
        'invoke-direct {p0, v2}, Lcom/google/android/projection/service/GalReceiverService;->isStartConnection(I)Z\n\n    move-result v0',
        'invoke-static {v2, v0}, Lev/homeroutes/AaSession;->admission(IZ)V')
    for args, result in (('v1, v0', 'v0'), ('v3, v1', 'v3')):
        service = inject(service, command, f'invoke-virtual {{{args}}}, {device}\n\n    move-result {result}',
            f'invoke-static {{{result}}}, Lev/homeroutes/AaSession;->device(Z)V')
    return receiver, service, start_receiver


def require_closed(app, selected):
    # D8 hosts a helper shared by several classes in one of them; an app missing that class fails Android's verifier.
    shipped = {path.stem for path in selected}
    for path in selected:
        missing = set(re.findall(r'Lev/homeroutes/([^;]+);', path.read_text(encoding='utf8'))) - shipped
        if missing:
            raise ValueError(f'{app}: {path.stem} needs {sorted(missing)}, which this app does not receive')


def stage_package(source, destination, legal_dir):
    if destination.exists():
        shutil.rmtree(destination)
    for name in PACKAGE_TEXT:
        data = (source/name).read_bytes()
        if b'\r' in data:
            raise ValueError(f'Package requires LF line endings: {name}')
        out = destination/name
        out.parent.mkdir(parents=True, exist_ok=True)
        out.write_bytes(data)
    shutil.copyfile(source/'icon.png', destination/'icon.png')
    files = destination/'files'
    (files/'porter').mkdir(parents=True)
    for name in ('LICENSE', 'NOTICE'):
        shutil.copyfile(legal_dir/name, files/f'HomeRoute-{name}.txt')
    shutil.copyfile(legal_dir/'sdk/LICENSE', files/'HomeRoute-Apache-2.0.txt')
    # Include build inputs, never the working tree, decoded firmware or local toolchains.
    with zipfile.ZipFile(files/'HomeRoute-source.zip', 'w', zipfile.ZIP_DEFLATED) as archive:
        for name in (*PACKAGE_TEXT, 'icon.png'):
            archive.write(source/name, 'package/'+name)
        for name in ('LICENSE', 'NOTICE', 'README.md', 'sdk/LICENSE', 'assets/homeroutes.svg',
                     'tools/build.py', 'tools/build_codec.py', 'tools/native_patch.py',
                     'tools/Pack.java', 'tools/porter.sha256', 'native/gates.S', 'native/apply.c',
                     'native/receiver.c', 'native/aa_receiver.c', 'native/codec/exports.map',
                     'native/codec/source.json', 'native/codec/NOTICE', 'native/codec/LLVM-NOTICE'):
            archive.write(legal_dir/name, name)
        for pattern in ('native/java/**/*.java', 'native/codec/*.cpp', 'native/codec/*.h'):
            for path in sorted(legal_dir.glob(pattern)):
                archive.write(path, path.relative_to(legal_dir))


def build_receivers(clang, lld, arm, receiver, receiver_b):
    linker=BUILD/'gates.ld'
    linker.write_text('SECTIONS { . = 0x30000; .gates : { *(.text.entry) *(.text*) *(.rodata*) } /DISCARD/ : { *(.ARM.exidx*) *(.ARM.attributes) *(.comment) *(.note*) } }\n')
    inputs=[]
    for suffix,pair in (('',receiver),('-b',receiver_b)):
        for kind,library in native_patch.LIBRARIES.items():
            name=kind+suffix
            obj=BUILD/f'{name}.o'; elf=BUILD/f'{name}.elf'
            defines=['-DCORE'] if kind=='core' else []
            if suffix: defines.append('-DFAMILY_B')
            run(clang,*arm,*defines,'-c',ROOT/'native/gates.S','-o',obj)
            run(lld,'-static','--no-dynamic-linker','-e','info_gate' if kind=='core' else 'bridge_gate','-T',linker,'-o',elf,obj)
            source=pair[kind]
            patched=native_patch.patch(source,kind,*native_patch.gate_image(elf))
            (BUILD/f'{Path(library).stem}{suffix}.so').write_bytes(patched)
            (PACKAGE/'files'/f'{name}.delta').write_bytes(native_patch.delta(source,patched))
            inputs.append(f'{name}|{native_patch.fingerprint(source)}|{native_patch.fingerprint(patched)}')
    (PACKAGE/'files/inputs').write_text('\n'.join(inputs)+'\n',encoding='ascii',newline='\n')


def main():
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--stock', type=Path, required=True, help='authorized decoded system directory')
    parser.add_argument('--receiver', type=Path, required=True, help='family A receiver libraries and installed app odex files')
    parser.add_argument('--receiver-b', type=Path, required=True, help='family B receiver libraries')
    parser.add_argument('--gpm-stock', type=Path, required=True, help='reviewed EV6 stock GPM APK/ODEX directory')
    parser.add_argument('--gpm-base-delta', type=Path, required=True, help='HKMC_GPM.delta from CarPlay/AA v1.0.27')
    parser.add_argument('--gpm-base-fp', type=Path, required=True, help='fp/HKMC_GPM.zip from CarPlay/AA v1.0.27')
    parser.add_argument('--ndk', type=Path, default=ROOT/'.local/toolchain/android-ndk-r21e/toolchains/llvm/prebuilt/windows-x86_64')
    parser.add_argument('--sdk', type=Path, default=os.environ.get('ANDROID_HOME'))
    parser.add_argument('--ffmpeg-archive', type=Path)
    parser.add_argument('--bak', type=Path)
    parser.add_argument('--nemesis', type=Path, default=ROOT.parent/'hmg_nemesis')
    args=parser.parse_args()
    receiver=native_patch.receiver_inputs(args.receiver)
    receiver_b=native_patch.receiver_inputs(args.receiver_b, family='b')
    reviewed_gpm = {
        'HKMC_GPM.odex': '754204b934b1eec0a40708900d713351133de71902b1b92b0917e3323495903d',
        'HKMC_GPM.apk': '747f648705878fb6141dd2376a12c77ad5286ca2c8a623a7ceede51bd888a4e4',
    }
    for name, expected in reviewed_gpm.items():
        with (args.gpm_stock/name).open('rb') as stream:
            if hashlib.file_digest(stream, 'sha256').hexdigest() != expected:
                raise ValueError('Unreviewed stock GPM input: ' + name)
    for path, expected in (
        (args.gpm_base_delta, 'f937eeffb96f9ca7524b22a6af255cd5da2636335d83ab9871693084012b2e40'),
        (args.gpm_base_fp, 'd2fc52ef8478be145b9bb5c2e67ed656f2869672404297631fbb9fddf9f20a82'),
    ):
        with path.open('rb') as stream:
            if hashlib.file_digest(stream, 'sha256').hexdigest() != expected:
                raise ValueError('Unreviewed CarPlay/AA 1.0.27 GPM input: ' + str(path))
    strip_dynamic=args.nemesis.parent.resolve()/'projection.carplay-aa/native/livepatch/strip_gnu_dynamic.py'
    temp=Path(os.environ['TEMP'])
    bak=args.bak or temp/'bak'
    BUILD.mkdir(parents=True,exist_ok=True)
    stage_package(ROOT/'package', PACKAGE, ROOT)
    clang=args.ndk/'bin/clang.exe'
    lld=args.ndk/'bin/ld.lld.exe'
    arm=['--target=armv7a-linux-androideabi19','-mthumb','-Os','-Wall','-Wextra','-Werror','-fno-stack-protector']
    link=['-Wl,--hash-style=sysv','-Wl,-z,max-page-size=4096','-Wl,--no-undefined']
    run(clang,*arm,'-shared','-fPIC','-fvisibility=hidden',*link,
        ROOT/'native/receiver.c','-o',PACKAGE/'files/libhomeroutes.so','-llog','-ldl')
    aa = PACKAGE/'files/libhomeroute_aa.so'
    run(clang,*arm,'-shared','-fPIC','-fvisibility=hidden',*link,
        ROOT/'native/aa_receiver.c','-o',aa,'-llog','-ldl')
    run(clang,*arm,'-fPIE','-pie',*link,ROOT/'native/apply.c','-o',PACKAGE/'bin/apply')
    run(sys.executable,ROOT/'tools/build_codec.py','--ndk',args.ndk,'--output',PACKAGE/'files/libhomeroutes_codec.so',
        '--strip-dynamic',strip_dynamic,
        *(['--ffmpeg-archive', args.ffmpeg_archive] if args.ffmpeg_archive else []))
    shutil.copyfile(BUILD/'codec/ffmpeg-source-and-relink.zip',
                    PACKAGE/'files/codec-notices/ffmpeg-source-and-relink.zip')
    run(sys.executable,strip_dynamic,PACKAGE/'files/libhomeroutes.so',PACKAGE/'bin/apply',aa)
    build_receivers(clang,lld,arm,receiver,receiver_b)
    android=args.sdk/'platforms/android-30/android.jar'
    classes=BUILD/'classes'; dex=BUILD/'dex'; smali=BUILD/'smali'
    for directory in (classes,dex,smali):
        if directory.exists(): shutil.rmtree(directory)
        directory.mkdir()
    sources=sorted((ROOT/'native/java').rglob('*.java'))
    run('javac','--release','8','-cp',android,'-d',classes,*sources)
    jar=BUILD/'homeroutes.jar'
    run('jar','cf',jar,'-C',classes,'.')
    r8=temp/'jdkdl/r8.jar'
    run('java','-cp',r8,'com.android.tools.r8.D8','--release','--min-api','17','--lib',android,'--output',dex,jar)
    run('java','-jar',bak/'baksmali.jar','d','-a','17','-o',smali,dex/'classes.dex')
    # Assemble these classes into a standalone lab harness jar too, without installing it.
    with zipfile.ZipFile(BUILD/'homeroutes-dex.jar','w',zipfile.ZIP_DEFLATED) as archive:
        archive.write(dex/'classes.dex','classes.dex')
    porter=BUILD/'porter'; porter.mkdir(exist_ok=True)
    dependencies=['dexlib2-2.5.2.jar','smali-2.5.2.jar','baksmali-2.5.2.jar',
                  'util-2.5.2.jar','antlr-runtime-3.5.2.jar','asm-9.1.jar','stringtemplate-3.2.1.jar']
    deps=os.pathsep.join(str(bak/'jars'/name) for name in dependencies)
    deps+=os.pathsep+os.pathsep.join(str(ROOT/'.local/toolchain/porter'/name) for name in
        ('guava-27.1-android.jar','failureaccess-1.0.1.jar'))
    run('javac','--release','8','-cp',deps,'-d',porter,
        *sorted((args.nemesis/'NEMESIS Source/porter/src').rglob('*.java')),ROOT/'tools/Pack.java')
    cp=str(porter)+os.pathsep+deps
    for app in ('Launcher_WP3','HKMC_DiPO','HKMC_GPM'):
        source_apps = args.gpm_stock if app == 'HKMC_GPM' else args.stock/'app'
        stock=BUILD/(app+'-stock'); edited=BUILD/(app+'-patched')
        if stock.exists(): shutil.rmtree(stock)
        run('java','-jar',bak/'baksmali.jar','x','-a','17','-d',args.stock/'framework',
            '-o',stock,source_apps/(app+'.odex'))
        if edited.exists(): shutil.rmtree(edited)
        shutil.copytree(stock,edited)
        if app=='Launcher_WP3':
            file=edited/'com/android/launcher3/view/customviews/MapTextureView.smali'
            file.write_text(patch_launcher(file.read_text()),encoding='utf8',newline='\n')
            selected=list((smali/'ev/homeroutes').glob('HomeSurface*.smali'))
        elif app == 'HKMC_GPM':
            projection = edited/'com/google/android/projection'
            gal = projection/'protocol/GalReceiver.smali'
            service = projection/'service/GalReceiverService.smali'
            start_receiver = projection/'service/StartReceiver.smali'
            receiver_text, service_text, start_text = patch_gpm(gal.read_text(), service.read_text(), start_receiver.read_text())
            start_receiver.write_text(start_text, encoding='utf8', newline='\n')
            gal.write_text(receiver_text, encoding='utf8', newline='\n')
            service.write_text(service_text, encoding='utf8', newline='\n')
            selected = list((smali/'ev/homeroutes').glob('*.smali'))
        else:
            file=edited/'com/daudio/app/dipo/telechips/CarPlayService.smali'
            text=file.read_text()
            text=inject(text,'public onCreate()V','invoke-super {p0}, Landroid/app/Service;->onCreate()V',
                'invoke-static {p0}, Lev/homeroutes/Bridge;->boot(Landroid/content/Context;)V')
            text=inject(text,'public onDestroy()V','const-string v1, "onDestroy()"',
                'invoke-static {}, Lev/homeroutes/Bridge;->ended()V')
            # Close every valid session before listener checks or asynchronous dispatch.
            text=inject(text,'public onSessionFinalized(I)V','\n    :cond_29',
                'invoke-static {}, Lev/homeroutes/Bridge;->ended()V')
            file.write_text(text,encoding='utf8',newline='\n')
            # AaSession is unused here, but D8 may host a helper Capture shares with it in an AaSession class.
            selected=[p for p in (smali/'ev/homeroutes').glob('*.smali') if not p.name.startswith('HomeSurface')]
        require_closed(app, selected)
        destination=edited/'ev/homeroutes'; destination.mkdir(parents=True,exist_ok=True)
        for path in selected: shutil.copy2(path,destination/path.name)
        apk = source_apps/(app+'.apk')
        run('java','-cp',cp,'porter.Pack',stock,edited,PACKAGE/'files/porter',app,apk)
        installed=BUILD/(app+'-installed')
        if installed.exists(): shutil.rmtree(installed)
        if app == 'HKMC_GPM':
            run('java','-cp',cp,'porter.Pack','replay',stock,args.gpm_base_delta.resolve(),
                args.gpm_base_fp.resolve(),installed)
        else:
            run('java','-jar',bak/'baksmali.jar','x','-a','17','-d',args.stock/'framework',
                '-o',installed,args.receiver/(app+'.odex'))
        run('java','-cp',cp,'porter.Pack',stock,edited,PACKAGE/'files/porter',app,apk,installed)
    for name in ('libhomeroutes.so','libhomeroute_aa.so','porter/delta/Launcher_WP3.delta',
                 'porter/delta/HKMC_DiPO.delta','porter/delta/HKMC_GPM.delta'):
        if b'HomeRoute by distantsoil, AGPL-3.0-only,' not in (PACKAGE/'files'/name).read_bytes():
            raise ValueError('Missing origin stamp: '+name)
    metadata=configparser.ConfigParser(interpolation=None)
    metadata.read(PACKAGE/'NEMESIS.data',encoding='utf-8')
    identity=metadata['nemesis']
    output=ROOT/'dist'/f'{identity["id"]}-{identity["package-version"]}.zip'
    output.parent.mkdir(exist_ok=True)
    candidate = BUILD/output.name
    run(sys.executable,args.nemesis/'NEMESIS Source/tools/make_nemesis_package.py',PACKAGE,'-o',candidate)
    # A long-lived build host can have an obsolete native_patch in sys.modules.
    run(sys.executable,ROOT/'tools/native_patch.py',candidate,args.receiver.resolve(),BUILD,args.receiver_b.resolve())
    candidate.replace(output)
    print('Built locally; NOT INSTALLED:',output)


if __name__=='__main__': main()
