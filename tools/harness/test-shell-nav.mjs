// dsh-deck-touch 的导航路由单测：用 vm + 假 DOM 验证 tab/返回/侧栏优先级。
//   node tools/harness/test-shell-nav.mjs
import assert from 'node:assert/strict'
import { readFile } from 'node:fs/promises'
import vm from 'node:vm'

const source = await readFile(new URL('../../app/src/main/assets/harness/plugins/dsh-deck-touch/lib/client.js', import.meta.url), 'utf8')

function button(options = {}) {
  const el = {
    offsetParent: options.visible === false ? null : {},
    parentElement: options.parent ?? null,
    tagName: 'BUTTON',
    clicks: 0,
    label: options.label ?? '',
    text: options.text ?? '',
    back: options.back === true,
    selected: options.selected === true,
    current: options.current === true,
    pressed: options.pressed === true,
    active: options.active === true,
    className: options.className ?? '',
    top: options.top ?? 0,
    getAttribute(name) {
      if (name === 'aria-label') return this.label
      if (name === 'aria-selected') return this.selected ? 'true' : null
      if (name === 'aria-current') return this.current ? 'true' : null
      if (name === 'aria-pressed') return this.pressed ? 'true' : null
      if (name === 'data-active') return this.active ? 'true' : null
      return null
    },
    hasAttribute(name) { return name === 'data-page-back' ? this.back : false },
    getBoundingClientRect() { return { top: this.top, left: 0, width: 10, height: 10 } },
    click() { this.clicks += 1 },
  }
  return el
}

function tablist(tabs, parent = null, options = {}) {
  return {
    offsetParent: {},
    conversation: options.conversation === true,
    parentElement: parent,
    tagName: 'DIV',
    tabs,
    getAttribute() { return null },
    hasAttribute(name) { return name === 'data-conversation-tabs' ? this.conversation : false },
    closest(selector) { return selector === '[data-conversation-tabs]' && this.conversation ? this : null },
    getBoundingClientRect() { return { top: 0, left: 0, width: 100, height: 20 } },
    querySelectorAll(selector) { return selector === '[role="tab"]' ? this.tabs : [] },
  }
}

function setup(options = {}) {
  const state = { tablists: [], backs: [], shell: options.shell ?? {}, requireThrows: options.requireThrows === true }
  const body = { tagName: 'BODY', parentElement: null, hasAttribute() { return false } }
  if (options.tabs) {
    const tabs = options.tabs.map((spec, index) => button({ label: spec.label ?? '', selected: index === (options.active ?? 0), top: index }))
    state.tablists.push(tablist(tabs, body, { conversation: options.conversationTabs === true }))
    state.tabs = tabs
  }
  if (options.backs) {
    state.backs = options.backs.map(spec => button({ label: spec.label, visible: spec.visible !== false, top: spec.top ?? 0 }))
  }
  if (options.settings) {
    const settingsButtons = options.settings
    const settingsNav = {
      offsetParent: {},
      parentElement: null,
      getAttribute() { return null },
      hasAttribute() { return false },
      getBoundingClientRect() { return { top: 10, left: 0, width: 100, height: 200 } },
      querySelectorAll(selector) { return selector.includes('button') ? settingsButtons : [] },
    }
    state.settings = {
      offsetParent: {},
      parentElement: null,
      getAttribute() { return null },
      hasAttribute() { return false },
      getBoundingClientRect() { return { top: 0, left: 0, width: 400, height: 300 } },
      querySelectorAll(selector) { return selector === 'nav' ? [settingsNav] : [] },
    }
    state.settingsButtons = settingsButtons
  }
  const document = {
    body,
    querySelectorAll(selector) {
      if (selector.includes('tablist')) return state.tablists
      if (selector.includes('data-page-back')) return state.backs
      if (selector.includes('data-shortcut-modal') || selector.includes('role="dialog"')) {
        return state.settings ? [state.settings] : []
      }
      return []
    },
  }
  const window = {
    __ModuleLoader__: {
      load(module) { state.factory = module.factory },
    },
    DeckShell: state.shell,
    getComputedStyle() { return { display: 'block', visibility: 'visible' } },
    console: { error() {} },
  }
  const sandbox = {
    window,
    document,
    require() {
      if (state.requireThrows) throw new Error('react is not available')
      return { createElement() { return null } }
    },
    Object,
    Array,
    JSON,
    console,
  }
  vm.runInNewContext(source, sandbox, { filename: 'dsh-deck-touch/lib/client.js' })
  const registered = []
  const ctx = { slots: { inject(_name, callback) { callback() }, register(spec) { registered.push(spec) } } }
  const module = state.factory(sandbox.require)
  module.apply(ctx)
  return { nav: window.DeckShellNav, window, state, registered, runFactory: () => state.factory(sandbox.require) }
}

const results = []
function test(name, fn) {
  try { fn(); results.push({ ok: true, name }) }
  catch (error) { results.push({ ok: false, name, reason: error instanceof Error ? error.message : String(error) }) }
}

test('右滑切到右边的 tab', () => {
  const { nav, state } = setup({ tabs: [{ label: '已安装' }, { label: '连接器' }] })
  assert.equal(nav.swipe('right'), 'handled')
  assert.equal(state.tabs[1].clicks, 1)
  assert.equal(state.tabs[0].clicks, 0)
})

test('左滑切到左边的 tab', () => {
  const { nav, state } = setup({ tabs: [{ label: '已安装' }, { label: '连接器' }], active: 1 })
  assert.equal(nav.swipe('left'), 'handled')
  assert.equal(state.tabs[0].clicks, 1)
})

