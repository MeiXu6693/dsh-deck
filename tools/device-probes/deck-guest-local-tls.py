from pathlib import Path
import hashlib, json, os, re, runpy, socket, ssl, struct, subprocess, uuid, xml.etree.ElementTree as E
m=runpy.run_path(str(Path(__file__).with_name("deck-stage-settings.py")))
r=m['device']('shell run-as com.meixu6693.dshdeck.dev cat shared_prefs/deck-guest-pairing.xml')
values={n.get('name'):n.get('value',n.text) for n in E.fromstring(r.stdout)}
port=int(values['TwoYi.port'])
assert 1 <= port <= 65535
client,remote=socket.socketpair()
client.settimeout(12)
cmd=m['adb'].replace('docker exec ','docker exec -i ',1)+"shell -T 'toybox nc -w 3 127.0.0.1 "+str(port)+"'"
p=subprocess.Popen(m['ssh']+[cmd],stdin=remote,stdout=remote,stderr=subprocess.PIPE)
remote.close()
try:
 context=ssl.SSLContext(ssl.PROTOCOL_TLS_CLIENT)
 context.check_hostname=False
 context.verify_mode=ssl.CERT_NONE
 with context.wrap_socket(client, server_hostname=None) as connection:
  cert=connection.getpeercert(binary_form=True)
  assert cert
  message=json.dumps(dict(version=1,secret='x'*43,instance=str(uuid.uuid4()),generation=str(uuid.uuid4()))).encode()
  connection.sendall(struct.pack('!I',len(message))+message)
  header=connection.recv(4)
  assert len(header)==4
  reply=json.loads(connection.recv(struct.unpack('!I',header)[0]))
  assert reply=={'accepted':False}
  print('Phone TLS works and rejected incorrect pairing profile.',flush=True)
finally:
 p.terminate()
 try: p.wait(timeout=5)
 except subprocess.TimeoutExpired: p.kill()
