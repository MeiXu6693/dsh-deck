// Debug-only CDP network capture: node net-capture.mjs [seconds]
// Records requests/responses/failures plus console errors and page exceptions.
const base = process.env.CDP_BASE || 'http://127.0.0.1:9222'
const seconds = Number(process.argv[2] || 10)

const targets = await (await fetch(base + "/json/list")).json()
const page = targets.find(t => t.type === 'page')
if (!page) { console.log(JSON.stringify({ error: 'no page target' })); process.exit(3) }

const ws = new WebSocket(page.webSocketDebuggerUrl)
const pending = new Map()
let nextId = 1
const call = (method, params = {}) => new Promise((resolve, reject) => {
  const id = nextId++
  pending.set(id, { resolve, reject })
  ws.send(JSON.stringify({ id, method, params }))
  setTimeout(() => { if (pending.has(id)) { pending.delete(id); reject(new Error("timeout " + method)) } }, 15000)
})
await new Promise((resolve, reject) => { ws.onopen = resolve; ws.onerror = () => reject(new Error('ws error')) })

const requests = new Map()
const failures = []
const responses = []
const consoleErrors = []
const exceptions = []

ws.onmessage = event => {
  const msg = JSON.parse(event.data)
  if (msg.id && pending.has(msg.id)) {
    const p = pending.get(msg.id); pending.delete(msg.id)
    if (msg.error) p.reject(new Error(JSON.stringify(msg.error))); else p.resolve(msg.result)
    return
  }
  const m = msg.method
  const p = msg.params || {}
  if (m === "Network.requestWillBeSent") {
    requests.set(p.requestId, { url: p.request.url, method: p.request.method, type: p.type, headers: p.request.headers })
  } else if (m === "Network.responseReceived") {
    const r = p.response
    responses.push({ id: p.requestId, url: r.url, status: r.status, mime: r.mimeType, fromDiskCache: r.fromDiskCache, headers: { "set-cookie": r.headers["set-cookie"], "www-authenticate": r.headers["www-authenticate"], "content-type": r.headers["content-type"] } })
  } else if (m === "Network.loadingFailed") {
    const req = requests.get(p.requestId) || {}
    failures.push({ id: p.requestId, url: req.url, error: p.errorText, blocked: p.blockedReason, canceled: p.canceled, cors: p.corsErrorStatus })
  } else if (m === "Log.entryAdded" && p.entry && (p.entry.level === "error" || p.entry.level === "warning")) {
    consoleErrors.push({ level: p.entry.level, text: (p.entry.text || "").slice(0, 300), url: p.entry.url })
  } else if (m === "Runtime.exceptionThrown") {
    const d = p.exceptionDetails || {}
    exceptions.push({ text: (d.text || "").slice(0, 200), desc: ((d.exception && d.exception.description) || "").slice(0, 400) })
  }
}

await call("Network.enable", { maxPostDataSize: 65536 })
await call("Log.enable")
await call("Runtime.enable")
await new Promise(resolve => setTimeout(resolve, seconds * 1000))

const summarize = list => {
  const counts = {}
  for (const item of list) {
    const key = (item.url || "?").split("?")[0] + " " + (item.status || item.error || "")
    counts[key] = (counts[key] || 0) + 1
  }
  return counts
}
console.log(JSON.stringify({
  page: { url: page.url, title: page.title },
  totalRequests: requests.size,
  responseCounts: summarize(responses),
  failureCounts: summarize(failures),
  failures: failures.slice(-12),
  responses: responses.filter(r => r.status >= 400 || (r.headers["www-authenticate"] || r.headers["set-cookie"])).slice(-6),
  consoleErrors: consoleErrors.slice(-10),
  exceptions: exceptions.slice(-5),
}, null, 1))
ws.close()
process.exit(0)