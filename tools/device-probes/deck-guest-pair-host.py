from pathlib import Path
import runpy,time,sys,re,xml.etree.ElementTree as X,os
m=runpy.run_path(str(Path(__file__).with_name("deck-settings-verify.py")))
device=m['device']
target=sys.argv[1] if len(sys.argv)>1 else 'TwoYi'
assert target in ('TwoYi','OtherGuest')
def click(*labels):
 assert m['visit'](*labels),labels
if not m['find'](m['nodes'](),'手机操作','Phone operations'):
 assert device("shell 'am start -W -n com.meixu6693.dshdeck.dev/com.meixu6693.dshdeck.ui.MainActivity >/dev/null && sleep 0.7 && input tap 95 205 && sleep 0.6 && input tap 200 2260'").returncode==0
click('手机操作','Phone operations')
click('两仪','TwoYi') if target=='TwoYi' else click('其他容器','Other container')
click('生成配对码','Generate pairing code')
rows=m['nodes']()
assert m['find'](rows,'复制配对码','Copy pairing code') is not None
p=device('shell run-as com.meixu6693.dshdeck.dev cat shared_prefs/deck-guest-pairing.xml')
prefs={x.get('name'):x.get('value',x.text) for x in X.fromstring(p.stdout)}
address=prefs[target+'.address']
port=prefs[target+'.port']
assert address=='127.0.0.1' and 1<=int(port)<=65535
print('Pairing generated and guest listener is on the phone loopback.',flush=True)
