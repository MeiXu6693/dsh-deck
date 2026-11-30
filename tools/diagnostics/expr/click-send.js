(async () => {
  const cands = [...document.querySelectorAll('[aria-label="发送消息"]')]
  const info = cands.map(e => ({ tag: e.tagName, cls: (e.className || "").toString().slice(0, 80), disabled: e.disabled, role: e.getAttribute("role") }))
  const el = cands[0]
  if (el) { el.click() }
  await new Promise(r => setTimeout(r, 800))
  const ce = document.querySelector('[contenteditable="true"]')
  return JSON.stringify({ count: cands.length, info, composer: ce && ce.innerText, body: document.body.innerText.slice(0, 600) })
})()