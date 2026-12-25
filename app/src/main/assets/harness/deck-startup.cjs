'use strict'

// Dev Web only. Passive Node diagnostics, never log module URLs, request data or plugin names.
// Times are positions on Node's monotonic clock. Concurrent import windows are not additive.
const dc = require('node:diagnostics_channel')

exports.begin = function begin() {
  const points = { begin: Math.round(performance.now()) }
  const subscriptions = []
  const active = new WeakMap()
  let count = 0, pending = 0, since = 0, busy = 0, longest = 0
  let requires = 0, depth = 0, requireStart = 0, requireTime = 0
  let finished = false
  let context
  const startCpu = process.cpuUsage()
  const startIdle = performance.nodeTiming.idleTime
  function mark(key) {
    if (!finished) points[key] ??= Math.round(performance.now())
  }
  function observe(name, handler) {
    const channel = dc.channel(name)
    // Exceptions from diagnostics subscribers would otherwise terminate the process.
    const listener = event => { try { handler(event) } catch {} }
    channel.subscribe(listener)
    subscriptions.push(() => channel.unsubscribe(listener))
  }
  function start(event) {
    const url = String(event.url ?? event.id ?? '')
    // bin.js has top-level await for the entire launch. Exclude that enclosing span.
    if (!url || url.startsWith('node:') || url.endsWith('/dsh/lib/bin.js')) return
    const now = performance.now()
    if (pending++ === 0) since = now
    count++
    let label
    if (url.endsWith('/profile-boot.js') || url === './profile-boot.js') label = 'profile'
    else if (url.includes('/dsh-experimental-inspector/')) label = 'inspector'
    else if (url.includes('/dsh-web-app/')) label = 'web'
    else if (url.includes('/deck-host-control.mjs')) label = 'control'
    if (label) mark(label + 'Start')
    if (url.includes('/@deepseek-ai/') && !url.includes('/@deepseek-ai/dsh/lib/')) mark('firstPackage')
    active.set(event, { now, label })
  }
  function end(event) {
    const entry = active.get(event)
    if (!entry) return
    active.delete(event)
    const now = performance.now()
    if (--pending === 0) busy += now - since
    longest = Math.max(longest, now - entry.now)
    points.lastImport = Math.round(now)
    if (entry.label) mark(entry.label + 'End')
  }
  function log(data) {
    console.log('[deck-timing] ' + Object.entries(data).map(([k, v]) => k + '=' + v).join(' '))
  }
  async function stalls(ctx, cutoff) {
    try {
      const list = await ctx?.get('inspector')?.stalls?.list()
      if (!Array.isArray(list)) return log({ stallData: 0 })
      const durations = list.filter(p => p.capturedAt >= performance.timeOrigin && p.capturedAt <= cutoff)
        .map(p => p.durationMs).filter(Number.isFinite)
      log({ stallData: 1, captures: durations.length, longestStallMs: Math.round(Math.max(0, ...durations)) })
    } catch { log({ stallData: 0 }) }
  }
  function finish(reason) {
    if (finished) return
    mark(reason)
    finished = true
    clearTimeout(timer)
    for (const unsubscribe of subscriptions) unsubscribe()
    const now = performance.now()
    const cpu = process.cpuUsage(startCpu)
    log({ ...points, imports: count, pending, longestMs: Math.round(longest),
      requires, requireMs: Math.round(requireTime),
      importUnionMs: Math.round(busy + (pending ? now - since : 0)),
      cpuMs: Math.round((cpu.user + cpu.system) / 1000),
      idleMs: Math.round(performance.nodeTiming.idleTime - startIdle) })
    const ctx = context
    context = undefined
    if (ctx) setTimeout(() => { void stalls(ctx, performance.timeOrigin + now) }, 1000).unref()
  }
  const timer = setTimeout(() => finish('timeout'), 45000).unref()
  observe('tracing:module.import:start', start)
  observe('tracing:module.import:asyncEnd', end)
  observe('tracing:module.import:error', end)
  // Count nested CommonJS work once. It can be part of a dynamic import too.
  observe('tracing:module.require:start', () => {
    requires++
    if (depth++ === 0) requireStart = performance.now()
  })
  observe('tracing:module.require:end', () => {
    if (depth > 0 && --depth === 0) requireTime += performance.now() - requireStart
  })
  observe('tracing:net.server.listen:asyncEnd', event => {
    if (event.server.address()?.port) mark('firstListen')
  })
  observe('http.server.request.start', ({ request }) => {
    if (request.method === 'HEAD' && request.url === '/' && request.socket.localAddress === '127.0.0.1') {
      finish('probe')
    }
  })
  return {
    mark,
    control(ctx) {
      if (finished || context) return
      context = ctx
      mark('controlApply')
      // Observe settlement after apply returns to Cordis. Never block the loader on itself.
      setImmediate(async () => {
        try {
          const loader = ctx.get('loader')
          if (!loader || finished) return
          await loader.await()
          finish('loaderReady')
        } catch { /* The HTTP probe and deadline still release the observers. */ }
      })
    },
  }
}
