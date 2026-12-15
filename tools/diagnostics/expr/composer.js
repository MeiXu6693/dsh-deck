(() => {
  const out = { editables: [], textareas: [], inputs: [], buttons: [] }
  document.querySelectorAll("[contenteditable],textarea,input").forEach((el, i) => {
    out.editables.push({ i, tag: el.tagName, ce: el.getAttribute("contenteditable"), cls: (el.className || "").slice(0, 120), ph: el.getAttribute("placeholder"), aria: el.getAttribute("aria-label"), text: (el.innerText || el.value || "").slice(0, 120) })
  })
  document.querySelectorAll("button").forEach((b, i) => {
    out.buttons.push({ i, text: (b.innerText || "").trim().slice(0, 40), aria: b.getAttribute("aria-label"), testid: b.getAttribute("data-testid"), cls: (b.className || "").slice(0, 80) })
  })
  return JSON.stringify(out)
})()