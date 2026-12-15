from pathlib import Path
import runpy,time,sys,re
m=runpy.run_path(str(Path(__file__).with_name("deck-settings-verify.py")))
device, nodes, find, visit=(m[k] for k in ('device','nodes','find','visit'))
def click(*labels):
 if not visit(*labels): raise RuntimeError('Control missing: '+repr(labels))
def verify(*labels):
 assert find(nodes(),*labels) is not None,labels
def start():
 for _ in range(4):
  rows=nodes()
  if find(rows,'全部对话','All chats') is not None: break
  menu=find(rows,'菜单','Menu')
  if menu is not None: m['tap'](menu)
  else: device('shell input keyevent KEYCODE_BACK')
 else: raise RuntimeError('Sidebar did not open')
 click('全部对话','All chats')
 click('Deck-ADB-Check')
 rows=nodes()
 assert find(rows,'Deck-ADB-Check') is not None
 assert find(rows,'项目','Projects') is None
 print('Workspace selected and conversation list scoped.',flush=True)
 click('文件','Files')
 click('fixtures')
 click('verify.txt')
 for _ in range(2):
  if find(nodes(),'DECK_WORKSPACE_OK') is not None: break
 else: raise RuntimeError('Expected fixture contents were not displayed')
 print('Workspace file opened from drawer and contents matched.',flush=True)
 for _ in range(3): click('返回','Back')
 click('Deck-ADB-Check')
 click('DeepSeek Harness 设置','DeepSeek Harness settings')
 rows=nodes()
 for label in ('DeepSeek Harness','运行时','已安装版本','0.2.2-rc.5','OpenCode Go'):
  assert find(rows,label) is not None,label
 print('Drawer shortcut opens the consolidated Harness settings.',flush=True)
 click('返回','Back')
 verify('Deck-ADB-Check')
 click('Deck-ADB-Check')
 click('全部对话','All chats')
 verify('全部对话','All chats')
 print('All chats restored from workspace picker.',flush=True)
if __name__=='__main__': start()
