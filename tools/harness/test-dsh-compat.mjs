import assert from 'node:assert/strict'
import { getEventListeners } from 'node:events'
import { readFile } from 'node:fs/promises'
import test from 'node:test'
import vm from 'node:vm'

const asset = await readFile(new URL('../../app/src/main/assets/webshell/dsh-compat.js', import.meta.url), 'utf8')
const mount = 'https://host.invalid:10456/dsh/'

function page({ href = mount, frame = false, modern = false, boot = true, loading = false, css = [] } = {}) {
  const window = { structuredClone: modern ? structuredClone : undefined }
  window.top = frame ? {} : window
  const mark = () => Object.defineProperty(window, '__DSH_BOOT__', {
    get() { throw new Error('Boot data is private') },
  })
  if (boot) mark()
  const dataset = {}
  const document = { documentElement: { dataset }, readyState: loading ? 'loading' : 'complete' }
  let observer
  class MutationObserver {
    constructor(callback) { this.callback = callback }
    observe() { observer = this.callback }
    disconnect() { observer = undefined }
  }
  const CSS = { supports: name => !css.includes(name) }
  const matchMedia = () => ({ matches: !css.includes('range') })
  // Expose real signals without changing the test runner's platform methods.
  class Signal {
    static [Symbol.hasInstance](value) { return value instanceof AbortSignal }
    static any = modern ? AbortSignal.any : undefined
  }
  if (modern) Signal.prototype.throwIfAborted = AbortSignal.prototype.throwIfAborted
  class Address extends URL { static canParse = modern ? URL.canParse : undefined }
  const context = vm.createContext({
    location: { href }, window, URL: Address, AbortController, AbortSignal: Signal, DOMException, PerformanceMark,
    CSS, matchMedia, document, MutationObserver,
  })
  const run = code => vm.runInContext(code, context)
  if (!modern) run(`
    delete Promise.withResolvers
    delete Array.prototype.toSorted
    delete Array.prototype.toReversed
    delete Array.prototype.findLast
    delete Array.prototype.findLastIndex
  `)
  const install = () => run(`${asset}(${JSON.stringify(mount)})`)
  const methods = () => Array.from(run(`[
    Promise.withResolvers, AbortSignal.any, AbortSignal.prototype.throwIfAborted, window.structuredClone,
    Array.prototype.toSorted, Array.prototype.toReversed, Array.prototype.findLast, Array.prototype.findLastIndex, URL.canParse,
  ]`))
  return { install, run, methods, dataset, mark, observer: () => observer }
}

