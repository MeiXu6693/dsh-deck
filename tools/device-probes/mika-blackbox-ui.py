from pathlib import Path
import runpy,re
m=runpy.run_path(str(Path(__file__).with_name("mika-stage-settings.py")))
prefix='top.niunaijun.blackbox'
def rows():
 return [x for x in m['ui']() if x.get('package','').startswith(prefix)]
def click(*labels):
 n=next((x for x in rows() if x.get('text') in labels or x.get('content-desc') in labels),None)
 assert n is not None,labels
 assert m['tap'](n)==0
def report(filter):
 for n in rows():
  text=n.get('text') or n.get('content-desc') or ''
  if filter.search(text) or (not text and n.get('clickable')=='true' and n.get('bounds') not in ('[0,0][1080,2400]',)):
   print(text[:110],n.get('resource-id'),n.get('bounds'))
if __name__=='__main__':
 click('LATER','稍后')
 report(re.compile('Black|add|Add|Mika|Install|安装|应用|Empty',re.I))
