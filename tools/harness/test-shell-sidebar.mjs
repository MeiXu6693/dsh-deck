// deck-shell.js 的侧栏手势单测：用 vm + 假 DOM 复现「找到按钮 / 已展开 / 找不到」三种情况。
//   node tools/harness/test-shell-sidebar.mjs
import assert from 'node:assert/strict'
import { readFile } from 'node:fs/promises'
import vm from 'node:vm'

const source = await readFile(new URL('../../app/src/main/assets/webshell/deck-shell.js', import.meta.url), 'utf8')

function load(table, options = {}) {
  const clicks = []
  const listeners = []
  const document = {
    baseURI: 'http://127.0.0.1:43199/',
    querySelector(selector) {
      const spec = table[selector]
      if (!spec) return null
      return {
        getAttribute(name) { return name === 'aria-label' ? spec.label ?? null : null },
        click() { clicks.push(selector) },
      }
    },
  }
  const dispatched = []
  const window = {
    location: { protocol: 'http:', hostname: '127.0.0.1', port: '43199' },
    fetch: options.fetch,
    DeckShellBridge: options.bridge,
    addEventListener(type, fn) { if (type === 'pointerdown') listeners.push(fn) },
    getComputedStyle(node) {
      const style = node && node.style ? node.style : {}
      return { display: 'block', visibility: 'visible', touchAction: 'auto', overflowX: 'visible', ...style }
    },
    // 与 DOM 一致：有监听器调用 preventDefault 时 dispatchEvent 返回 false。
    dispatchEvent(event) { dispatched.push(event.type); return options.handled !== true },
  }
  if (options.host) window.deckShellHost = options.host
  const sandbox = { window, document, CustomEvent: class { constructor(type) { this.type = type } preventDefault() {} }, Object, URL,
    setInterval() { return 0 }, clearInterval() {} }
  vm.runInNewContext(source, sandbox, { filename: 'deck-shell.js' })
  return { api: window.DeckShell, clicks, dispatched, listeners, window }
}

const results = []
function test(name, fn) {
  try { fn(); results.push({ ok: true, name }) }
  catch (error) { results.push({ ok: false, name, reason: error instanceof Error ? error.message : String(error) }) }
}

test('回环页面安装上传 fetch hook', () => {
  let seen = null
  const { window } = load({}, {
    fetch: (url, init) => {
      seen = { url, init }
      return Promise.resolve({ status: 200 })
    },
  })
  const hook = window.__DSH_FILE_UPLOAD__
  assert.equal(typeof hook.fetch, 'function')
  void hook.fetch('api/session/uploadFileBinary?x=1', { method: 'POST', body: 'x' })
  assert.equal(seen.url, 'http://127.0.0.1:43199/api/session/uploadFileBinary?x=1')
  assert.equal(seen.init.credentials, 'include')
  assert.equal(seen.init.method, 'POST')
})

test('轨迹进度条等 DSH 横向控件在 pointerdown 时交给页面', () => {
  const calls = []
  const { listeners } = load({}, { bridge: { captureHorizontal(value) { calls.push(value) } } })
  assert.equal(listeners.length, 1)
  const element = style => ({ nodeType: 1, parentElement: null, matches: () => false, style, scrollWidth: 0, clientWidth: 0 })
  listeners[0]({ isPrimary: true, target: element({ touchAction: 'none' }) })
  listeners[0]({ isPrimary: true, target: element({ touchAction: 'auto', overflowX: 'visible' }) })
  assert.deepEqual(calls, [true, false])
})

test('有 data-sidebar-opener 时点击它', () => {
  const { api, clicks } = load({ '[data-sidebar-opener]': { label: '打开侧边栏' } })
  assert.equal(api.openSidebar(), true)
  assert.deepEqual(clicks, ['[data-sidebar-opener]'])
})

test('侧栏已展开（aria-label=收起侧边栏）不点、返回 true', () => {
  const { api, clicks } = load({ '[data-sidebar-toggle]': { label: '收起侧边栏' } })
  assert.equal(api.openSidebar(), true)
  assert.deepEqual(clicks, [])
})

test('侧栏收起（aria-label=打开侧边栏）时点 toggle', () => {
  const { api, clicks } = load({ '[data-sidebar-toggle]': { label: '打开侧边栏' } })
  assert.equal(api.openSidebar(), true)
  assert.deepEqual(clicks, ['[data-sidebar-toggle]'])
})

test('英文界面（Open sidebar）同样能点开', () => {
  const { api, clicks } = load({ '[data-sidebar-toggle]': { label: 'Open sidebar' } })
  assert.equal(api.openSidebar(), true)
  assert.deepEqual(clicks, ['[data-sidebar-toggle]'])
})

test('页面自己接入 deckShellHost 时优先交给页面', () => {
  let called = 0
  const { api, clicks } = load({ '[data-sidebar-opener]': { label: '打开侧边栏' } }, { host: { openSidebar() { called += 1; return true } } })
  assert.equal(api.openSidebar(), true)
  assert.equal(called, 1)
  assert.deepEqual(clicks, [])
})

test('都没有时抛给事件；没人接就返回 false', () => {
  const { api, dispatched } = load({})
  assert.equal(api.openSidebar(), false)
  assert.deepEqual(dispatched, ['deck-shell:open-sidebar'])
})

test('closeSidebar：展开态点 toggle 收起', () => {
  const { api, clicks } = load({ '[data-sidebar-toggle]': { label: '收起侧边栏' } })
  assert.equal(api.closeSidebar(), true)
  assert.deepEqual(clicks, ['[data-sidebar-toggle]'])
})

for (const item of results) console.log((item.ok ? 'PASS ' : 'FAIL ') + item.name + (item.ok ? '' : ' :: ' + item.reason))
const failed = results.filter((item) => !item.ok)
console.log('\n' + (results.length - failed.length) + '/' + results.length + ' passed')
if (failed.length > 0) process.exitCode = 1
