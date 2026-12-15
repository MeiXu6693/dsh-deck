from pathlib import Path
import runpy, re, xml.etree.ElementTree as E
m=runpy.run_path(str(Path(__file__).with_name("deck-stage-settings.py")))
p=m['device']('shell run-as com.meixu6693.dshdeck.dev cat shared_prefs/deck-guest-pairing.xml')
values={n.get('name'):n.get('value',n.text) for n in E.fromstring(p.stdout)}
port=int(values['TwoYi.port'])
adb=m['device']('forward tcp:0 tcp:'+str(port))
local=adb.stdout.strip()
assert re.fullmatch(r'[0-9]{1,5}',local)
try:
 optionss=['-tls1_3','-tls1_2']
 for options in optionss:
  p=m['run']('timeout 8 openssl s_client '+options+' -brief -connect 127.0.0.1:'+local+' </dev/null',timeout=11)
  print(options,p.returncode,' '.join((p.stdout+p.stderr).strip().splitlines()[-8:]),flush=True)
 p=m['device']("shell 'logcat -d -t 1500 | grep -Ei \"deck.*(SSL|handshake)|Conscrypt.*error\" | tail -8'")
 print('\n'.join(l[:250] for l in p.stdout.splitlines() if 'oc_sk_' not in l))
finally:
 m['device']('forward --remove tcp:'+local)
