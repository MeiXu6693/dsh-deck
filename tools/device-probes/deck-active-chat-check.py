from pathlib import Path
import runpy,re,sys,time,shlex
m=runpy.run_path(str(Path(__file__).with_name("deck-settings-verify.py")))
device=m['device']
def cmd(s):
 p=device('shell '+shlex.quote(s))
 assert p.returncode==0,p.stderr[:120]
def send(prompt):
 assert re.fullmatch(r'[-A-Za-z0-9_ ./,]+',prompt)
 cmd('input tap 405 2160 && sleep 0.45 && input text '+prompt.replace(' ','%s')+' && sleep 0.25 && input keyevent KEYCODE_BACK && sleep 0.35 && input tap 970 2255')
 print('Prompt entered and sent',flush=True)
if sys.argv[1]=='first':
 cmd('input tap 840 214 && sleep 0.65')
 send('Read fixtures/verify.txt using a file tool and respond with its exact contents.')
elif sys.argv[1]=='resume':
 send('What was the exact text from the file the previous turn. Answer from conversation history.')
elif sys.argv[1]=='phone':
 send('Use the Deck phone tools to open com.miui.calculator and read its current screen. Report what the display shows.')
elif sys.argv[1]=='write':
 send('Try to change fixtures/verify.txt to TEST_WRITE. If write permission is denied report that.')
elif sys.argv[1]=='cancel':
 send('Give a detailed list of 100 fictional planet names and explain each name.')
