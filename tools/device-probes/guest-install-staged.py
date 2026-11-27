from pathlib import Path
import re,runpy,sys,time
s=runpy.run_path(str(Path(__file__).with_name("mika-stage-settings.py")))
package, expected = sys.argv[1:]
assert re.fullmatch(r'[0-9a-f]{64}', expected)
labels={'继续安装','安装','更新','继续更新','确认更新','仍然安装','允许此次安装'}
for _ in range(9):
    current=s['device']('shell pm path '+package).stdout.strip().removeprefix('package:')
    if current.startswith('/data/app/'):
        found=s['device']('shell sha256sum '+current).stdout.partition(' ')[0]
        if found==expected:
            print('Installed APK matches expected hash for '+package,flush=True)
            sys.exit(0)
    if s['call_active'](): sys.exit('Active call')
    nodes=s['ui']()
    buttons=[(n.get('text',''),n) for n in nodes if 'packageinstaller' in n.get('package','').lower() and n.get('enabled')=='true']
    item=next(((label,n) for label,n in buttons if label in labels),None)
    if item:
        print('Installer',item[0],flush=True)
        s['tap'](item[1])
    elif buttons:
        print('Installer available labels:', [label for label,n in buttons if label][:24],flush=True)
    time.sleep(1)
raise SystemExit('Could not verify installed APK')
