import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import { test } from 'node:test'
import { runInNewContext } from 'node:vm'

const source = readFileSync(new URL('../../../app/src/gecko/assets/deck/background.js', import.meta.url), 'utf8')
const root = 'https://host.test/'
const controller = 'moz-extension://fixture/deck/controller.html'
const marker = '53f4dddc-35a2-47a2-81ce-6cd4e9533bc9'
const prepare = { op: 'prepare', root, marker, relay: true }
const sender = { url: controller, frameId: 0, tab: { id: 5 } }
const bootstrap = { requestId: '22', tabId: 5, url: root + '__remote/session-bootstrap', type: 'main_frame', method: 'GET' }

function background() {
  const handlers = {}
  const event = key => ({ addListener(listener) { handlers[key] = listener } })
  const browser = {
    tabs: { onRemoved: event('remove') },
    runtime: {
      getURL: path => 'moz-extension://fixture/' + path,
      onMessage: event('message'),
      sendNativeMessage: (app, request) => { handlers.sent = { app, ...request } }
    },
    webRequest: {
      onBeforeRequest: event('request'),
      onHeadersReceived: event('headers')
    },
    proxy: { onRequest: event('proxy') }
  }
  runInNewContext(source, { browser, URL, TextEncoder })
  return handlers
}

test('only the bundled top-level document can bind a remote tab, exactly once', async () => {
  const api = background()
  for (const wrong of [{ url: root }, { tab: null }, { frameId: 1 }]) {
    assert.equal(await api.message(prepare, { ...sender, ...wrong }), undefined)
  }
  for (const bad of ['http://host.test/', root + '?key', root + '#key', 'https://user@host.test/']) {
    assert.equal(await api.message({ ...prepare, root: bad }, sender), undefined)
  }
  assert.equal(await api.message(prepare, sender), true)
  assert.equal(await api.message(prepare, sender), undefined)
  for (const url of ['http://host.test/', 'https://host.test.evil/', root + 'x%2fy',
    'https://remote.deck.invalid/', 'wss://other.test/', 'https://user@host.test/']) {
    assert.equal(api.request({ tabId: 5, url })?.cancel, true)
    assert.equal(api.request({ tabId: 6, url }), undefined)
  }
  assert.equal(api.request({ tabId: 5, url: 'wss://host.test/ws' }), undefined)
  api.remove(5)
  assert.equal(api.request({ tabId: 5, url: 'https://other.test/' }), undefined)
})

test('one-use bootstrap discards server content, cookies and redirects', async () => {
  const api = background()
  await api.message(prepare, sender)
  assert.equal(api.request({ ...bootstrap, type: 'sub_frame' }).cancel, true)
  assert.equal(api.request({ ...bootstrap, method: 'POST' }).cancel, true)
  assert.equal(api.request(bootstrap), undefined)
  const headers = api.headers({ ...bootstrap, statusCode: 403, responseHeaders: [{ name: 'Set-Cookie' }] })
  assert.ok(!headers.responseHeaders.some(h => /cookie/i.test(h.name)))
  assert.ok(headers.responseHeaders.some(h => h.value.includes("form-action 'self'")))
  assert.ok(headers.responseHeaders.some(h => h.value.startsWith('text/plain')))
  const page = { ...sender, url: bootstrap.url }
  const ack = { op: 'bootstrap' }
  assert.equal(await api.message(ack, sender), undefined)
  assert.equal(await api.message(ack, { ...page, frameId: 1 }), undefined)
  assert.equal(await api.message(ack, page), marker)
  assert.equal(await api.message(ack, page), undefined)
  assert.equal(api.request(bootstrap).cancel, true)
  assert.equal(api.headers({ ...bootstrap, statusCode: 302 }).cancel, true)
})

test('official sign-in narrows to its mount and proxy lookups only receive hostnames', async () => {
  const api = background()
  const mount = root + 'dsh/'
  const other = { tabId: 5, url: 'https://id.test/start?q=input' }
  await api.message({ ...prepare, root: mount, relay: false }, sender)
  assert.equal(api.request(other), undefined)
  await api.message({ op: 'signedIn' }, { ...sender, url: other.url })
  assert.equal(api.request(other), undefined)
  await api.message({ op: 'signedIn' }, { ...sender, url: mount })
  assert.equal(api.request(other).cancel, true)
  assert.equal(api.request({ ...other, url: root + 'dsh2/' }).cancel, true)
  assert.equal(api.request({ ...other, url: mount + 'asset.js' }), undefined)
  await api.proxy({ url: 'http://127.0.0.1:1234/?key' })
  assert.equal(api.sent, undefined)
  await api.proxy(other)
  assert.deepEqual(api.sent, { app: 'deckProxy', host: 'id.test' })
})
