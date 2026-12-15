(async () => {
  const ce = document.querySelector('[contenteditable="true"]')
  if (!ce) return JSON.stringify({ error: "no composer" })
  ce.focus()
  const r = document.createRange(); r.selectNodeContents(ce)
  const s = window.getSelection(); s.removeAllRanges(); s.addRange(r)
  document.execCommand("delete", false, null)
  document.execCommand("insertText", false, "hello")
  await new Promise(x => setTimeout(x, 500))
  const typed = ce.innerText
  const cands = [...document.querySelectorAll("[aria-label]")].filter(e => /发送|Send/i.test(e.getAttribute("aria-label") || ""))
  const info = cands.map(e => ({ tag: e.tagName, aria: e.getAttribute("aria-label"), cls: (e.className || "").toString().slice(0, 60), disabled: e.disabled }))
  let clicked = false
  if (cands[0]) { cands[0].click(); clicked = true }
  else {
    ce.dispatchEvent(new KeyboardEvent("keydown", { key: "Enter", code: "Enter", keyCode: 13, which: 13, bubbles: true }))
    clicked = "enter"
  }
  await new Promise(x => setTimeout(x, 1200))
  return JSON.stringify({ typed, info, clicked, body: document.body.innerText.slice(0, 400) })
})()