from pathlib import Path
import runpy,time
m=runpy.run_path(str(Path(__file__).with_name("deck-settings-verify.py")))
visit=m['visit']
assert m['device']('shell input tap 682 735').returncode==0
assert visit('fixtures')
assert visit('verify.txt')
for _ in range(2):
 if m['find'](m['nodes'](),'DECK_WORKSPACE_OK') is not None: break
else: raise RuntimeError('File preview missing')
print('Workspace file opened from new sidebar; contents match.',flush=True)
assert m['device']("shell 'input keyevent KEYCODE_BACK && sleep 0.25 && input keyevent KEYCODE_BACK && sleep 0.25 && input keyevent KEYCODE_BACK'").returncode==0
