from pathlib import Path
import runpy,subprocess,time
m=runpy.run_path(str(Path(__file__).with_name("deck-settings-verify.py")))
for attempt in range(8):
 rows=m['nodes']()
 if rows and m['find'](rows,'停止','Stop') is None: break
 time.sleep(1)
else: raise RuntimeError('Previous task is still running')
subprocess.run(['python3','/tmp/deck-active-chat-check.py','cancel'],check=True)
for i in range(6):
 n=m['find'](m['nodes'](),'停止','Stop')
 if n is not None:
  assert m['tap'](n)==0
  print('Tapped Stop during a running Harness turn.',flush=True)
  break
else: raise RuntimeError('Running turn did not expose Stop')
for i in range(8):
 rows=m['nodes']()
 if rows and any('已停止' in n.get('text','') or 'Stopped.' in n.get('text','') or '已取消' in n.get('text','') for n in rows):
  print('Deck displayed that the turn stopped.',flush=True)
  break
 time.sleep(.7)
else: raise RuntimeError('Deck did not confirm cancellation in chat')
