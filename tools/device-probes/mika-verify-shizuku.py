from pathlib import Path
import runpy,time
m=runpy.run_path(str(Path(__file__).with_name("mika-settings-verify.py")))
def click(*labels):
 assert m['visit'](*labels),labels
click('菜单','Menu')
click('设置','Settings')
click('手机操作')
click('原生 Android')
click('Shizuku')
rows=m['nodes']()
for n in rows:
 t=n.get('text','')
 if any(s in t for s in ('Shizuku','已连接','未连接','原生 Android','无线调试','权限')): print(t)
for i in range(2):
 if not m['visit']('返回','Back'): m['device']('shell input keyevent KEYCODE_BACK')
