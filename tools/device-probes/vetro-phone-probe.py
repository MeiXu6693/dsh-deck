import json
import os
from contextlib import closing
import sys
import urllib.request
from urllib.parse import urlsplit
extra_dependencies = os.environ.get('VETRO_PYTHON_DEPS')
if extra_dependencies:
    sys.path.insert(0, extra_dependencies)
import websocket

PORT = int(os.environ.get('VETRO_DEBUG_PORT', '38099'))

def connection(timeout=30):
    with urllib.request.urlopen(f'http://127.0.0.1:{PORT}/json/list', timeout=5) as r:
        targets = json.load(r)
    for t in targets:
        u = urlsplit(t.get('url', ''))
        if u.netloc == '1vcian.me' and u.path.startswith('/Vetro/app'):
            ws = t['webSocketDebuggerUrl'].replace('ws://localhost:', 'ws://127.0.0.1:')
            return websocket.create_connection(ws, timeout=timeout, suppress_origin=True)
    raise RuntimeError('Vetro tab unavailable')

def call(ws, method, **params):
    ws.send(json.dumps({'id': 14, 'method': method, 'params': params}))
    while True:
        obj = json.loads(ws.recv())
        if obj.get('id') == 14:
            if 'error' in obj:
                raise RuntimeError(obj['error'])
            return obj['result']

def evaluate(expr, timeout=30):
    with closing(connection(timeout)) as ws:
        r = call(ws,'Runtime.evaluate',expression=expr,awaitPromise=True,returnByValue=True)
        if 'exceptionDetails' in r:
            raise RuntimeError((r['result'].get('description') or r['exceptionDetails']['text'])[:650])
        return r['result'].get('value')

STATUS = """JSON.stringify({
    v:document.visibilityState,
    boot: window.vetroState?.boot, support:window.vetroState?.support, frames:window.vetroState?.perf?.frames,
    state:((s)=>s && ({home:s.home,adb:s.adb,last:s.phases?.at(-1),prebuilt:s.prebuilt}))(window.vetroAndroid?.state()),
    notes:['status','boot-info','prebuilt-text','progress-text'].map(id => document.getElementById(id)?.textContent?.slice(0,200)),
    canvas:[...document.querySelectorAll('canvas')].map(x=>[x.width,x.height]),
    assets:performance.getEntriesByType('resource').filter(e=>/snap|manifest|wasm/i.test(e.name)).map(e=>[new URL(e.name).pathname,Math.round(e.duration),e.transferSize]).slice(-8)
})"""

if __name__ == '__main__':
    print(evaluate(sys.argv[1] if len(sys.argv)>1 else STATUS))
