// dsh-deck-bridge 的单测：Deck 设置、原生权限调用和运行时通道切换。
//   node tools/harness/test-deck-bridge.mjs
import assert from 'node:assert/strict'
import { readFile } from 'node:fs/promises'
import vm from 'node:vm'

const source = await readFile(new URL('./plugins/dsh-deck-bridge/lib/client.js', import.meta.url), 'utf8')
const manifest = JSON.parse(await readFile(new URL('./plugins/dsh-deck-bridge/package.json', import.meta.url), 'utf8'))

function setup(options = {}) {
  const state = { registrations: [], elements: [], calls: [], requires: [] }
  const React = {
    createElement(type, props, ...children) {
      const flat = children.flat()
      const element = { type, props: props ?? {}, children: flat }
      if (flat.length > 0) element.props = { ...element.props, children: flat.length === 1 ? flat[0] : flat }
      state.elements.push(element)
      return element
    },
    useState(initial) {
      const value = typeof initial === 'function' ? initial() : initial
      return [value, () => {}]
    },
    useEffect() {},
  }
  // 原生组件库的替身：形状与真实 primitives 一致，只记录收到的 props。
  const primitives = {
    Button: (props) => React.createElement('button', {
      type: 'button', 'data-ui': 'button', variant: props.variant, size: props.size, onClick: props.onClick,
    }, props.children),
    Switch: (props) => React.createElement('button', {
      type: 'button', 'data-ui': 'switch', role: 'switch', 'aria-checked': props.checked,
      'aria-label': props.label, onClick: () => { props.onChange(!props.checked); },
    }),
    StateDot: (props) => React.createElement('span', {
      'aria-hidden': 'true', 'data-ui': 'state-dot', 'data-state': props.state,
    }),
    SegmentedControl: (props) => React.createElement('div', {
      'data-ui': 'segmented', 'data-value': props.value, disabled: props.disabled,
    }, props.options.map(option => React.createElement('button', {
      type: 'button', key: option.value, 'data-option': option.value,
      'aria-checked': option.value === props.value,
      onClick: () => { if (!props.disabled && option.value !== props.value) props.onChange(option.value); },
    }, option.label))),
    IconChevronRightOutlineRegular: () => React.createElement('span', { 'data-ui': 'chevron', 'aria-hidden': 'true' }),
  }
  const window = {
    __ModuleLoader__: { load(module) { state.factory = module.factory } },
    console: { error() {} },
    location: { reload() { state.reloaded = true } },
    // 分享弹窗只在这里挂监听；单测覆盖设置页，不打开任何 DOM。
    addEventListener() {},
    removeEventListener() {},
  }
  if (options.settings !== undefined) {
    window.DeckShellBridge = {
      getAppSettings: () => JSON.stringify(options.settings),
      ...options.bridge,
    }
  }
  const sandbox = {
    window, document: undefined,
    require(name) {
      state.requires.push(name)
      if (name === 'react') return React
      if (name === '@deepseek-ai/dsh-client-ui-primitives') return primitives
      throw new Error('unknown module ' + name)
    },
    Object, Array, JSON, console, setTimeout, clearTimeout, setInterval, clearInterval,
  }
  vm.runInNewContext(source, sandbox, { filename: 'dsh-deck-bridge/lib/client.js' })
  const module = state.factory(sandbox.require)
  const ctx = {
    slots: {
      inject(name, callback) { state.injected = name; callback() },
      register(spec, component) { state.registrations.push({ spec, component }) },
    },
  }
  module.apply(ctx)
  return { module, state, window }
}

function walk(node, parent, visit) {
  if (node === null || node === undefined || typeof node !== 'object') return
  visit(node, parent)
  for (const child of node.children ?? []) walk(child, node, visit)
}

/** 递归展开函数组件（原生 primitives 替身等），让断言看到真实 DOM 结构。 */
function render(element) {
  if (element === null || typeof element !== 'object') return element
  if (typeof element.type === 'function') return render(element.type(element.props))
  return { ...element, children: (element.children ?? []).map(render) }
}

function texts(node) {
  const out = []
  walk(node, null, (element) => {
    for (const child of element.children ?? []) if (typeof child === 'string') out.push(child)
  })
  return out
}

function find(tree, predicate) {
  let hit
  walk(tree, null, (element) => { if (hit === undefined && predicate(element)) hit = element })
  return hit
}

