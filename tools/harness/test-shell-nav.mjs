// dsh-deck-touch 的导航路由单测：用 vm + 假 DOM 验证 tab/返回/侧栏优先级。
//   node tools/harness/test-shell-nav.mjs
import assert from 'node:assert/strict'
import { readFile } from 'node:fs/promises'
import vm from 'node:vm'

const source = await readFile(new URL('./plugins/dsh-deck-touch/lib/client.js', import.meta.url), 'utf8')

function button(options = {}) {
  const el = {
    offsetParent: options.visible === false ? null : {},
    parentElement: options.parent ?? null,
    tagName: 'BUTTON',
    clicks: 0,
    label: options.label ?? '',
    text: options.text ?? '',
    back: options.back === true,
    dismiss: options.dismiss === true,
    expanded: options.expanded === undefined ? null : options.expanded,
    entry: options.entry === true,
    role: options.role ?? null,
    selected: options.selected === true,
    current: options.current === true,
    pressed: options.pressed === true,
    active: options.active === true,
    className: options.className ?? '',
    top: options.top ?? 0,
    nodeType: 1,
    scrolls: [],
    rect: options.rect ?? null,
    scrollThrows: options.scrollThrows === true,
    overflowX: options.overflowX ?? 'visible',
    overflowY: options.overflowY ?? 'visible',
    getAttribute(name) {
      if (name === 'aria-label') return this.label
      if (name === 'aria-expanded') return this.expanded === null ? null : (this.expanded ? 'true' : 'false')
      if (name === 'role') return this.role
      if (name === 'aria-selected') return this.selected ? 'true' : null
      if (name === 'aria-current') return this.current ? 'true' : null
      if (name === 'aria-pressed') return this.pressed ? 'true' : null
      if (name === 'data-active') return this.active ? 'true' : null
      return null
    },
    hasAttribute(name) {
      if (name === 'data-page-back') return this.back
      if (name === 'data-dismiss') return this.dismiss
      if (name === 'aria-expanded') return this.expanded !== null
      if (name === 'data-plugin-entry') return this.entry
      return false
    },
    getBoundingClientRect() {
      return this.rect ?? { top: this.top, left: 0, right: 10, bottom: this.top + 10, width: 10, height: 10 }
    },
    click() { this.clicks += 1 },
    scrollIntoView(options) {
      this.scrolls.push(options)
      if (this.scrollThrows) throw new Error('scrollIntoView is not supported')
    },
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
  const state = { tablists: [], backs: [], shell: options.shell ?? {}, requireThrows: options.requireThrows === true, escapes: 0 }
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
      nodeType: 1,
      overflowX: 'auto',
      overflowY: 'hidden',
      scrollWidth: 600,
      clientWidth: 300,
      scrollHeight: 60,
      clientHeight: 60,
      getAttribute() { return null },
      hasAttribute() { return false },
      getBoundingClientRect() { return { top: 0, left: 0, right: 300, bottom: 60, width: 300, height: 60 } },
      querySelectorAll(selector) { return selector.includes('button') ? settingsButtons : [] },
    }
    state.settings = {
      offsetParent: {},
      parentElement: null,
      getAttribute() { return null },
      hasAttribute() { return false },
      getBoundingClientRect() { return { top: 0, left: 0, width: 400, height: 300 } },
      querySelector() { return null },
      querySelectorAll(selector) {
        if (selector === 'nav') return [settingsNav]
        if (selector.includes('button, [role="button"]')) return state.settingsClose ?? []
        if (selector.includes('data-page-back')) return state.settingsBacks ?? []
        if (selector.includes('data-dismiss') || selector.includes('aria-label')) {
          return state.settingsClose ?? []
        }
        return []
      },
    }
    state.settingsButtons = settingsButtons
    settingsButtons.forEach(el => { el.parentElement = settingsNav })
    state.settingsBacks = (options.settingsBacks ?? []).map(spec => button({ label: spec.label ?? '返回', top: spec.top ?? 0 }))
    state.settingsClose = (options.settingsClose ?? []).map(spec => button({
      label: spec.label ?? '关闭',
      dismiss: spec.dismiss === true,
      expanded: spec.expanded,
      entry: spec.entry === true,
      className: spec.className ?? '',
    }))
  }
  const document = {
    body,
    dispatchEvent() { state.escapes += 1 },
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
    getComputedStyle(node) {
      return {
        display: 'block',
        visibility: 'visible',
        overflowX: (node && node.overflowX) || 'visible',
        overflowY: (node && node.overflowY) || 'visible',
      }
    },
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
    KeyboardEvent: class { constructor(type, init) { this.type = type; this.key = init && init.key } },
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

test('右滑切到左边的 tab', () => {
  const { nav, state } = setup({ tabs: [{ label: '已安装' }, { label: '连接器' }], active: 1 })
  assert.equal(nav.swipe('right'), 'handled')
  assert.equal(state.tabs[0].clicks, 1)
  assert.equal(state.tabs[1].clicks, 0)
})

test('左滑切到右边的 tab', () => {
  const { nav, state } = setup({ tabs: [{ label: '已安装' }, { label: '连接器' }] })
  assert.equal(nav.swipe('left'), 'handled')
  assert.equal(state.tabs[1].clicks, 1)
  assert.equal(state.tabs[0].clicks, 0)
})

test('第一个 tab 右滑先返回页面', () => {
  const { nav, state } = setup({ tabs: [{ label: '已安装' }, { label: '连接器' }], active: 0, backs: [{ label: '返回插件列表' }] })
  assert.equal(nav.swipe('right'), 'handled')
  assert.equal(state.backs[0].clicks, 1)
})

test('没有 tab/返回时右滑打开左侧栏', () => {
  let opened = 0
  const { nav } = setup({ shell: { openLeftSidebar() { opened += 1; return 'ok' } } })
  assert.equal(nav.swipe('right'), 'handled')
  assert.equal(opened, 1)
})

test('没有 tab 时左滑打开右侧栏', () => {
  let opened = 0
  const { nav } = setup({ shell: { openRightSidebar() { opened += 1; return 'ok' } } })
  assert.equal(nav.swipe('left'), 'handled')
  assert.equal(opened, 1)
})

test('设置页右滑切到左边的分区', () => {
  const buttons = [
    button({ label: '账号与余额' }),
    button({ label: '通用设置' }),
    button({ label: '模型', current: true }),
  ]
  const { nav } = setup({ settings: buttons })
  assert.equal(nav.swipe('right'), 'handled')
  assert.equal(buttons[1].clicks, 1)
  assert.equal(buttons[2].clicks, 0)
})

test('设置页第一个分区右滑不打开侧栏', () => {
  const buttons = [button({ label: '账号与余额', current: true }), button({ label: '通用设置' })]
  let opened = 0
  const { nav } = setup({ settings: buttons, shell: { openLeftSidebar() { opened += 1; return 'ok' } } })
  assert.equal(nav.swipe('right'), 'none')
  assert.equal(opened, 0)
})

test('设置页最后一个分区左滑不打开侧栏', () => {
  const buttons = [button({ label: '账号与余额' }), button({ label: '通用设置', current: true })]
  let opened = 0
  const { nav } = setup({ settings: buttons, shell: { openRightSidebar() { opened += 1; return 'ok' } } })
  assert.equal(nav.swipe('left'), 'none')
  assert.equal(opened, 0)
})

test('设置页打开时后台 tablist 不参与切换', () => {
  const settings = [button({ label: '设置A', current: true }), button({ label: '设置B' })]
  const { nav, state } = setup({ tabs: [{ label: '插件A' }, { label: '插件B' }], settings })
  assert.equal(nav.swipe('right'), 'none')
  assert.equal(state.tabs[0].clicks, 0)
  assert.equal(state.tabs[1].clicks, 0)
})

test('设置页滑动把选中的 tab 滚进可视区', () => {
  const buttons = [
    button({ label: '账号与余额', rect: { top: 10, left: 0, right: 108, bottom: 50, width: 108, height: 40 } }),
    button({ label: '通用设置', current: true, rect: { top: 10, left: 112, right: 220, bottom: 50, width: 108, height: 40 } }),
    button({ label: '模型', rect: { top: 10, left: 360, right: 468, bottom: 50, width: 108, height: 40 } }),
  ]
  const { nav } = setup({ settings: buttons })
  assert.equal(nav.swipe('left'), 'handled')
  assert.equal(buttons[2].clicks, 1)
  assert.equal(buttons[2].scrolls.length, 1)
  assert.equal(buttons[2].scrolls[0].inline, 'center')
  assert.equal(buttons[2].scrolls[0].block, 'nearest')
})

test('设置页目标 tab 已完整可见时不滚动', () => {
  const buttons = [
    button({ label: '账号与余额', current: true, rect: { top: 10, left: 0, right: 108, bottom: 50, width: 108, height: 40 } }),
    button({ label: '通用设置', rect: { top: 10, left: 112, right: 220, bottom: 50, width: 108, height: 40 } }),
  ]
  const { nav } = setup({ settings: buttons })
  assert.equal(nav.swipe('left'), 'handled')
  assert.equal(buttons[1].clicks, 1)
  assert.equal(buttons[1].scrolls.length, 0)
})

test('scrollIntoView 抛错时滑动仍返回 handled', () => {
  const buttons = [
    button({ label: '账号与余额', current: true, rect: { top: 10, left: 0, right: 108, bottom: 50, width: 108, height: 40 } }),
    button({
      label: '模型',
      scrollThrows: true,
      rect: { top: 10, left: 360, right: 468, bottom: 50, width: 108, height: 40 },
    }),
  ]
  const { nav } = setup({ settings: buttons })
  assert.equal(nav.swipe('left'), 'handled')
  assert.equal(buttons[1].clicks, 1)
  assert.ok(buttons[1].scrolls.length >= 1)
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

test('设置页系统返回点关闭按钮，不退回桌面', () => {
  const buttons = [button({ label: '账号与余额', current: true }), button({ label: '通用设置' })]
  let shellBack = 0
  const { nav, state } = setup({
    settings: buttons,
    settingsClose: [{ label: '关闭' }],
    shell: { back() { shellBack += 1; return 'handled' } },
  })
  assert.equal(nav.back(), 'handled')
  assert.equal(state.settingsClose[0].clicks, 1)
  assert.equal(shellBack, 0)
})

test('设置页返回不会把 feedback 卡片当关闭按钮', () => {
  const buttons = [button({ label: '账号与余额', current: true }), button({ label: '通用设置' })]
  const { nav, state } = setup({
    settings: buttons,
    settingsClose: [
      { label: '会话反馈命令, command-feedback, 已启用', expanded: false, entry: true },
      { label: '', className: 'SettingsRoot_module_css_default__close' },
    ],
  })
  assert.equal(nav.back(), 'handled')
  assert.equal(state.settingsClose[0].clicks, 0)
  assert.equal(state.settingsClose[1].clicks, 1)
})

test('设置页只有 feedback 卡片时返回改发 Escape', () => {
  const buttons = [button({ label: '账号与余额', current: true }), button({ label: '通用设置' })]
  const { nav, state } = setup({
    settings: buttons,
    settingsClose: [{ label: '会话反馈命令, command-feedback, 已启用', expanded: false, entry: true }],
  })
  assert.equal(nav.back(), 'handled')
  assert.equal(state.settingsClose[0].clicks, 0)
  assert.equal(state.escapes, 1)
})

test('设置子页的返回优先于关闭设置', () => {
  const buttons = [button({ label: '账号与余额', current: true }), button({ label: '通用设置' })]
  const { nav, state } = setup({
    settings: buttons,
    settingsBacks: [{ label: '返回' }],
    settingsClose: [{ label: '关闭' }],
  })
  assert.equal(nav.back(), 'handled')
  assert.equal(state.settingsBacks[0].clicks, 1)
  assert.equal(state.settingsClose[0].clicks, 0)
})

test('设置页没有关闭按钮时吞掉返回并触发 Escape', () => {
  const buttons = [button({ label: '账号与余额', current: true }), button({ label: '通用设置' })]
  const { nav, state } = setup({ settings: buttons })
  assert.equal(nav.back(), 'handled')
  assert.equal(state.escapes, 1)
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
  assert.equal(window.DeckDeckTouch.version, '0.1.1')
  assert.equal(window.DeckDeckTouch.contract, '1')
})

const failed = results.filter(result => !result.ok)
console.log(JSON.stringify({ total: results.length, failed: failed.length, results }, null, 2))
if (failed.length > 0) process.exit(1)
