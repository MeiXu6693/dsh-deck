from pathlib import Path
import runpy,re,time,sys
m=runpy.run_path(str(Path(__file__).with_name("deck-settings-verify.py")))
required=sys.argv[1]
atleast=int(sys.argv[2]) if len(sys.argv)>2 else 1
for attempt in range(12):
 rows=m['nodes']()
 if not rows: continue
 texts=[n.get('text','') for n in rows if n.get('password')!='true']
 descriptions=[n.get('content-desc','') for n in rows]
 if not any(x in descriptions for x in ('停止','Stop')):
  found=sum(t.count(required) for t in texts)
  if found>=atleast:
   print('Expected answer shown; occurrence count',found,flush=True)
   break
  if any('Harness rejected ACP' in t for t in texts):
   print('Harness ACP request failed',flush=True)
   sys.exit(2)
  if any(x in t for t in texts for x in ('仍未配置','无需 Root','Harness returned no answer','无法完成手机操作','当前版本尚未接通两仪来宾')):
   print('Task environment rejected the request',flush=True)
   sys.exit(3)
 time.sleep(1.5)
else:
 print('Expected answer did not become visible',flush=True)
 sys.exit(1)
