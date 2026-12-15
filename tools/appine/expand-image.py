"""Build an Appine candidate from a pinned base image and offline APK inputs."""
import base64, hashlib, importlib.util, io, json, os, tarfile, gzip, sys
from pathlib import Path

def bridge(src):
    content=Path(src).read_bytes()
    assert "sha512-"+base64.b64encode(hashlib.sha512(content).digest()).decode()=="sha512-pub8gGzjEE1djftk1aRG1zmYZu/x86nZdqTc8AzAcw0gPcBIqcej+5A38PfRGyjBDRZpFkUgTW4JhDt8FUNPFw=="
    with tarfile.open(fileobj=io.BytesIO(content)) as src:
        for slug,v in (("", "0.5.0"),("node_modules/dsh-deck-touch/","0.2.5"),("node_modules/dsh-deck-phone/","0.2.0")):
            assert json.load(src.extractfile("package/"+slug+"package.json"))["version"]==v
        for t in src:
            assert t.name.startswith("package/") and t.isfile() and '..' not in t.name.split('/')
            yield t.name[8:],src.extractfile(t).read()

image, cache, node, bundle, output = map(Path,sys.argv[1:])
root=Path(__file__).resolve().parents[2]
spec=importlib.util.spec_from_file_location("alpine",root/"tools/sandbox/build-runtime.py")
a=importlib.util.module_from_spec(spec)
spec.loader.exec_module(a)
def sha(p):
    with p.open('rb') as f: return hashlib.file_digest(f,'sha256').hexdigest()
assert sha(image)=="6aa1def23df735470c6dcb85e47df1c2c4d85f5655b748fa09c09164a29fb7ba"
assert sha(node)=="8cca2e7a67e8e7d21ba7929638b18c5ad1c77a3229c1105b687dd1522b7c3fc6"
a.CACHE=str(cache)
alpine,pkgs=a.read_lock()
a.fetch=lambda url,path: sys.exit("Missing locked input "+url)
base,keys=a.minirootfs(alpine)
wanted=set("""python3 libexpat libbz2 libffi gdbm xz-libs mpdecimal libgcc libstdc++ libncursesw ncurses-terminfo-base libpanelw readline sqlite-libs ca-certificates brotli-libs c-ares nghttp2-libs zstd-libs py3-pillow freetype libpng libimagequant libjpeg-turbo lcms2 openjpeg tiff libwebp libsharpyuv libwebpdemux libwebpmux libxcb libxau libxdmcp libbsd libmd py3-pypdf curl libcurl libidn2 libunistring libpsl pcre2 unzip zip git jq oniguruma bash ripgrep coreutils coreutils-env coreutils-fmt coreutils-sha512sum acl-libs libattr utmps-libs skalibs-libs findutils grep github-cli git-init-template""".split())
tree=a.Tree()
with tarfile.open(fileobj=io.BytesIO(base)) as tf:
    for t in tf:
        data=tf.extractfile(t).read() if t.isreg() or t.islnk() else None
        if t.islnk():t.type=tarfile.REGTYPE;t.size=len(data);t.linkname=''
        if t.isdir() or t.issym() or t.isreg():tree.put(a.norm(t),data)
db=tree.entries['lib/apk/db/installed'][1].decode().rstrip()+'\n\n'
world=tree.entries['etc/apk/world'][1].decode().splitlines()
scripts=tree.entries['lib/apk/db/scripts.tar'][1]
triggers=tree.entries['lib/apk/db/triggers'][1].decode()
extra=[]
for p in pkgs:
    if p['name'] not in wanted:continue
    info,members=a.unpack_apk(alpine,p,keys)
    for t,data,_ in members:
        tree.put(a.norm(t),data,owner=p['name'])
    path=cache/(p['name']+'-'+p['version']+'.apk')
    db+=a.installed_entry(a.index_header(p,info,path.stat().st_size),members)
    for k,v in sorted(info['_scripts'].items()):
        extra.append((path.stem+'.'+p['checksum']+k,v))
    if info.get('triggers'):triggers+=p['checksum']+' '+' '.join(info['triggers'][0].split())+'\n'
    world.append(p['name'])
