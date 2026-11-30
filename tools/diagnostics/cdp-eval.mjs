// Debug-only CDP eval helper: node cdp-eval.mjs <expr-file> [timeoutMs]
// Connects to CDP_BASE (default http://127.0.0.1:9222), finds the first page target,
// evaluates the file contents as an async expression, prints the JSON result.
import { readFileSync } from 'node:fs'

const base = process.env.CDP_BASE || 'http://127.0.0.1:9222'
const file = process.argv[2]
const timeoutMs = Number(process.argv[3] || 15000)
if (!file) { console.error('usage: node cdp-eval.mjs <expr-file> [timeoutMs]'); process.exit(2) }
const expr = readFileSync(file, 'utf8')

const targets = await (await fetch(base + "/json/list")).json()
const page = targets.find(t => t.type === 'page')
if (!page) { console.log(JSON.stringify({ error: 'no page target', targets })); process.exit(3) }

const ws = new WebSocket(page.webSocketDebuggerUrl)
const pending = new Map()
let nextId = 1
const call = (method, params = {}) => new Promise((resolve, reject) => {
  const id = nextId++
  pending.set(id, { resolve, reject })
  ws.send(JSON.stringify({ id, method, params }))
  setTimeout(() => { if (pending.has(id)) { pending.delete(id); reject(new Error('timeout ' + method)) } }, timeoutMs)
})
await new Promise((resolve, reject) => { ws.onopen = resolve; ws.onerror = () => reject(new Error('ws error')) })
ws.onmessage = event => {
  const msg = JSON.parse(event.data)
  if (msg.id && pending.has(msg.id)) {
    const p = pending.get(msg.id); pending.delete(msg.id)
    if (msg.error) p.reject(new Error(JSON.stringify(msg.error))); else p.resolve(msg.result)
  }
}
const result = await call('Runtime.evaluate', { expression: expr, returnByValue: true, awaitPromise: true, userGesture: true })
const out = {
  url: page.url,
  title: page.title,
  value: result.result && result.result.value,
  description: result.result && result.result.description,
  exception: result.exceptionDetails && (result.exceptionDetails.text + " " + (result.exceptionDetails.exception && result.exceptionDetails.exception.description || "")),
}
console.log(JSON.stringify(out, null, 1))
ws.close()
process.exit(0)