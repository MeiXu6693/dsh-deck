import test from 'node:test'
import assert from 'node:assert/strict'
import { readFile } from 'node:fs/promises'
import { runInNewContext } from 'node:vm'

const asset = name => readFile(new URL('../../app/src/main/assets/remote/' + name, import.meta.url), 'utf8')
const entry = 'https://remote.deck.invalid/index.html'
const boot = await asset('controller.js')

function controller({ href = entry, frame = false, listener } = {}) {
  const scripts = []
  const handlers = new Set()
  const window = {
    DeckRemote: listener,
    addEventListener: (name, fn) => { if (name === 'message') handlers.add(fn) },
    removeEventListener: (name, fn) => { if (name === 'message') handlers.delete(fn) },
  }
  window.top = frame ? {} : window
  const document = {
    createElement: tag => { assert.equal(tag, 'script'); return {} },
    head: { appendChild: script => scripts.push(script.src) },
  }
  const message = (port, values) => {
    for (const receive of handlers) receive({ isTrusted: true, data: 'DeckRemote', ports: [port], ...values })
  }
  runInNewContext(boot, { window, location: { href }, document, crypto, AbortSignal })
  return { scripts, handlers, window, message }
}

test('only the packaged top document can start the remote client', async () => {
  const html = await asset('index.html')
  assert.match(html, /script-src 'self'/)
  assert.match(html, /frame-src 'none'/)
  assert.deepEqual([...html.matchAll(/<script defer src="([^"]+)"/g)].map(m => m[1]), ['controller.js'])
  for (const options of [{ frame: true }, { href: entry + '?next=1' }, { href: 'https://host.invalid/index.html' }]) {
    for (const listener of [undefined, {}]) {
      const page = controller({ ...options, listener })
      page.message({})
      assert.deepEqual(page.scripts, [])
      assert.equal(page.handlers.size, 0)
    }
  }
})

test('an existing origin-scoped listener starts the client once and cannot be replaced', () => {
  const listener = {}
  const page = controller({ listener })
  page.message({})
  assert.equal(page.handlers.size, 0)
  assert.equal(page.window.DeckRemote, listener)
  assert.deepEqual(page.scripts, ['app.js'])
})

test('framework handoff waits for one trusted port, then starts the same client exactly once', () => {
  const page = controller()
  for (const event of [{ isTrusted: false }, { data: 'DeckSiteReply' }, { ports: [] }, { ports: [{}, {}] }]) {
    page.message({}, event)
  }
  assert.deepEqual(page.scripts, [])
  const port = {}
  page.message(port)
  page.message({})
  assert.equal(page.handlers.size, 0)
  assert.equal(page.window.DeckRemote, port)
  assert.deepEqual(page.scripts, ['app.js'])
})

test('legacy controller helpers keep secure UUIDs, cancellation and the upstream string operations', () => {
  const window = { DeckRemote: {} }
  window.top = window
  const context = {
    window, location: { href: entry },
    document: { createElement: () => ({}), head: { appendChild() {} } },
    crypto: { getRandomValues: bytes => crypto.getRandomValues(bytes) },
    AbortSignal: class {}, DOMException,
  }
  runInNewContext('delete Object.hasOwn; delete String.prototype.at; delete String.prototype.replaceAll', context)
  runInNewContext(boot, context)
  const id = context.crypto.randomUUID()
  assert.match(id, /^[a-f0-9]{8}-[a-f0-9]{4}-4[a-f0-9]{3}-[89ab][a-f0-9]{3}-[a-f0-9]{12}$/)
  assert.notEqual(id, context.crypto.randomUUID())
  assert.equal(runInNewContext("'+/='.replaceAll('+', '-').replaceAll('/', '_').replaceAll('=', '').at(-1)", context), '_')
  assert.equal(runInNewContext("Object.hasOwn(Object.create(null), 'value')", context), false)
  const signal = new context.AbortSignal()
  signal.throwIfAborted()
  signal.aborted = true
  assert.throws(() => signal.throwIfAborted(), { name: 'AbortError' })
  signal.reason = new Error('cancel')
  assert.throws(() => signal.throwIfAborted(), err => err === signal.reason)
})
