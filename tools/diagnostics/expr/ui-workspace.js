(() => {
  const text = document.body.innerText
  const lines = text.split("\n").map(s => s.trim()).filter(Boolean)
  const workspaceish = lines.filter(s => /工作区|workspace|无法|错误|失败|Error/i.test(s)).slice(0, 20)
  return JSON.stringify({ title: document.title, href: location.href, lines: lines.slice(0, 40), workspaceish })
})()