assert wanted.issubset(world)
packages=list(a.parse_index(db))
def name(d):return d.split("~")[0].split('=')[0].strip('<>')
provides={name(d) for p in packages for d in [p['P']]+p.get('p','').split()}
missing={d for p in packages for d in p.get('D','').split() if not d.startswith('!') and name(d) not in provides}
assert not missing,missing
buf=io.BytesIO()
with tarfile.open(fileobj=io.BytesIO(scripts)) as origin,tarfile.open(fileobj=buf,mode='w',format=tarfile.USTAR_FORMAT) as dest:
    for m in origin:dest.addfile(m,origin.extractfile(m))
    for n,b in extra:
        t=tarfile.TarInfo(n);t.size=len(b);t.mode=0o755;dest.addfile(t,io.BytesIO(b))
for n,b in [('lib/apk/db/installed',db.encode()),('etc/apk/world',('\n'.join(world)+'\n').encode()),('lib/apk/db/scripts.tar',buf.getvalue()),('lib/apk/db/triggers',triggers.encode())]:
    t=tree.entries[n][0];t.size=len(b);tree.put(t,b)
seen=set()
size=0
with output.open('xb') as f,gzip.GzipFile(fileobj=f,mode='wb',filename='',mtime=0,compresslevel=4) as gz,tarfile.open(fileobj=gz,mode='w|',format=tarfile.GNU_FORMAT) as out:
    def add(t,source=None):
        global size
        n=t.name.rstrip('/')
        if n in seen:return
        assert not n.startswith('/') and '..' not in n.split('/')
        t.name=n;t.mode &= 0o1777
        if t.islnk():
            ref=tree.entries[t.linkname.lstrip('./')]
            assert ref[1]!=None
            t.type=tarfile.REGTYPE;t.linkname='';source=io.BytesIO(ref[1]);t.size=len(ref[1])
        assert t.isfile() or t.isdir() or t.issym()
        out.addfile(a.norm(t,1700000000),source)
        if t.isfile():size+=t.size
        seen.add(n)
    for n in ['proc','sys','dev','tmp','run','root','etc/target','opt','opt/npm','workspace','opt/deck-dsh-home','opt/deck-config']:
        t=tarfile.TarInfo(n);t.type=tarfile.DIRTYPE;t.mode=0o1777 if n=='tmp' else 0o755;add(t)
    for t,b in tree.entries.values():add(t,io.BytesIO(b) if b is not None else None)
    # Only the portable npm CLI is copied from the pinned Node distribution.
    with tarfile.open(node,'r|xz') as src:
        prefix='node-v26.15.0-linux-x64/lib/node_modules/npm/'
        for t in src:
            if not t.name.startswith(prefix):continue
            assert not t.name.endswith('.node')
            s=src.extractfile(t) if t.isfile() else None
            t.name='opt/npm/'+t.name[len(prefix):];add(t,s)
    for name in ['npm','npx']:
        t=tarfile.TarInfo('usr/bin/'+name);t.type=tarfile.SYMTYPE;t.mode=0o777;t.linkname='/opt/npm/bin/'+name+'-cli.js';add(t)
    for rel,b in bridge(bundle):
        t=tarfile.TarInfo('opt/dsh/node_modules/dsh-deck-bridge/'+rel)
        t.size=len(b);t.mode=0o644;add(t,io.BytesIO(b))
    with tarfile.open(image,'r|gz') as src:
        for t in src:
            if t.name.startswith(('opt/dsh/','usr/share/licenses/')) or t.name in ('opt/dsh','usr/bin/node','usr/share/licenses'):
                add(t,src.extractfile(t) if t.isfile() else None)
for n in ['usr/bin/git','usr/bin/gh','usr/bin/python3','usr/bin/rg','usr/bin/node','usr/bin/timeout','opt/dsh/node_modules/@deepseek-ai/dsh/lib/bin.js','opt/npm/bin/npm-cli.js']:
    assert n in seen,n
metrics=dict(sha256=sha(output),bytes=output.stat().st_size,unpackedBytes=size,entries=len(seen))
print(json.dumps(metrics))
output.with_suffix('.json').write_text(json.dumps(metrics))
inventory=[dict(name=p['P'],version=p['V'],license=p.get('L',''),url=p.get('U',''),description=p.get('T','')) for p in packages]
output.with_suffix('.packages.json').write_text(json.dumps(sorted(inventory,key=lambda x:x['name']),indent=2))
