// Debug-only CDP driver: node cdp-send.mjs <prompt-file> [timeoutMs]
// Uses trusted input (Input.insertText) so the Lexical composer receives the text,
// then clicks the page's own send button and waits for the turn to settle.
import { readFileSync } from 'node:fs'

const base = process.env.CDP_BASE || 'http://127.0.0.1:9222'
const prompt = readFileSync(process.argv[2], 'utf8').trim()
const timeoutMs = Number(process.argv[3] || 180000)

const targets = await (await fetch(base + '/json/list')).json()
const page = targets.find(t => t.type === 'page')
if (!page) { console.log(JSON.stringify({ error: 'no page target', targets })); process.exit(3) }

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

await evalJs(`(() => { const ce = document.querySelector('[contenteditable="true"]'); if (!ce) return false; ce.focus(); return true })()`)
await call('Input.insertText', { text: prompt })
await sleep(600)
const typed = await evalJs(`document.querySelector('[contenteditable="true"]')?.innerText || ''`)
const clicked = await evalJs(`(() => {
  const b = document.querySelector('button[aria-label="发送消息"]')
  if (b && !b.disabled) { b.click(); return 'button' }
  const ce = document.querySelector('[contenteditable="true"]')
  if (!ce) return 'none'
  ce.dispatchEvent(new KeyboardEvent('keydown', { key: 'Enter', code: 'Enter', keyCode: 13, which: 13, bubbles: true }))
  return 'enter'
})()`)

const start = Date.now()
let last = '', stable = 0
while (Date.now() - start < timeoutMs) {
  await sleep(1000)
  const text = await evalJs('document.body.innerText')
  if (text === last) stable++; else { stable = 0; last = text }
  // A running turn keeps a stop control in the page; require it gone and text stable.
  const running = await evalJs(`!!document.querySelector('button[aria-label*="停止"],button[title*="停止"]')`)
  if (!running && stable >= 4 && Date.now() - start > 3000) break
}
const body = await evalJs('document.body.innerText')
console.log(JSON.stringify({ url: page.url, typed, clicked, elapsedMs: Date.now() - start, body: body.slice(0, 6000) }, null, 1))
ws.close()
process.exit(0)