const ui = (name) => (element) => element.props['data-ui'] === name
const rowWith = (label) => (element) => element.props['data-deck-row'] === '' && texts(element).includes(label)

const results = []
function test(name, fn) {
  try { fn(); results.push({ ok: true, name }) }
  catch (error) { results.push({ ok: false, name, reason: error instanceof Error ? error.message : String(error) }) }
}

test('只注册一个 settings.section，nav 叫 Deck 设置', () => {
  const { state } = setup()
  assert.equal(state.injected, 'settings.section')
  assert.equal(state.registrations.length, 1)
  assert.equal(state.registrations[0].spec.name, 'settings.section')
  assert.equal(state.registrations[0].spec.id, 'app')
  assert.equal(state.registrations[0].spec.order, -100)
  assert.equal(state.registrations[0].spec.label(), 'Deck 设置')
})

test('不安装 DeckShellNav（导航归 dsh-deck-touch）', () => {
  const { window } = setup()
  assert.equal('DeckShellNav' in window, false)
  assert.equal('DeckDeckTouch' in window, false)
})

test('控件来自原生 primitives，不手写按钮/开关', () => {
  const { state } = setup()
  assert.ok(state.requires.includes('@deepseek-ai/dsh-client-ui-primitives'))
  for (const banned of ["999px", 'dsw-alias-switch-thumb', 'dsw-alias-state-warn-primary', 'dsw-alias-bg-module-platform']) {
    assert.equal(source.includes(banned), false, `不该再手写 ${banned}`)
  }
  assert.ok(source.includes('SegmentedControl'))
  assert.ok(manifest.dsh.client.inject.includes('@deepseek-ai/dsh-client-ui-settings'), '仍应声明设置页插件')
})

test('没有 DeckShellBridge 也能渲染成 Deck 设置', () => {
  const { state } = setup()
  const tree = render(state.registrations[0].component())
  assert.equal(tree.type, 'section')
  assert.equal(tree.props['aria-label'], 'Deck 设置')
  assert.equal(tree.props['data-deck-settings'], 'app')
})

const permissionGroups = [
  { title: '通知与后台任务', rows: [
    { key: 'notifications', title: '通知', detail: '接收任务进度', status: '已开启', enabled: true },
    { key: 'battery', title: '不限制电池用量', detail: '后台运行', status: '去开启', enabled: false },
  ] },
  { title: '手机预览与操控', rows: [
    { key: 'overlay', title: '悬浮窗', detail: '显示预览', status: '去开启', enabled: false },
    { key: 'accessibility', title: '无障碍', detail: '操作手机', status: '去开启', enabled: false },
    { key: 'phoneHelper', title: '手机助手', detail: '配置连接', status: '去设置', enabled: false },
  ] },
  { title: '按需权限', rows: [
    { key: 'microphone', title: '麦克风', detail: '语音输入', status: '去开启', enabled: false },
    { key: 'camera', title: '相机', detail: '拍照与扫码', status: '去开启', enabled: false },
    { key: 'notificationListener', title: '通知使用权', detail: '读取通知', status: '去开启', enabled: false },
  ] },
]

test('标题与分组存在（含版本通道）', () => {
  const { state } = setup({ settings: { host: { alive: true }, permissionGroups } })
  const tree = render(state.registrations[0].component())
  const labels = texts(tree)
  for (const label of ['Deck 设置', '连接', '通知与后台任务', '手机预览与操控', '按需权限', '能力', '诊断与关于', '版本通道']) {
    assert.ok(labels.includes(label), `缺少 ${label}`)
  }
  assert.ok(labels.includes('运行中'), 'host.alive 应显示运行中')
  assert.equal(labels.includes('任务面板'), false, '任务面板入口应已移除')
  assert.equal(source.includes("'openJobs'"), false, '不该再调用快捷面板')
})

test('每组最后一行去掉分隔线（对齐原生 settings column）', () => {
  const { state } = setup({ settings: { permissionGroups } })
  const tree = render(state.registrations[0].component())
  const byParent = new Map()
  walk(tree, null, (element, parent) => {
    if (element.props['data-deck-row'] !== '') return
    byParent.set(parent, [...(byParent.get(parent) ?? []), element])
  })
  assert.ok(byParent.size >= 5, `应至少有 5 组行，实际 ${byParent.size}`)
  for (const rows of byParent.values()) {
    rows.forEach((row, index) => {
      const border = row.props.style.borderBottom
      if (index === rows.length - 1) {
        assert.ok(border === undefined || border === 'none', `末行不该有分隔线：${border}`)
      } else {
        assert.equal(border, '0.5px solid var(--dsw-alias-border-l2)', `第 ${index + 1} 行分隔线不对`)
      }
    })
  }
})

