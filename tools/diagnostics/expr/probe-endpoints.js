// Probe the DSH web endpoints from inside the WebView.
(async () => {
  const out = {}
  const probe = async (name, url, opt) => {
    const t0 = Date.now()
    const c = new AbortController()
    const timer = setTimeout(() => c.abort(), 6000)
    try {
      const r = await fetch(url, Object.assign({}, opt, { signal: c.signal }))
      const txt = (await r.text()).slice(0, 400)
      out[name] = { status: r.status, ms: Date.now() - t0, ct: r.headers.get("content-type"), body: txt }
    } catch (e) {
      out[name] = { ms: Date.now() - t0, err: String((e && e.message) || e) }
    } finally { clearTimeout(timer) }
  }
  await probe("events", "/plugins/events")
  await probe("root", "/")
  await probe("sessions", "/api/sessions")
  return JSON.stringify(out)
})()