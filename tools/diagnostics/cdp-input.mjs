// Debug-only CDP input helper: node cdp-input.mjs "<text>" [--enter]
const base = process.env.CDP_BASE || 'http://127.0.0.1:9222'
const text = process.argv[2] ?? ""
const sendEnter = process.argv.includes('--enter')

const targets = await (await fetch(base + "/json/list")).json()
const page = targets.find(t => t.type === 'page')
if (!page) { console.log(JSON.stringify({ error: 'no page' })); process.exit(3) }
const ws = new WebSocket(page.webSocketDebuggerUrl)
const pending = new Map(); let nextId = 1
const call = (method, params = {}) => new Promise((resolve, reject) => {
  const id = nextId++; pending.set(id, { resolve, reject })
  ws.send(JSON.stringify({ id, method, params }))
  setTimeout(() => { if (pending.has(id)) { pending.delete(id); reject(new Error("timeout " + method)) } }, 15000)
})
await new Promise((resolve, reject) => { ws.onopen = resolve; ws.onerror = () => reject(new Error('ws error')) })
ws.onmessage = ev => {
  const msg = JSON.parse(ev.data)
  if (msg.id && pending.has(msg.id)) {
    const p = pending.get(msg.id); pending.delete(msg.id)
    if (msg.error) p.reject(new Error(JSON.stringify(msg.error))); else p.resolve(msg.result)
  }
}
const evalJs = async expression => {
  const r = await call("Runtime.evaluate", { expression, returnByValue: true, awaitPromise: true, userGesture: true })
  return r.result && r.result.value
}
const focus = await evalJs(`(() => {
  const el = document.querySelector('[contenteditable="true"]')
  if (!el) return JSON.stringify({ ok: false })
  el.focus()
  const range = document.createRange(); range.selectNodeContents(el)
  const sel = window.getSelection(); sel.removeAllRanges(); sel.addRange(range)
  return JSON.stringify({ ok: document.activeElement === el || el.contains(document.activeElement), tag: document.activeElement && document.activeElement.tagName, empty: el.innerText.length })
})()`)
await call("Input.insertText", { text })
await new Promise(r => setTimeout(r, 400))
const typed = await evalJs(`(document.querySelector('[contenteditable="true"]') || {}).innerText || ""`)
let clickInfo = null
if (sendEnter) {
  const btn = await evalJs(`(() => { const b = [...document.querySelectorAll('[aria-label="发送消息"]')][0]; if (!b) return ""; if (b.disabled) return "disabled"; b.click(); return "clicked" })()`)
  clickInfo = btn
  if (btn !== "clicked") {
    for (const type of ["rawKeyDown", "char", "keyUp"]) {
      await call("Input.dispatchKeyEvent", { type, key: "Enter", code: "Enter", windowsVirtualKeyCode: 13, nativeVirtualKeyCode: 13, text: type === "char" ? "\r" : undefined })
    }
  }
  await new Promise(r => setTimeout(r, 1500))
}
const body = await evalJs("document.body.innerText.slice(0, 500)")
console.log(JSON.stringify({ focus, typed, clickInfo, body }, null, 1))
ws.close(); process.exit(0)