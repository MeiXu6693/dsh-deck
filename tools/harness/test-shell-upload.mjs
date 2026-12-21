import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import test from 'node:test'
import vm from 'node:vm'

const script = new vm.Script(readFileSync(new URL('../../app/src/main/assets/webshell/deck-shell.js', import.meta.url), 'utf8'))
const origin = 'http://127.0.0.1:41527'
function inject(window, baseURI = origin + '/') {
  window.location ??= { origin }
  window.top ??= window
  const install = script.runInNewContext({ window, document: { baseURI }, URL })
  install(origin, 'proof')
  return window.__DSH_FILE_UPLOAD__
}

test('WebView uploads preserve the DSH request, response and cancellation signal', async () => {
  const calls = []
  const response = {}
  const window = { fetch(url, init) { calls.push({ url, init }); return response } }
  const hook = inject(window)
  assert.equal(inject(window), hook)
  assert.equal(window.DeckShell, undefined)
  const options = { method: 'POST', body: new Uint8Array([42]), signal: new AbortController().signal }
  assert.equal(await hook.fetch('/upload', options), response)
  assert.equal(calls[0].url, origin + '/upload')
  assert.equal(calls[0].init.body, options.body)
  assert.equal(calls[0].init.signal, options.signal)
  assert.equal(calls[0].init.redirect, 'error')
  assert.equal(options.credentials, undefined)
})

test('a cross-origin base, URL or another local port cannot receive an upload', async () => {
  let calls = 0
  const fetch = () => { calls++ }
  for (const [path, base] of [
    ['https://other.invalid/upload'], ['//127.0.0.1:41528/upload'], ['relative', 'https://other.invalid/'],
  ]) {
    await assert.rejects(async () => inject({ fetch }, base).fetch(path, { method: 'POST' }))
  }
  assert.equal(calls, 0)
})

test('an existing host transport takes precedence', () => {
  const custom = {}
  assert.equal(inject({ __DSH_FILE_UPLOAD__: custom, fetch() {} }), custom)
  assert.equal(inject({}), undefined)
})

test('only the configured top frame gets a synchronous shell with an implicit host proof', () => {
  const calls = []
  const DeckNative = {
    readShareFile(...args) { calls.push(args); return 'result' },
    getAppSettings(...args) { calls.push(args); return '{}' },
  }
  for (const window of [{ top: {} }, { location: { origin: origin + '0' } }]) {
    inject(Object.assign(window, { DeckNative, fetch() {} }))
    assert.equal(window.DeckShellBridge, undefined)
    assert.equal(window.__DSH_FILE_UPLOAD__, undefined)
  }
  const window = { DeckNative }
  inject(window)
  assert.equal(window.DeckShellBridge.nonexistent, undefined)
  assert.equal(window.DeckShellBridge.getAppSettings(), '{}')
  assert.equal(window.DeckShellBridge.readShareFile('item', 4, 2, 1), 'result')
  assert.deepEqual(calls, [['proof'], ['proof', 'item', 4, 2, 1]])
})
