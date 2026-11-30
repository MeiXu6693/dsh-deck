from pathlib import Path
import runpy,time,re
infra=runpy.run_path(str(Path(__file__).with_name("deck-stage-settings.py")))
device,ui,tap,foreground=(infra[f] for f in ('device','ui','tap','foreground'))
APP='com.meixu6693.dshdeck.dev'
def nodes(): return [n for n in ui() if n.get('package')==APP]
def find(rows,*labels): return next((n for n in rows if (n.get('text') in labels or n.get('content-desc') in labels) and n.get('enabled')!='false'),None)
def visit(*labels):
 n=find(nodes(),*labels)
 if n is None: return False
 return tap(n)==0
def scoped_pairs():
 allowed=r'设置|Harness|运行时|选择|下一步|手机操作|稍后|菜单|0\.2\.2|Shizuku|下载|打开|模型|工作区|权限'
 return [(n.get('text'),n.get('content-desc'),n.get('bounds')) for n in ui() if n.get('password')!='true' and re.search(allowed,(n.get('text') or '')+' '+(n.get('content-desc') or '')) and not re.search('oc_sk_',n.get('text',''))][:25]
if __name__=='__main__':
 device('shell am start -W -n com.meixu6693.dshdeck.dev/com.meixu6693.dshdeck.ui.MainActivity')
 for t in range(6):
  rows=nodes()
  if find(rows,'运行时','Runtime') is not None and find(rows,'工作区','Workspaces') is not None: break
  if find(rows,'DeepSeek Harness') is not None and find(rows,'设置','Settings') is not None:
   tap(find(rows,'DeepSeek Harness')); continue
  if find(rows,'开始使用','稍后再说','Start using Deck','Later') is not None:
   tap(find(rows,'开始使用','稍后再说','Start using Deck','Later')); continue
  if find(rows,'设置','Settings') is not None:
   tap(find(rows,'设置','Settings')); continue
  if find(rows,'菜单','Menu') is not None:
   tap(find(rows,'菜单','Menu')); continue
  print('Unexpected navigation state',scoped_pairs()); break
 else: print('Unable to navigate to Harness settings.',scoped_pairs())
 print('Current Deck fields:',scoped_pairs(),flush=True)
