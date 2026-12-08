#!/usr/bin/env node
// deck-cdp: 通过 WebView DevTools 协议读页面 / 发消息，绕开合成点击。
// 用法: adb forward tcp:9222 localabstract:webview_devtools_remote_<pid> && node deck-cdp.js read
//       node deck-cdp.js send '<text>'
const http = require('http');
const [cmd, arg] = process.argv.slice(2);
const wait = (ms) => new Promise(r => setTimeout(r, ms));
const get = (p) => new Promise((res, rej) => http.get({ host: '127.0.0.1', port: 9222, path: p }, r => { let d = ''; r.on('data', c => d += c); r.on('end', () => res(d)); }).on('error', rej));
(async () => {
  const pages = JSON.parse(await get('/json'));
  const ws = new WebSocket(pages[0].webSocketDebuggerUrl);
  let id = 0; const pend = new Map();
  ws.onmessage = (e) => { const m = JSON.parse(e.data); if (m.id && pend.has(m.id)) { pend.get(m.id)(m); pend.delete(m.id); } };
  const call = (method, params = {}) => new Promise(r => { const i = ++id; pend.set(i, r); ws.send(JSON.stringify({ id: i, method, params })); });
  await new Promise(r => ws.onopen = r);
  if (cmd === 'send') {
    await call('Runtime.evaluate', { expression: "document.querySelector('textarea,[contenteditable=true]').focus()" });
    await call('Input.insertText', { text: arg || '' });
    await wait(400);
    const r = await call('Runtime.evaluate', { expression: "(()=>{const b=[...document.querySelectorAll('button')].find(x=>(x.getAttribute('aria-label')||'').includes('发送'));if(b){b.click();return 'sent'}return 'no-send-button'})()", returnByValue: true });
    console.log(r.result.result.value);
  } else if (cmd === 'eval') {
    const r = await call('Runtime.evaluate', { expression: arg || '1', returnByValue: true, awaitPromise: true });
    console.log(JSON.stringify(r.result.result.value ?? r.result.result.description ?? null));
  } else if (cmd === 'click') {
    const expr = "(()=>{const t=" + JSON.stringify(arg || '') + ";const els=[...document.querySelectorAll('button,[role=button],a,div')];const el=els.find(e=>(e.textContent||'').trim()===t)||els.find(e=>(e.textContent||'').includes(t));if(!el)return 'not-found';el.click();return 'clicked:'+t;})()";
    const r = await call('Runtime.evaluate', { expression: expr, returnByValue: true });
    console.log(r.result.result.value);
  } else {
    const r = await call('Runtime.evaluate', { expression: 'document.body.innerText.slice(-2500)', returnByValue: true });
    console.log(r.result.result.value);
  }
  ws.close();
})();