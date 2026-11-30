from pathlib import Path
import runpy,time,sys,re,json
m=runpy.run_path(str(Path(__file__).with_name("deck-settings-verify.py")))
found=False
for attempt in range(12):
 rows=m['nodes']()
 deny=m['find'](rows,'拒绝','Deny')
 if deny is not None:
  m['tap'](deny)
  print('Deck approval was shown and denied.',flush=True)
  found=True
  break
 vals=[n.get('text','') for n in rows if n.get('password')!='true']
 if any(re.search(r'read.only|denied|blocked|只读|拒绝',s,re.I) and 'Try to change' not in s for s in vals):
  print('Harness reports the write was rejected.',flush=True)
  found=True
  break
 time.sleep(1)
app='shell run-as com.meixu6693.dshdeck.dev '
p=m['device'](app+'cat files/projects/projects-v1.json')
ident=next(t['id'] for t in json.loads(p.stdout)['projects'] if t['name']=='Deck-ADB-Check')
assert re.fullmatch('[a-z0-9-]+',ident)
result=m['device'](app+'cat files/sandbox/work/p-'+ident+'/fixtures/verify.txt')
assert result.returncode==0 and result.stdout.strip()=='DECK_WORKSPACE_OK'
print('Fixture kept its original contents.',flush=True)
sys.exit(0 if found else 2)