// Reproduce Chromium's old non-special URL shape on this page's private subclass.
function opaqueAddresses({ run }) {
  const Address = run('URL')
  for (const key of ['hostname', 'pathname']) {
    const field = Object.getOwnPropertyDescriptor(URL.prototype, key)
    Object.defineProperty(Address.prototype, key, {
      ...field,
      get() {
        if (!['dsh-resource:', 'other:'].includes(this.protocol)) return field.get.call(this)
        return key === 'hostname' ? '' : this.href.slice(this.protocol.length).split(/[?#]/)[0]
      },
    })
  }
  return Address
}

test('only the selected top document gets compatibility methods, including after a fragment change', () => {
  for (const options of [
    { frame: true }, { boot: false }, { href: 'https://login.invalid/dsh/' }, { href: 'https://host.invalid/dsh/' },
    { href: mount + 'sign-in' }, { href: mount + '?login=1' }, { href: mount + '__remote/session-bootstrap' },
  ]) {
    const { install, methods, dataset, observer } = page({ ...options, css: ['top', 'range'] })
    install()
    assert.ok(methods().every(method => method === undefined))
    assert.deepEqual(dataset, {})
    assert.equal(observer(), undefined)
  }
  const { install, methods } = page({ href: mount + '#settings' })
  install()
  assert.ok(methods().every(method => typeof method === 'function'))
  const installed = methods()
  install()
  assert.deepEqual(methods(), installed)
})

test('the host keeps every native implementation', () => {
  const { install, methods, dataset, observer } = page({ modern: true, loading: true, boot: false })
  const native = methods()
  install()
  assert.deepEqual(methods(), native)
  assert.deepEqual(dataset, {})
  assert.equal(observer(), undefined)
})

test('opaque DSH resources regain their provider and encoded path without replacing URL or its setters', () => {
  const fixture = page({ modern: true })
  const Address = opaqueAddresses(fixture)
  const before = Object.getOwnPropertyDescriptors(Address.prototype)
  const item = new Address('dsh-resource://device-pairing/requests?retry=2')
  assert.equal(item.hostname, '')
  assert.equal(item.pathname, '//device-pairing/requests')
  fixture.install()
  assert.equal(fixture.run('URL'), Address)
  assert.equal(item.hostname, 'device-pairing')
  assert.equal(item.pathname, '/requests')
  assert.equal(item.searchParams.get('retry'), '2')
  assert.equal(item.href, 'dsh-resource://device-pairing/requests?retry=2')
  for (const name of ['device-hub', 'file', 'plan', 'subagentchat', 'cua-session-apps', 'cua-app-icon']) {
    const address = new Address('dsh-resource://' + name + '/session/a%2Fb?q=x#L2')
    assert.equal(address.hostname, name)
    assert.equal(address.pathname, '/session/a%2Fb')
    assert.equal(address.origin, 'null')
  }
  const after = Object.getOwnPropertyDescriptors(Address.prototype)
  for (const key of ['hostname', 'pathname']) {
    assert.deepEqual({ ...after[key], get: before[key].get }, before[key])
  }
  fixture.install()
  assert.deepEqual(Object.getOwnPropertyDescriptors(Address.prototype), after)
  assert.deepEqual(fixture.dataset, {})
})

test('the resource fallback leaves web URLs, other schemes and non-provider authorities alone', () => {
  const fixture = page({ modern: true })
  const Address = opaqueAddresses(fixture)
  const addresses = [
    'http://127.0.0.1:4123//file/session', 'https://host.invalid/dsh/', 'other://device-hub/devices',
    'dsh-resource:///devices', 'dsh-resource://user@file/private', 'dsh-resource://file:12/session',
  ]
  const read = value => {
    const url = new Address(value)
    return [url.protocol, url.hostname, url.pathname, url.href, url.origin]
  }
  const originals = addresses.map(read)
  fixture.install()
  assert.deepEqual(addresses.map(read), originals)
  const url = new Address('dsh-resource://file/session/a')
  url.href = 'https://host.invalid/dsh/'
  url.hostname = 'new.invalid'
  url.pathname = '/other'
  assert.equal(url.href, 'https://new.invalid/other')
})

test('non-DSH documents and sites that already fixed resource parsing keep their own getters', () => {
  for (const options of [{ boot: false }, { frame: true }, { href: mount + 'login' }, { href: mount + '?login=1' }]) {
    const fixture = page({ modern: true, ...options })
    const Address = opaqueAddresses(fixture)
    const original = Object.getOwnPropertyDescriptors(Address.prototype)
    fixture.install()
    assert.deepEqual(Object.getOwnPropertyDescriptors(Address.prototype), original)
  }
  const fixture = page({ modern: true, boot: false, loading: true })
  const Address = opaqueAddresses(fixture)
  fixture.install()
  for (const key of ['hostname', 'pathname']) delete Address.prototype[key]
  fixture.mark()
  fixture.observer()()
  assert.equal(fixture.observer(), undefined)
  assert.equal(Object.hasOwn(Address.prototype, 'hostname'), false)
  assert.equal(Object.hasOwn(Address.prototype, 'pathname'), false)
})

test('a locked URL getter prevents partial patching without blocking other missing methods', () => {
  const fixture = page()
  const Address = opaqueAddresses(fixture)
  Object.defineProperty(Address.prototype, 'pathname', { configurable: false })
  const original = Object.getOwnPropertyDescriptors(Address.prototype)
  fixture.install()
  assert.deepEqual(Object.getOwnPropertyDescriptors(Address.prototype), original)
  assert.ok(fixture.methods().every(method => typeof method === 'function'))
})

test('only the missing layout capabilities are marked, independently of JS methods', () => {
  for (const [css, expected] of [
    [['position-area'], 'picker'], [['top'], 'menu'], [['height'], 'menuHeight'], [['range'], 'settings'],
    [['grid-template-columns'], 'modelGrid'], [['container-type'], 'modelRow'],
    [['top', 'position-area', 'range', 'height'], 'menu picker menuHeight settings'],
  ]) {
    const { install, methods, dataset } = page({ modern: true, css })
    const native = methods()
    install()
    assert.deepEqual(methods(), native)
    assert.equal(dataset.deckLayout, expected)
  }
})

test('a login form at the mount or a navigation during parsing cannot enable fallbacks', () => {
  for (const login of [true, false]) {
    const { install, run, mark, observer, methods, dataset } = page({ loading: true, boot: false, css: ['top'] })
    install()
    observer()()
    if (login) run('document.body = {}')
    else {
      run('location.href += "login"')
      mark()
    }
    observer()()
    assert.equal(observer(), undefined)
    assert.ok(methods().every(method => method === undefined))
    assert.deepEqual(dataset, {})
  }
})

test('a DSH head marker enables only methods still missing at that instant', () => {
  const { install, run, methods, mark, observer } = page({ loading: true, boot: false })
  install()
  assert.ok(methods().every(method => method === undefined))
  const supplied = run('Promise.withResolvers = () => 42')
  mark()
  observer()()
  assert.equal(observer(), undefined)
  assert.equal(methods()[0], supplied)
  assert.ok(methods().every(method => typeof method === 'function'))
})

test('boot and model requests resolve and reject independent deferred promises', async () => {
  const { install, run } = page()
  install()
  const first = run('class Request extends Promise {}\nRequest.withResolvers()')
  const second = run('Promise.withResolvers()')
  assert.ok(first.promise instanceof run('Request'))
  first.resolve(42)
  second.reject(new Error('cancelled'))
  await assert.rejects(second.promise, /cancelled/)
  assert.equal(await first.promise, 42)
})

test('stream lifetime uses the first abort reason and releases the surviving listener', () => {
  const { install, run } = page()
  install()
  const any = run('AbortSignal.any')
  const channel = new AbortController()
  const request = new AbortController()
  const check = run('AbortSignal.prototype.throwIfAborted')
  const stream = any([channel.signal, request.signal])
  check.call(stream)
  assert.equal(stream.aborted, false)
  request.abort('request')
  assert.equal(stream.reason, 'request')
  assert.throws(() => check.call(stream), reason => reason === 'request')
  assert.throws(() => check.call({ aborted: true }), { name: 'AbortError' })
  assert.equal(getEventListeners(channel.signal, 'abort').length, 0)
  channel.abort('channel')
  assert.equal(stream.reason, 'request')
  assert.equal(any([channel.signal, request.signal]).reason, 'channel')
  assert.equal(any([]).aborted, false)
  assert.throws(() => any([request.signal, {}]), { name: 'TypeError' })
})

test('model snapshots stay immutable and Markdown can distinguish file paths from URLs', () => {
  const { install, run } = page()
  install()
  const input = Object.freeze([12, 5, 7])
  const sort = run('Array.prototype.toSorted')
  assert.deepEqual(Array.from(sort.call(input, (a, b) => a - b)), [5, 7, 12])
  assert.deepEqual(Array.from(sort.call(input)), [12, 5, 7])
  assert.equal(run('Array.prototype.propertyIsEnumerable("toSorted")'), false)
  const canParse = run('URL.canParse')
  assert.equal(canParse('doc.md'), false)
  assert.equal(canParse('doc.md', mount), true)
  assert.equal(canParse(mount), true)
  assert.equal(canParse('https://['), false)
})

test('session activity and schedule arrays are read backwards into a dense copy', () => {
  const { install, run } = page()
  install()
  const reversed = run('Array.prototype.toReversed')
  const input = Object.freeze([1, , 3])
  const output = reversed.call(input)
  assert.deepEqual(Array.from(output), [3, undefined, 1])
  assert.equal(1 in output, true)
  assert.equal(1 in input, false)
  const read = []
  const items = { length: 2, get 0() { read.push(0) }, get 1() { read.push(1) } }
  reversed.call(items)
  assert.deepEqual(read, [1, 0])
  assert.equal(run('Array.prototype.propertyIsEnumerable("toReversed")'), false)
})

test('provider config is cloned without publishing an entry or silently transferring objects', () => {
  const { install, run } = page()
  install()
  const copy = run('window.structuredClone')
  const input = { first: new Map([['enabled', true]]) }
  input.second = input.first
  const count = performance.getEntriesByName('clone').length
  const result = copy(input)
  assert.notEqual(result.first, input.first)
  assert.equal(result.first, result.second)
  assert.equal(result.first.get('enabled'), true)
  assert.equal(copy(undefined), undefined)
  assert.throws(() => copy(input, { transfer: [new ArrayBuffer(1)] }), { name: 'DataCloneError' })
  assert.equal(performance.getEntriesByName('clone').length, count)
})

test('conversation search keeps original indexes and short circuits at the last match', () => {
  const { install, run } = page()
  install()
  const last = run('Array.prototype.findLast')
  const index = run('Array.prototype.findLastIndex')
  const turns = [2, 1, 4, 1]
  const visited = []
  assert.equal(last.call(turns, function (value, i, list) {
    assert.equal(list, turns)
    visited.push(i)
    return value > this.limit
  }, { limit: 1 }), 4)
  assert.deepEqual(visited, [3, 2])
  assert.equal(index.call(turns, value => value === 1), 3)
  assert.equal(index.call(turns, () => false), -1)
  assert.equal(last.call([], () => true), undefined)
})
