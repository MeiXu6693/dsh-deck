from pathlib import Path
import runpy, shlex, re, xml.etree.ElementTree as X
m=runpy.run_path(str(Path(__file__).with_name("mika-stage-settings.py")))
def device(cmd): return m['device'](cmd,timeout=20)
def package(cmd): return device('shell '+shlex.quote('run-as '+m['app']+' '+cmd)).stdout.strip()
xml=package('cat shared_prefs/mika-guest-pairing.xml')
prefs={row.get('name'):row.get('value',row.text) for row in X.fromstring(xml)}
port=int(prefs['TwoYi.port'])
assert 1<=port<=65535
base=package('pwd')
hash=package('cat no_backup/harness/active')
assert re.fullmatch('[a-f0-9]{64}',hash)
apk=device('shell pm path '+m['app']).stdout.strip().removeprefix('package:')
libs=apk.rsplit('/',1)[0]+'/lib/arm64'
root=base+'/files/sandbox'
node="""
const t=require('node:tls'), c=require('node:crypto');
let incoming=Buffer.alloc(0);
const socket=t.connect({host:'127.0.0.1',port:Number(process.argv[1]),rejectUnauthorized:false},()=>{
  console.log('TLS',socket.getProtocol(),!!socket.getPeerCertificate().fingerprint256);
  const b=Buffer.from(JSON.stringify({version:1,secret:'X'.repeat(43),instance:c.randomUUID(),generation:c.randomUUID()}));
  const header=Buffer.alloc(4);
  header.writeUInt32BE(b.length);
  socket.write(Buffer.concat([header,b]));
});
socket.setTimeout(8000,()=>socket.destroy(new Error('timeout')));
socket.on('data',data=>{
  incoming=Buffer.concat([incoming,data]);
  if(incoming.length>=4&&incoming.length-4>=incoming.readUInt32BE(0)) {
    console.log('Rejected wrong credential:', JSON.parse(incoming.subarray(4)).accepted===false);
    socket.end();
  }
});
socket.on('error',error=>console.error('TLS probe error:', error.code||error.message));
"""
env=['HOME=/root','LANG=C.UTF-8','PATH=/usr/bin:/bin','PROOT_TMP_DIR='+base+'/cache/proot-tmp','PROOT_LOADER='+libs+'/libproot_loader.so']
cmd=[libs+'/libmikarun.so','--timeout','14','--net','on','--',libs+'/libproot.so','--kill-on-exit','--link2symlink','-0','-r',root+'/rootfs','-b','/dev/null','-b','/dev/urandom','-b','/proc','-b','/sys','-w','/tmp','-b',base+'/no_backup/harness/'+hash+':/opt/mika-harness','/opt/mika-harness/bin/node','-e',node,str(port)]
launch=' '.join(s.partition('=')[0]+'='+shlex.quote(s.partition('=')[2]) for s in env)+' '+shlex.join(cmd)
ret=device('shell '+shlex.quote('run-as '+m['app']+' sh -c '+shlex.quote(launch)))
for t in (ret.stdout+ret.stderr).splitlines():
 if t.startswith(('TLS','Rejected','mikarun:', 'proot error:')): print(t[:225])
