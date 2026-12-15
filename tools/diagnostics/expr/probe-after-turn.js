(async () => {
  const out = {}
  const t0 = Date.now()
  try {
    const c = new AbortController(); const timer = setTimeout(() => c.abort(), 8000)
    const r = await fetch("/", { cache: "no-store", signal: c.signal })
    clearTimeout(timer)
    out.root = { status: r.status, ms: Date.now() - t0 }
  } catch (e) { out.root = { ms: Date.now() - t0, err: String((e && e.message) || e) } }
  out.text = document.body.innerText.slice(0, 500)
  return JSON.stringify(out)
})()