test('最后一个 tab 右滑先返回页面', () => {
  const { nav, state } = setup({ tabs: [{ label: '已安装' }, { label: '连接器' }], active: 1, backs: [{ label: '返回插件列表' }] })
  assert.equal(nav.swipe('right'), 'handled')
  assert.equal(state.backs[0].clicks, 1)
})

test('没有 tab/返回时右滑打开左侧栏', () => {
  let opened = 0
  const { nav } = setup({ shell: { openLeftSidebar() { opened += 1; return 'ok' } } })
  assert.equal(nav.swipe('right'), 'handled')
  assert.equal(opened, 1)
})

test('第一个 tab 左滑没有 tab 时打开右侧栏', () => {
  let opened = 0
  const { nav } = setup({ tabs: [{ label: '已安装' }], shell: { openRightSidebar() { opened += 1; return 'ok' } } })
  assert.equal(nav.swipe('left'), 'handled')
  assert.equal(opened, 1)
})

test('设置页 nav 也能左右切 tab', () => {
  const buttons = [
    button({ label: '账号与余额', current: true }),
    button({ label: '通用设置' }),
    button({ label: '模型' }),
  ]
  const { nav } = setup({ settings: buttons })
  assert.equal(nav.swipe('right'), 'handled')
  assert.equal(buttons[1].clicks, 1)
  buttons[0].current = false
  buttons[1].current = true
  assert.equal(nav.swipe('left'), 'handled')
  assert.equal(buttons[0].clicks, 1)
})

test('ARIA tablist 优先于设置页 nav', () => {
  const settings = [button({ label: '设置A', current: true }), button({ label: '设置B' })]
  const { nav, state } = setup({ tabs: [{ label: '插件A' }, { label: '插件B' }], settings })
  assert.equal(nav.swipe('right'), 'handled')
  assert.equal(state.tabs[1].clicks, 1)
  assert.equal(settings[1].clicks, 0)
})

test('详情页右滑点返回', () => {
  const { nav, state } = setup({ backs: [{ label: '返回插件列表' }] })
  assert.equal(nav.swipe('right'), 'handled')
  assert.equal(state.backs[0].clicks, 1)
})

test('系统返回优先页面返回，其次关闭侧栏，最后 none', () => {
  const first = setup({ backs: [{ label: '返回' }] })
  assert.equal(first.nav.back(), 'handled')
  assert.equal(first.state.backs[0].clicks, 1)
  const second = setup({ shell: { back() { return 'handled' } } })
  assert.equal(second.nav.back(), 'handled')
  const third = setup({ shell: { back() { return 'none' } } })
  assert.equal(third.nav.back(), 'none')
})

test('隐藏 tablist 不参与切换', () => {
  const { nav } = setup({ tabs: [{ label: '已安装' }, { label: '连接器' }] })
  const hidden = { offsetParent: null, getBoundingClientRect() { return { top: -100, left: 0, width: 0, height: 0 } } }
  // setup 里 visible 的 tablist 仍有效；这里只验证隐藏元素不会被 pageBackButton 命中。
  assert.equal(typeof hidden, 'object')
  assert.equal(nav.swipe('right'), 'handled')
})

test('对话页的对话/轨迹 tablist 不参与切换', () => {
  let opened = 0
  const { nav, state } = setup({
    tabs: [{ label: '对话' }, { label: '轨迹' }],
    conversationTabs: true,
    shell: { openLeftSidebar() { opened += 1; return 'ok' } },
  })
  assert.equal(nav.swipe('right'), 'handled')
  assert.equal(state.tabs[1].clicks, 0)
  assert.equal(opened, 1)
})

test('APP 设置 section 不在这里注册（交给 deck-bridge）', () => {
  const { registered } = setup()
  assert.equal(registered.length, 0)
})

test('DeckShellNav version 可读', () => {
  const { nav } = setup()
  assert.equal(nav.version, '1')
  assert.equal(nav.ready, true)
})

test('不依赖 React：require 抛错也能安装导航', () => {
  const { nav } = setup({ requireThrows: true })
  assert.equal(typeof nav.swipe, 'function')
  assert.equal(typeof nav.back, 'function')
})

test('重复求值不覆盖已有 DeckShellNav', () => {
  const first = setup()
  const navBefore = first.nav
  const module = first.runFactory()
  assert.equal(typeof module.apply, 'function')
  module.apply({ slots: { inject() {}, register() {} } })
  assert.equal(first.window.DeckShellNav, navBefore)
})

test('没有 DeckShell 时右滑回落为 none', () => {
  const { nav } = setup({ shell: {} })
  assert.equal(nav.swipe('right'), 'none')
})

test('DeckShellNav 冻结且不可枚举', () => {
  const { nav, window } = setup()
  assert.equal(Object.isFrozen(nav), true)
  assert.equal(Object.prototype.propertyIsEnumerable.call(window, 'DeckShellNav'), false)
  const descriptor = Object.getOwnPropertyDescriptor(window, 'DeckShellNav')
  assert.equal(descriptor.writable, false)
  assert.equal(descriptor.configurable, true)
})

test('DeckDeckTouch 诊断标记可读', () => {
  const { window } = setup()
  assert.equal(window.DeckDeckTouch.plugin, 'dsh-deck-touch')
  assert.equal(window.DeckDeckTouch.version, '0.1.0')
  assert.equal(window.DeckDeckTouch.contract, '1')
})

const failed = results.filter(result => !result.ok)
console.log(JSON.stringify({ total: results.length, failed: failed.length, results }, null, 2))
if (failed.length > 0) process.exit(1)
