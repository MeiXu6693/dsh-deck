// dsh-deck-bridge 的单测：只注册 APP 设置 section，不碰导航。
//   node tools/harness/test-deck-bridge.mjs
import assert from 'node:assert/strict'
import { readFile } from 'node:fs/promises'
import vm from 'node:vm'

const source = await readFile(new URL('../../app/src/main/assets/harness/plugins/dsh-deck-bridge/lib/client.js', import.meta.url), 'utf8')

function setup(options = {}) {
  const state = { registrations: [], elements: [] }
  const React = {
    createElement(type, props, ...children) {
      const element = { type, props: props ?? {}, children }
      state.elements.push(element)
      return element
    },
  }
  const window = {
    __ModuleLoader__: { load(module) { state.factory = module.factory } },
    console: { error() {} },
    location: { reload() { state.reloaded = true } },
  }
  if (options.settings !== undefined) {
    window.DeckShellBridge = { getAppSettings: () => JSON.stringify(options.settings) }
  }
  const sandbox = { window, document: {}, require() { return React }, Object, Array, JSON, console }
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

const results = []
function test(name, fn) {
  try { fn(); results.push({ ok: true, name }) }
  catch (error) { results.push({ ok: false, name, reason: error instanceof Error ? error.message : String(error) }) }
}

test('只注册一个 settings.section', () => {
  const { state } = setup()
  assert.equal(state.injected, 'settings.section')
  assert.equal(state.registrations.length, 1)
  assert.equal(state.registrations[0].spec.name, 'settings.section')
  assert.equal(state.registrations[0].spec.id, 'app')
  assert.equal(typeof state.registrations[0].component, 'function')
})

test('不安装 DeckShellNav（导航归 dsh-deck-touch）', () => {
  const { window } = setup()
  assert.equal('DeckShellNav' in window, false)
  assert.equal('DeckDeckTouch' in window, false)
})

test('没有 DeckShellBridge 也能渲染', () => {
  const { state } = setup()
  const tree = state.registrations[0].component()
  assert.equal(tree.type, 'div')
  assert.ok(state.elements.length > 0)
})

test('读取 APP 设置后标题与分组存在', () => {
  const { state } = setup({ settings: { host: { alive: true }, permissions: { camera: true } } })
  state.registrations[0].component()
  const texts = state.elements.filter(element => typeof element.children[0] === 'string').map(element => element.children[0])
  assert.ok(texts.includes('APP 设置'))
  assert.ok(texts.includes('连接'))
  assert.ok(texts.includes('权限'))
})

const failed = results.filter(result => !result.ok)
console.log(JSON.stringify({ total: results.length, failed: failed.length, results }, null, 2))
if (failed.length > 0) process.exit(1)
