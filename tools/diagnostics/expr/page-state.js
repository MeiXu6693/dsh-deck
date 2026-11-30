(async () => {
  const out = { text: document.body.innerText.slice(0, 1500), cookie: document.cookie, href: location.href }
  try {
    const r = await fetch("/", { cache: "no-store" })
    out.root = { status: r.status, ct: r.headers.get("content-type") }
  } catch (e) { out.root = { err: String((e && e.message) || e) } }
  out.ls = Object.keys(localStorage)
  return JSON.stringify(out)
})()