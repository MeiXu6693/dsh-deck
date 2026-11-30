from pathlib import Path
import runpy,json,re,xml.etree.ElementTree as E,shlex,subprocess,base64,select,time
s=runpy.run_path(str(Path(__file__).with_name("deck-stage-settings.py")))
device=s['device']
app=s['app']
def shell(cmd):
 p=device('shell '+shlex.quote('run-as '+app+' '+cmd))
 assert p.returncode==0,p.stderr[:120]
 return p.stdout.strip()
pj=json.loads(shell('cat files/projects/projects-v1.json'))
proj=next(t['id'] for t in pj['projects'] if t['name']=='Deck-ADB-Check')
assert re.fullmatch(r'[a-z0-9-]+',proj)
base=shell('pwd')
active=shell('cat no_backup/harness/active')
assert re.fullmatch(r'[a-f0-9]{64}',active)
apk=device('shell pm path '+app).stdout.strip().removeprefix('package:')
libs=apk.rsplit('/',1)[0]+'/lib/arm64'
root=base+'/files/sandbox'
fixture=root+'/work/p-'+proj
ids={e.get('name').split(':',1)[1]:e.text for e in E.fromstring(shell('cat shared_prefs/harness-sessions.xml')) if e.get('name','').startswith('session:')}
ident=next(i for i in ids.values() if re.fullmatch(r'[a-z0-9-]+',i) and i in shell('ls '+fixture+'/.dsh/sessions/--workspace--'))
profile=base+'/cache/deck-adb-probe.yml'
contents=open(str(Path(__file__).resolve().parents[2] / 'app/src/main/assets/harness/deck-acp.yml'),'rb').read()
shell("sh -c "+shlex.quote("printf %s "+base64.b64encode(contents).decode()+" | base64 -d >"+profile))
copy=base+'/cache/deck-session-reproduction'
shell('mkdir -p '+copy)
shell('cp -r '+fixture+'/.dsh '+copy+'/')
args=['env','-i','HOME=/root','LANG=C.UTF-8','PATH=/opt/deck-harness/bin:/usr/local/bin:/usr/bin:/bin','TMPDIR=/tmp','DSH_HOME=/workspace/.dsh','DSH_PERMISSION_MODE=read-only','OPENCODE_API_KEY=deck-adb-probe-no-network','PROOT_TMP_DIR='+base+'/cache/proot-tmp','PROOT_LOADER='+libs+'/libproot_loader.so',libs+'/libdeckrun.so','--timeout','45','--net','on','--',libs+'/libproot.so','--kill-on-exit','--link2symlink','-0','-r',root+'/rootfs','-b','/dev/null','-b','/dev/urandom','-b','/proc','-b','/sys','-b',copy+':/workspace','-b',base+'/no_backup/harness/'+active+':/opt/deck-harness','-b',profile+':/opt/deck-profile.yml','-w','/workspace','/opt/deck-harness/bin/node','/opt/deck-harness/node_modules/@deepseek-ai/dsh/lib/bin.js','--profile','acp','--patch','/opt/deck-profile.yml']
offset=args.index(libs+'/libdeckrun.so')

for emulate in (True,False):
 testargs=args[:args.index('/opt/deck-harness/bin/node')]
 if not emulate: testargs.remove('--link2symlink')
 testargs.extend(['/bin/sh','-c','set -e; cd /workspace; mkdir -p hardlink-check; cd hardlink-check; rm -f probe-stage probe-final; printf HEADER > probe-stage; ln probe-stage probe-final; rm probe-stage; if test -e probe-final; then echo survives; else echo vanished; fi; printf BODY >> probe-final; cat probe-final'])
 launch=' '.join(x.partition('=')[0]+'='+shlex.quote(x.partition('=')[2]) for x in testargs[2:offset])+' '+shlex.join(testargs[offset:])
 cmd=s['adb']+'shell -T '+shlex.quote('run-as '+app+' sh -c '+shlex.quote(launch))
 p=subprocess.run(s['ssh']+[cmd],capture_output=True,text=True,timeout=30)
 print('emulate:',emulate,'exit:',p.returncode,'data:',p.stdout.strip(),'diagnostic:',p.stderr.strip().splitlines()[-1][:180] if p.stderr else '',flush=True)
