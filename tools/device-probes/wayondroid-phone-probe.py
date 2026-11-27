from pathlib import Path
import base64,re,runpy,shlex,struct,sys
s=runpy.run_path(str(Path(__file__).with_name("mika-stage-settings.py")))
pkg='com.hexadecinull.vineos.debug'
home='/data/user/0/'+pkg

def shell(command, timeout=24):
    result=s['device']('shell '+shlex.quote(command),timeout)
    if result.returncode:
        raise RuntimeError((result.stdout + result.stderr)[-900:])
    return result.stdout.strip()

def ctl(*args,timeout=25):
    data=shell('pm path '+pkg)
    apk=data.removeprefix('package:')
    assert apk.startswith('/data/app/') and apk.endswith('/base.apk')
    binary=apk.removesuffix('/base.apk')+'/lib/arm64/libvine_helper.so'
    return shell(shlex.join(['run-as',pkg,binary,'--send',home+'/files/rootless.sock',*args]),timeout)

def instance():
    names=re.findall(r'(?m)^([a-zA-Z0-9_-]{1,80})=[a-zA-Z_]+\s*$',ctl('list'))
    if len(names)!=1: raise RuntimeError('Expected one temporary Wayondroid instance, got '+str(len(names)))
    return names[0]

def header():
    cmd="find files -name vinefb -type f | head -2"
    paths=shell(shlex.join(['run-as',pkg,'sh','-c',cmd])).splitlines()
    if len(paths)!=1: raise RuntimeError('Expected exactly one test framebuffer')
    p=paths[0]
    assert re.fullmatch(r'files/[a-zA-Z0-9_./-]+/vinefb',p)
    out=shell(shlex.join(['run-as',pkg,'sh','-c','head -c 64 '+shlex.quote(p)+' | base64']))
    fields=struct.unpack('<16I',base64.b64decode(out))
    assert fields[0]==0x31424656 and fields[1]==1
    return dict(path=p,width=fields[2],height=fields[3],seq=fields[8],frames=fields[9],gpu=fields[10],host_shown=fields[14])

if __name__=='__main__':
    if sys.argv[1:]==['header']: print(header())
    else: print(ctl(*sys.argv[1:]))
