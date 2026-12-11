#!/usr/bin/env node
// 极简 CDP 客户端：对已 forward 的 Deck WebView 执行 JS。
// 用法：
//   node cdp.mjs 'JSON.stringify({href: location.href})'
//   node cdp.mjs --file steps.json          // [{ "name": "...", "expr": "...", "wait": 800 }]
//   node cdp.mjs --screenshot /tmp/deck.png 'document.title'
// 环境变量：CDP_PORT（默认 9222）、CDP_TIMEOUT_MS（默认 15000）
import { readFile, writeFile } from 'node:fs/promises'

const port = Number(process.env.CDP_PORT || 9222)
const timeoutMs = Number(process.env.CDP_TIMEOUT_MS || 15000)
const args = process.argv.slice(2)
let screenshot = ''
let stepFile = ''
const rest = []
for (let i = 0; i < args.length; i++) {
  if (args[i] === '--screenshot') { screenshot = args[++i]; continue }
  if (args[i] === '--file') { stepFile = args[++i]; continue }
  rest.push(args[i])
}

const list = await (await fetch('http://127.0.0.1:' + port + '/json/list')).json()
const target = list.find(item => item.type === 'page')
if (!target) {
  console.error('没有 page target：确认 adb forward 与 App 前台/WebView 存活。')
  process.exit(1)
}

const ws = new WebSocket(target.webSocketDebuggerUrl)
const pending = new Map()
let seq = 0
const send = (method, params = {}) => new Promise((resolve, reject) => {
  const id = ++seq
  const timer = setTimeout(() => { pending.delete(id); reject(new Error('CDP 超时：' + method)) }, timeoutMs)
  pending.set(id, message => { clearTimeout(timer); resolve(message) })
  ws.send(JSON.stringify({ id, method, params }))
})
ws.addEventListener('message', event => {
  const message = JSON.parse(event.data)
  const settle = pending.get(message.id)
  if (settle) { pending.delete(message.id); settle(message) }
})
await new Promise((resolve, reject) => {
  ws.addEventListener('open', resolve, { once: true })
  ws.addEventListener('error', reject, { once: true })
})

async function evaluate(expression) {
  const message = await send('Runtime.evaluate', { expression, returnByValue: true, awaitPromise: true })
  const details = message.result && message.result.exceptionDetails
  if (details) throw new Error('页面抛错：' + (details.exception && details.exception.description || details.text))
  return message.result && message.result.result ? message.result.result.value : undefined
}

const steps = stepFile
  ? JSON.parse(await readFile(stepFile, 'utf8'))
  : [{ name: 'eval', expr: rest.join(' ') || '1' }]

for (const step of steps) {
  const value = await evaluate(step.expr)
  console.log(JSON.stringify({ name: step.name || 'eval', value }))
  if (step.wait) await new Promise(resolve => setTimeout(resolve, step.wait))
}

if (screenshot) {
  const message = await send('Page.captureScreenshot', { format: 'png' })
  await writeFile(screenshot, Buffer.from(message.result.data, 'base64'))
  console.log(JSON.stringify({ screenshot }))
}

ws.close()
