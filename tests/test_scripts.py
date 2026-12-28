import configparser
import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest

ROOT=Path(__file__).resolve().parents[1]


class ScriptTests(unittest.TestCase):

    def setUp(self):
        self.temp=tempfile.TemporaryDirectory(prefix='ehr scripts '); self.addCleanup(self.temp.cleanup)
        self.path=Path(self.temp.name); self.bin=self.path/'bin'; self.bin.mkdir()
        self.shell='C:/Program Files/Git/bin/bash.exe' if os.name=='nt' else '/bin/bash'
        self.program('print','#!/bin/sh\nwhile [ "$1" = -r ] || [ "$1" = -- ]; do shift; done\nprintf "%s\\n" "$*"\n')
        self.program('getprop','''#!/bin/sh
case "$1" in
ro.build.product2) echo "$PRODUCT";;
ro.build.version.sdk) echo "$SDK";;
ro.product.cpu.abi) echo "$ABI";;
sys.ehr.status) echo "$STATE";;
sys.ehr.codec) echo "$CODEC";;
sys.ehr.render) echo "$RENDER";;
sys.ehr.home) echo "$HOME_STAGE";;
sys.ehr.java) echo "$JAVA_STAGE";;
init.svc.iptrules) echo stopped;;
sys.boot_completed) echo "$BOOT";;
esac
''')
        self.program('sleep','#!/bin/sh\necho "sleep:$1"\n[ "$1" = 5 ] && exit 0\nexit 77\n')
        self.program('iptables','''#!/bin/sh
exec "$PYTHON" "$MODEL" 4 "$@"
''')
        self.program('ip6tables','''#!/bin/sh
exec "$PYTHON" "$MODEL" 6 "$@"
''')
        (self.path/'iptables.py').write_text('''import json,os,sys
from pathlib import Path
p=Path(os.environ['RULES']); state=json.loads(p.read_text()); version=sys.argv[1]; args=sys.argv[2:]
table=state[version]; op=args[0]
if args==['-S']:
 if os.environ.get("FAIL_LIST")==version: sys.exit(4)
 lines=["-P INPUT ACCEPT", *("-N "+name for name in sorted(table.keys()-{"INPUT"}))]
 sys.stdout.buffer.write(("\\n".join(lines)+"\\n").encode())
 sys.exit(0)
chain=args[1]; rule=args[2:]
if op=='-S': code=0 if chain in table else 1
elif op=='-C': code=0 if rule in table.get(chain,[]) else 1
elif op=='-N':
 code=1 if chain in table else 0
 if not code: table[chain]=[]
elif op=='-A':
 code=0 if chain in table else 1
 if not code: table[chain].append(rule)
elif op=='-I':
 code=0 if chain in table else 1
 if not code: table[chain].insert(int(rule[0])-1,rule[1:])
elif op=='-D':
 code=0 if rule in table.get(chain,[]) else 1
 if not code: table[chain].remove(rule)
elif op=='-F':
 code=0 if chain in table else 1
 if not code: table[chain]=[]
elif op=='-X':
 code=0 if chain in table and not table[chain] else 1
 if not code: del table[chain]
else: raise RuntimeError(args)
p.write_text(json.dumps(state)); sys.exit(code)
''')
        self.rules=self.path/'rules.json'
        self.base={v:{'INPUT':[['-j','OTHER']],'OTHER':[['-p','tcp','--dport','9999','-j','ACCEPT']]} for v in ('4','6')}
        self.rules.write_text(json.dumps(self.base))

    def program(self,name,source):
        path=self.bin/name; path.write_text(source,newline='\n'); path.chmod(0o755)

    def posix(self,path):
        if os.name!='nt': return str(path)
        return subprocess.check_output([self.shell,'-c','cygpath -u "$1"','--',str(path)],text=True).strip()

    def run_script(self,file,*args,**overrides):
        import sys
        environment=dict(os.environ,PRODUCT='CVEV.USA.S5W_M.V015.012.260507',SDK='19',ABI='armeabi-v7a',STATE='loaded',BOOT='1',
            PYTHON=self.posix(sys.executable),MODEL=self.posix(self.path/'iptables.py'),RULES=str(self.rules))
        environment.update(overrides)
        # A bounded single service iteration uses an EXIT trap when its sleep fixture exits.
        command='export PATH="$1:$PATH"; shift; sleep() { command sleep "$@" || exit "$?"; }; export -f sleep; bash "$@"'
        return subprocess.run([self.shell,'-c',command,'--',self.posix(self.bin),self.posix(ROOT/file),*args],
            text=True,capture_output=True,env=environment,cwd=self.path,timeout=10)

    def test_supported_firmware_and_refusals(self):
        for product in ('CVEV.USA.S5W_M.V015.012.260507','ECOKMC.USA.S5W_M.V015.012.260507',
                        'OTHER.EUR.S5W_M.V099.001.260903',''):
            with self.subTest(product=product):
                result=self.run_script('package/scripts/pre.sh',PRODUCT=product)
                self.assertEqual(result.returncode,0,result.stderr)
        for fields,code in (({'SDK':'21'},2),({'SDK':''},2),({'ABI':'x86'},3),({'ABI':''},3)):
            with self.subTest(fields=fields):
                self.assertEqual(self.run_script('package/scripts/pre.sh',**fields).returncode,code)

    def test_firewall_add_repeat_remove_preserves_other_packages(self):
        first=self.run_script('package/svc/fw.sh'); self.assertEqual(first.returncode,77,first.stderr)
        self.assertEqual(first.stdout.splitlines(), ['sleep:5', 'sleep:10'])
        state=json.loads(self.rules.read_text())
        for version,network in [('4','192.168.0.0/24'),('6','fe80::/10')]:
            self.assertEqual(state[version]['NEM_EHR'],[['-i','wlan0','-s',network,'-p','tcp','--dport','7136','-j','ACCEPT']])
            self.assertEqual(state[version]['OTHER'],self.base[version]['OTHER'])
        second=self.run_script('package/svc/fw.sh'); self.assertEqual(second.returncode,77,second.stderr)
        self.assertEqual(json.loads(self.rules.read_text()),state)
        removed=self.run_script('package/svc/fw.sh','down'); self.assertEqual(removed.returncode,0,removed.stderr)
        self.assertEqual(json.loads(self.rules.read_text()),self.base)
        self.assertEqual(self.run_script('package/svc/fw.sh','down').returncode,0)
        self.assertEqual(json.loads(self.rules.read_text()),self.base)

    def test_firewall_waits_for_boot_but_removal_does_not(self):
        pending=self.run_script('package/svc/fw.sh',BOOT='0')
        self.assertEqual(pending.stdout.splitlines(),['sleep:1'])
        self.assertEqual(json.loads(self.rules.read_text()),self.base)
        self.run_script('package/svc/fw.sh')
        self.assertEqual(self.run_script('package/svc/fw.sh','down',BOOT='0').returncode,0)
        self.assertEqual(json.loads(self.rules.read_text()),self.base)

    def test_firewall_teardown_does_not_report_success_when_rule_list_fails(self):
        self.run_script('package/svc/fw.sh')
        result=self.run_script('package/svc/fw.sh','down',FAIL_LIST='4')
        self.assertNotEqual(result.returncode,0)
        state=json.loads(self.rules.read_text())
        self.assertIn(['-j','NEM_EHR'],state['4']['INPUT'])
        self.assertEqual(state['6'],self.base['6'])
        self.assertEqual(self.run_script('package/svc/fw.sh','down').returncode,0)
        self.assertEqual(json.loads(self.rules.read_text()),self.base)

    def test_inactive_package_does_not_open_ports(self):
        self.assertEqual(self.run_script('package/svc/fw.sh',STATE='').returncode,77)
        self.assertEqual(json.loads(self.rules.read_text()),self.base)

    def property_fixture(self):
        properties=self.path/'properties.json'
        properties.write_text(json.dumps({'sys.ehr.status':'receiving','sys.ehr.java':'Renderer construction failed',
            'sys.ehr.codec':'post 0 1/1/1','sys.ehr.colors':'fmt=5 full=0 pri=1 trc=1 mat=1',
            'sys.ehr.order':'au=64','sys.ehr.capture':'1','sys.ehr.cap':'ready bytes=30 records=2',
            'sys.ehr.pattern':'1','sys.ehr.render':'swap-ok','sys.ehr.home':'visible','other':'keep'}))
        model=self.path/'properties.py'
        model.write_text('''import json,os,sys
from pathlib import Path
p=Path(os.environ["PROPERTIES"])
values=json.loads(p.read_text())
values[sys.argv[1]]=sys.argv[2]
p.write_text(json.dumps(values))
''')
        self.program('setprop','#!/bin/sh\nexec "$PYTHON" "$PROPMODEL" "$@"\n')
        return properties,model

    def test_uninstall_clears_only_own_runtime_properties(self):
        properties,model=self.property_fixture()
        result=self.run_script('package/scripts/postun.sh',PROPERTIES=str(properties),PROPMODEL=self.posix(model))
        self.assertEqual(result.returncode,0,result.stderr)
        self.assertEqual(json.loads(properties.read_text()),{'sys.ehr.status':'','sys.ehr.java':'',
            'sys.ehr.codec':'','sys.ehr.colors':'','sys.ehr.order':'','sys.ehr.capture':'','sys.ehr.cap':'','sys.ehr.pattern':'',
            'sys.ehr.render':'','sys.ehr.home':'','other':'keep'})

    def test_package_declares_map_content_setting(self):
        config=configparser.ConfigParser(interpolation=None)
        config.read(ROOT/'package/NEMESIS.data',encoding='utf-8')
        setting=config['setting.0']
        self.assertEqual(setting['key'],'map-content')
        self.assertEqual(setting['type'],'choice')
        self.assertEqual(setting['title'],'Map content')
        self.assertEqual(setting['choices'],'map:Map|card:Turn card|both:Map + turn card')
        self.assertEqual(setting['default'],'map')
        self.assertEqual(setting['applies'],'connect')
        self.assertFalse(config.has_option('nemesis','postinstall'))

    def test_status_does_not_claim_visible_map_from_received_bytes(self):
        result=self.run_script('package/bin/status.sh',STATE='receiving',CODEC='post 0 2/1/1',
            RENDER='swap-ok',HOME_STAGE='visible',JAVA_STAGE='')
        self.assertEqual(result.returncode,0,result.stderr)
        self.assertTrue(result.stdout.startswith('ok HomeRoute|'))
        self.assertIn('visual confirmation still required',result.stdout)
        self.assertIn('codec=post 0 2/1/1',result.stdout)
        self.assertIn('render=swap-ok',result.stdout)
        self.assertIn('home=visible',result.stdout)

    def test_status_failure_overrides_loaded_and_receiving_states(self):
        for state in ('loaded','receiving',''):
            with self.subTest(state=state):
                result=self.run_script('package/bin/status.sh',STATE=state,JAVA_STAGE='Home frame swap 0x300d failed')
                self.assertEqual(result.returncode,0,result.stderr)
                self.assertTrue(result.stdout.startswith('warn HomeRoute|'))
                self.assertIn('Home frame swap 0x300d failed',result.stdout)
        recovered=self.run_script('package/bin/status.sh',STATE='receiving',JAVA_STAGE='')
        self.assertTrue(recovered.stdout.startswith('ok HomeRoute|'))
        waiting=self.run_script('package/bin/status.sh',STATE='loaded',JAVA_STAGE='')
        self.assertIn('Loaded; waiting',waiting.stdout)
        unavailable=self.run_script('package/bin/status.sh',STATE='',JAVA_STAGE='')
        self.assertTrue(unavailable.stdout.startswith('warn HomeRoute|'))

    def patch_fixture(self,kind='core'):
        files=self.path/'files'; files.mkdir(exist_ok=True)
        before=f'{kind} original'.encode(); after=f'{kind} patched'.encode()
        source=self.path/f'{kind} input'; target=self.path/f'{kind} output'
        source.write_bytes(before); (files/f'{kind}.delta').write_bytes(after)
        (files/'inputs').write_text(''.join(
            f'{name}|{hashlib.md5(f"{name} original".encode()).hexdigest()}|'
            f'{hashlib.md5(f"{name} patched".encode()).hexdigest()}\n' for name in ('core','utils')),newline='\n')
        (self.path/'md5.py').write_text('''import hashlib,os,sys
from pathlib import Path
if os.environ.get("BAD_HASH") and Path(sys.argv[1]).name.endswith("output"): sys.exit(3)
digest=hashlib.md5(Path(sys.argv[1]).read_bytes()).hexdigest()
print(f"MD5 ({sys.argv[1]}) = {digest}" if os.environ.get("HASH_STYLE")=="bsd" else f"{digest}  {sys.argv[1]}")
''')
        # Native delta application has separate tests; this boundary double isolates the shell wrapper.
        (self.path/'apply.py').write_text('''import json,os,sys
from pathlib import Path
Path("apply-calls.json").write_text(json.dumps(sys.argv[1:]))
if os.environ.get("APPLY_FAIL"): sys.exit(1)
payload=Path(sys.argv[1]).read_bytes()
if os.environ.get("BAD_OUTPUT"): payload+=b"corrupt"
with Path(sys.argv[3]).open("xb") as output: output.write(payload)
''')
        self.program('md5','#!/bin/sh\nexec "$PYTHON" ./md5.py "$@"\n')
        self.program('apply','#!/bin/sh\nexec "$PYTHON" ./apply.py "$@"\n')
        return source,target,before,after

    def test_patch_wrapper_accepts_exact_inputs_and_both_hash_formats(self):
        for kind,style in (('core','bsd'),('utils','plain')):
            with self.subTest(kind=kind):
                source,target,before,after=self.patch_fixture(kind)
                result=self.run_script('package/bin/patch',kind,self.posix(source),self.posix(target),HASH_STYLE=style)
                self.assertEqual(result.returncode,0,result.stderr)
                self.assertEqual(source.read_bytes(),before)
                self.assertEqual(target.read_bytes(),after)

    def test_patch_wrapper_refuses_unknown_input_without_applying(self):
        for kind in ('core','utils'):
            with self.subTest(kind=kind):
                source,target,_,_=self.patch_fixture(kind)
                source.write_bytes(b'unknown build')
                result=self.run_script('package/bin/patch',kind,self.posix(source),self.posix(target))
                self.assertEqual(result.returncode,1)
                self.assertIn(f'unsupported CarPlay receiver ({kind}); install refused',result.stdout)
                self.assertIn('Software Version and CarPlay/AA package version',result.stdout)
                self.assertEqual(source.read_bytes(),b'unknown build')
                self.assertFalse(target.exists())
                self.assertFalse((self.path/'apply-calls.json').exists())

    def test_patch_wrapper_already_patched_returns_unchanged(self):
        source,target,_,after=self.patch_fixture()
        source.write_bytes(after)
        result=self.run_script('package/bin/patch','core',self.posix(source),self.posix(target))
        self.assertEqual(result.returncode,10,result.stderr)
        self.assertEqual(source.read_bytes(),after)
        self.assertFalse(target.exists())
        self.assertFalse((self.path/'apply-calls.json').exists())

    def test_patch_wrapper_rejects_wrong_output(self):
        for failure in ('BAD_OUTPUT','BAD_HASH'):
            with self.subTest(failure=failure):
                source,target,before,_=self.patch_fixture()
                result=self.run_script('package/bin/patch','core',self.posix(source),self.posix(target),**{failure:'1'})
                self.assertNotEqual(result.returncode,0)
                self.assertIn('output validation failed',result.stdout)
                self.assertEqual(source.read_bytes(),before)
                self.assertFalse(target.exists())

    def test_patch_wrapper_propagates_applier_failure(self):
        source,target,before,_=self.patch_fixture()
        result=self.run_script('package/bin/patch','core',self.posix(source),self.posix(target),APPLY_FAIL='1')
        self.assertNotEqual(result.returncode,0)
        self.assertEqual(source.read_bytes(),before)
        self.assertFalse(target.exists())

    def test_patch_wrapper_preserves_existing_destination(self):
        source,target,before,_=self.patch_fixture()
        target.write_bytes(b'keep')
        result=self.run_script('package/bin/patch','core',self.posix(source),self.posix(target))
        self.assertNotEqual(result.returncode,0)
        self.assertEqual(target.read_bytes(),b'keep')
        self.assertEqual(source.read_bytes(),before)

if __name__=='__main__': unittest.main()