test('连接状态用原生 StateDot 表达', () => {
  const { state } = setup({ settings: { host: { alive: true } } })
  const tree = render(state.registrations[0].component())
  const row = find(tree, rowWith('DSH 连接'))
  const dot = find(row, ui('state-dot'))
  assert.equal(dot.props['data-state'], 'done')
})

test('在 DSH 设置直接显示原生权限清单，按行调用对应权限', () => {
  const requested = []
  const { state } = setup({
    settings: { permissionGroups },
    bridge: {
      requestPermission: (key) => requested.push(key),
      openPermissionGuide: () => { throw new Error('The permissions list stays in DSH settings') },
    },
  })
  const tree = render(state.registrations[0].component())
  const permissions = permissionGroups.flatMap(group => group.rows)
  for (const permission of permissions) {
    const row = find(tree, rowWith(permission.title))
    assert.equal(row.type, 'button')
    assert.ok(texts(row).includes(permission.status))
    row.props.onClick()
  }
  assert.deepEqual(requested, permissions.map(permission => permission.key))
  assert.equal(find(find(tree, rowWith('通知')), ui('state-dot')).props['data-state'], 'done')
  assert.equal(find(tree, rowWith('权限设置')), undefined)
})

test('小窗自动消失是原生 Switch，切换不再整页刷新', () => {
  const calls = []
  const { state } = setup({ settings: { previewAutoHide: false }, bridge: { setPreviewAutoHide: (value) => calls.push(value) } })
  const tree = render(state.registrations[0].component())
  const toggle = find(tree, ui('switch'))
  assert.ok(toggle, '找不到开关')
  assert.equal(toggle.props['aria-checked'], false)
  assert.equal(toggle.props['aria-label'], '小窗自动消失')
  toggle.props.onClick()
  assert.deepEqual(calls, [true])
  assert.equal(state.reloaded, undefined, '不应再整页 reload')
})

test('运行时通道用原生 SegmentedControl 切换', () => {
  const calls = []
  const { state } = setup({
    settings: { updateChannel: 'latest', update: { phase: 'idle' } },
    bridge: { setUpdateChannel: (tag) => calls.push(tag) },
  })
  const tree = render(state.registrations[0].component())
  const segmented = find(tree, ui('segmented'))
  assert.ok(segmented, '找不到通道切换控件')
  assert.equal(segmented.props['data-value'], 'latest')
  const alpha = find(segmented, (element) => element.props['data-option'] === 'alpha')
  alpha.props.onClick()
  assert.deepEqual(calls, ['alpha'])
})

test('下载中显示进度且控件禁用', () => {
  const { state } = setup({
    settings: { updateChannel: 'alpha', update: { phase: 'downloading', received: 50, total: 100, version: '0.2.3-alpha.3' } },
  })
  const tree = render(state.registrations[0].component())
  const labels = texts(tree)
  assert.ok(labels.some(t => t.includes('正在下载') && t.includes('50%')), `缺少进度文案：${labels.filter(t => t.includes('下载'))}`)
  assert.equal(find(tree, ui('segmented')).props.disabled, true)
})

test('手机未连接时给「连接」按钮，已连接时只显示状态', () => {
  const calls = []
  const offline = setup({ settings: { phone: '未配对' }, bridge: { connectPhone: () => calls.push('connect') } })
  const offlineTree = render(offline.state.registrations[0].component())
  const button = find(offlineTree, (element) => ui('button')(element) && texts(element).includes('连接'))
  assert.ok(button, '找不到连接按钮')
  button.props.onClick()
  assert.deepEqual(calls, ['connect'])

  const online = setup({ settings: { phone: '运行中' } })
  const onlineTree = render(online.state.registrations[0].component())
  assert.equal(find(onlineTree, (element) => ui('button')(element) && texts(element).includes('连接')), undefined)
})

const failed = results.filter(result => !result.ok)
console.log(JSON.stringify({ total: results.length, failed: failed.length, results }, null, 2))
if (failed.length > 0) process.exit(1)
