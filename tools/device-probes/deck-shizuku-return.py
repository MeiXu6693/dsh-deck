from pathlib import Path
import runpy,time,xml.etree.ElementTree as ET
m=runpy.run_path(str(Path(__file__).with_name("deck-settings-verify.py")))
device=m['device']
for labels in [('手机操作',),('原生 Android',),('Shizuku',)]:
 assert m['visit'](*labels),labels
for f,name,attr,expected in [('phone-target','two-yi','value','false'),('builtin_shell','transport',None,'Shizuku')]:
 d=device('shell run-as com.meixu6693.dshdeck.dev cat shared_prefs/'+f+'.xml')
 e=next(v for v in ET.fromstring(d.stdout) if v.get('name')==name)
 assert (e.get(attr) if attr else e.text)==expected
print('Native Android and explicit Shizuku confirmed in persisted settings.',flush=True)
assert device("shell 'input keyevent KEYCODE_BACK && sleep 0.5 && input keyevent KEYCODE_BACK && sleep 0.6'").returncode==0
