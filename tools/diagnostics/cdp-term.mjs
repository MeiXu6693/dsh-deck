// Debug-only CDP driver for the Deck terminal panel.
// node cdp-term.mjs plan.json
// plan: { steps: [ {text} | {key:"Enter"|"Ctrl-C"|"Ctrl-D"} | {wait:ms} | {read:true} ] }
import { readFileSync } from 'node:fs'

const base = process.env.CDP_BASE || 'http://127.0.0.1:9222'
const plan = JSON.parse(readFileSync(process.argv[2], "utf8"))
const targets = await (await fetch(base + '/json/list')).json()
const page = targets.find(t => t.type === 'page')
if (!page) { console.log(JSON.stringify({ error: 'no page target' })); process.exit(3) }
const ws = new WebSocket(page.webSocketDebuggerUrl)
const pending = new Map()
let nextId = 1
const call = (method, params = {}) => new Promise((resolve, reject) => {
  const id = nextId++
  pending.set(id, { resolve, reject })
  ws.send(JSON.stringify({ id, method, params }))
  setTimeout(() => { if (pending.has(id)) { pending.delete(id); reject(new Error('timeout ' + method)) } }, 30000)
})
await new Promise((resolve, reject) => { ws.onopen = resolve; ws.onerror = () => reject(new Error('ws error')) })
ws.onmessage = e => {
  const msg = JSON.parse(e.data)
  if (msg.id && pending.has(msg.id)) {
    const p = pending.get(msg.id); pending.delete(msg.id)
    if (msg.error) p.reject(new Error(JSON.stringify(msg.error))); else p.resolve(msg.result)
  }
}
const evalJs = async (expression) => {
  const r = await call('Runtime.evaluate', { expression, returnByValue: true, awaitPromise: true, userGesture: true })
  if (r.exceptionDetails) throw new Error(r.exceptionDetails.text + ' ' + (r.exceptionDetails.exception?.description || ''))
  return r.result?.value
}
const sleep = ms => new Promise(r => setTimeout(r, ms))
const KEYS = {
  Enter: { key: 'Enter', code: 'Enter', keyCode: 13, text: '\r' },
  'Ctrl-C': { key: 'c', code: 'KeyC', keyCode: 67, modifiers: 2 },
  'Ctrl-D': { key: 'd', code: 'KeyD', keyCode: 68, modifiers: 2 },
}
const reads = []
for (const step of plan.steps) {
  if (step.text) {
    await evalJs(`(() => { const t = document.querySelector('.xterm-helper-textarea'); if (t) t.focus(); return !!t })()`)
    await call('Input.insertText', { text: step.text })
  }
  if (step.key) {
    const k = KEYS[step.key]
    if (!k) throw new Error("unknown key " + step.key)
    const ev = { key: k.key, code: k.code, windowsVirtualKeyCode: k.keyCode, nativeVirtualKeyCode: k.keyCode, modifiers: k.modifiers || 0 }
    await call("Input.dispatchKeyEvent", { type: "keyDown", ...ev, text: k.text })
    await call("Input.dispatchKeyEvent", { type: "keyUp", ...ev })
  }
  if (step.wait) await sleep(step.wait)
  if (step.read) {
    reads.push(await evalJs(`(() => { const r = document.querySelector('.xterm-rows'); return r ? r.innerText.slice(-1200) : null })()`))
  }
}
console.log(JSON.stringify({ reads }))