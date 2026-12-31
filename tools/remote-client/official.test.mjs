import { test } from 'node:test'
import { readFile } from 'node:fs/promises'
import { runInNewContext } from 'node:vm'
import assert from 'node:assert/strict'
import { randomBytes, randomUUID } from 'node:crypto'
import { OfficialConnection, officialAddress, siteFor } from './official.js'

const temp = () => randomBytes(32).toString('base64url')
const origin = 'https://work.invalid:10456'
test('the QR invitation, process link and bare pairing address share one credential-free mount', () => {
  const key = temp()
  const root = origin + '/deep/'
  const address = officialAddress(root + '?login=qr#' + key)
  assert.equal(address.ticket, key)
  assert.equal(address.root, root)
  const site = siteFor(null, address)
  const login = { sites: [site] }
  assert.equal(JSON.stringify(site).includes(key), false)
  const fromLink = officialAddress(root + '?token=' + temp())
  assert.equal(siteFor(login, fromLink), site)
  assert.equal(siteFor(login, officialAddress(origin + '/deep', true)), site)
  assert.notEqual(siteFor(login, officialAddress(origin + '/', true)).deviceId, site.deviceId)
  assert.match(site.deviceId, /^web-[0-9a-f-]{36}$/)
  assert.equal(officialAddress('https://dsh.r2049.cn/pair#v1.' + key), undefined)
  assert.equal(officialAddress('{"type":"dsh.remote.pairing"}'), undefined)
})
test('a random QR URL, HTTP, userinfo, mixed credentials and ambiguous paths never enter WebView', () => {
  const key = temp()
  for (const text of [origin, 'http://work.invalid/', 'https://a@work.invalid/', 'https:///work.invalid/',
    'https://remote.deck.invalid/', origin + '/?login=qr#short', origin + '/?token=' + key + '&token=' + key,
    origin + '/?login=qr&token=' + key + '#' + key, origin + '/?token=' + key + '#foo',
    origin + '/?x=1', origin + '/x/../y/?token=' + key, origin + '/%5c/?token=' + key]) {
    assert.throws(() => officialAddress(text))
  }
  assert.throws(() => officialAddress(origin + '/?login=qr', true))
  assert.equal(officialAddress('file:///abc'), undefined)
})
test('initial installation is explicit, uses a fixed bundle, and reads back activation', async () => {
  for (const dev of [true, false]) {
    const seen = []
    let installed = false
    const core = new OfficialConnection(async (op, { method, args }) => {
      assert.equal(op, 'official.request')
      seen.push(method)
      let value
      if (method === 'listBundles') value = installed ? [{ name: 'dsh-deck-bridge', installed, enabled: true }] : []
      if (method === 'inspect') value = { status: 'accepted', kind: 'registry' }
      if (method === 'installBundle') {
        assert.equal(args.spec, dev ? 'dsh-deck-bridge@dev' : 'dsh-deck-bridge')
        assert.equal(args.options.enabled, true)
        installed = true
        value = { application: 'applied' }
      }
      return { status: 200, value: { ok: true, value } }
    }, 'test', new AbortController().signal)
    assert.equal(await core.setup(false, dev), 'ready')
    assert.deepEqual(seen, ['listBundles', 'inspect', 'installBundle', 'listBundles'])
    assert.equal(await core.setup(false, dev), 'ready')
    assert.equal(seen.filter(x => x === 'installBundle').length, 1)
  }
})
test('a denied, changed or already installed package never triggers another installation', async () => {
  const seen = []
  const row = { name: 'dsh-deck-bridge', enabled: false, installed: true }
  const core = new OfficialConnection(async (op, { method, args }) => {
    seen.push(method)
    if (method === 'listBundles') return { status: 200, value: { ok: true, value: [row] } }
    assert.deepEqual(args, { name: row.name, enabled: true })
    return { status: 403 }
  }, 'test', new AbortController().signal)
  assert.equal(await core.setup(false, true), 'changed')
  await assert.rejects(core.setup(true, true), { status: 403 })
  assert.deepEqual(seen, ['listBundles', 'listBundles', 'setBundleEnabled'])
})
test('official phone transport preserves split unicode and never replays after a switch', async () => {
  const c = new AbortController(), phone = new AbortController()
  let written = '', handle
  const calls = []
  const core = new OfficialConnection(async (op, req) => {
    const { op: action, data } = req.args
    calls.push(action)
    assert.equal(req.method, 'phone')
    if (handle) assert.equal(handle, req.handle)
    handle = req.handle
    if (action === 'write') written += data
    return { status: 200, value: action === 'read' ? 'ok\n' : '' }
  }, randomUUID(), c.signal)
  const stream = await core.openPhone(phone.signal)
  const line = 'a'.repeat(262143) + '🧭' + '甲乙\n'
  await stream.write(new TextEncoder().encode(line))
  assert.equal(written, line)
  assert.equal(new TextDecoder().decode(await stream.read()), 'ok\n')
  phone.abort()
  assert.equal(await stream.read(), null)
  c.abort()
  await assert.rejects(stream.write(new TextEncoder().encode('another\n')))
  assert.deepEqual(calls, ['open', 'write', 'write', 'read', 'close'])
})

test('only the original DSH document binds the browser request port, with or without a front login', async () => {
  // Exercise the same script that Android installs in the main document.
  const source = await readFile(new URL(
    '../../app/src/main/java/com/meixu6693/dshdeck/remote/OfficialDsh.kt', import.meta.url), 'utf8')
  const base = origin + '/dsh/'
  const template = source.split('private fun bridgeScript(')[1]
    .split('return """')[1].split('""".trimIndent()')[0]
  const code = template
    .replace('${JSONObject.quote(root.toString())}', JSON.stringify(base))
    .replace('$source', 'window.DeckSiteReply')
    .replaceAll('$topGuard', "window !== window.top || location.href.split('#')[0] !== base")
    .replaceAll('$handlerGuard', "location.href.split('#')[0] !== base || lifetime.signal.aborted")
    .replaceAll('$MAX_REPLY', '4194304')
    .replaceAll('$hello', "send(document.querySelector('dsh-device-pairing, #token-form, #qr-notice') ? 'login' : 'page');")
  const ticket = temp()
  const document = (href, login, frame = false, redirect = false) => {
    const messages = [], calls = []
    const location = { href }
    const port = { postMessage: value => messages.push(value) }
    const window = new EventTarget()
    window.top = frame ? {} : window
    window.DeckSiteReply = port
    window.fetch = async (url, init) => {
      calls.push({ url, init })
      if (url.endsWith('?login=qr')) return new Response(null, { status: 204 })
      if (url.includes('?token=')) return new Response('<html></html>')
      if (redirect) return { type: 'opaqueredirect', status: 0 }
      return Response.json({ ok: true })
    }
    runInNewContext(code, { window, location, document: { querySelector: () => login }, AbortController,
      setTimeout, clearTimeout })
    const send = (path, body, id = randomUUID()) => port.onmessage({
      data: JSON.stringify({ id, path, body, timeout: 1000 }),
    })
    return { window, port, location, messages, calls, send }
  }
  for (const blocked of [document('https://login.invalid/', true), document(origin + '/auth/', true),
    document(base, true, true), document(base + '?next=signin', true)]) {
    assert.equal(blocked.port.onmessage, undefined)
    assert.deepEqual(blocked.messages, [])
  }
  const login = document(base, true)
  assert.deepEqual(login.messages, ['login'])
  await login.send('?login=qr', ticket)
  assert.equal(login.calls[0].url, base + '?login=qr')
  assert.equal(login.calls[0].init.body, ticket)
  assert.equal(login.calls[0].init.redirect, 'error')
  assert.equal(JSON.parse(login.messages.at(-1)).status, 204)
  const link = document(base, true)
  await link.send('?token=' + ticket)
  assert.equal(link.calls[0].init.method, 'GET')
  assert.equal(link.calls[0].init.mode, 'same-origin')
  assert.equal(link.calls[0].init.redirect, 'follow')
  const app = document(base + '#session', false)
  assert.deepEqual(app.messages, ['page'])
  await app.send('api/remoteConnection/status', { args: {} })
  const { url, init } = app.calls[0]
  assert.equal(url, base + 'api/remoteConnection/status')
  assert.equal(init.credentials, 'same-origin')
  assert.equal(init.mode, 'same-origin')
  assert.equal(init.redirect, 'manual')
  assert.equal(init.referrerPolicy, 'no-referrer')
  assert.equal(JSON.parse(app.messages.at(-1)).reply.ok, true)
  app.window.dispatchEvent(new Event('pagehide'))
  await app.send('api/pluginManager/listBundles', {})
  assert.equal(app.calls.length, 1)
  const redirected = document(base, false, false, true)
  await redirected.send('api/pluginManager/listBundles', { args: {} })
  assert.equal(redirected.calls.length, 1)
  assert.equal(redirected.calls[0].url, base + 'api/pluginManager/listBundles')
  assert.equal(redirected.calls[0].init.redirect, 'manual')
  const failed = JSON.parse(redirected.messages.at(-1))
  assert.equal(failed.status, 401)
  assert.equal(failed.reply, undefined)

  // Forward-auth expired. Never forward or replay the write, even to the same origin.
  const expired = document(base, false, false, true)
  const id = randomUUID()
  await expired.send('api/pluginManager/updateBundle', { args: { name: 'dsh-deck-bridge' } }, id)
  assert.equal(expired.calls.length, 1)
  assert.equal(expired.calls[0].url, base + 'api/pluginManager/updateBundle')
  assert.equal(expired.calls[0].init.method, 'POST')
  assert.equal(expired.calls[0].init.redirect, 'manual')
  assert.equal(expired.messages.length, 2)
  assert.deepEqual(JSON.parse(expired.messages[1]), { id, status: 401 })

  // In the isolated browser the receiver is installed on the clean mount only.
  // No URL or site script controls which native port the browser receives.
  const offer = randomUUID()
  const portCode = source.split('private fun bindLoginPort(')[1]
    .split('val listener = """')[1].split('""".trimIndent()')[0]
    .replace('${JSONObject.quote(root.toString())}', JSON.stringify(base))
    .replace('${JSONObject.quote(offer)}', JSON.stringify(offer))
    .replace('$script', () => code.replace('window.DeckSiteReply', 'event.ports[0]'))
  const listen = (href, frame = false) => {
    const callbacks = new Map(), sent = [], requests = []
    const window = {
      addEventListener: (type, cb) => callbacks.set(type, cb),
      removeEventListener: type => callbacks.delete(type),
      fetch: async (url, init) => { requests.push({ url, init }); return new Response(null, { status: 204 }) },
    }
    window.top = frame ? {} : window
    const location = { href }
    const port = { postMessage: data => sent.push(data) }
    const installed = runInNewContext(portCode, { window, location,
      document: { querySelector: () => true }, AbortController, setTimeout, clearTimeout })
    const deliver = values => callbacks.get('message')?.({
      data: offer, isTrusted: true, ports: [port], ...values,
    })
    return { installed, port, deliver, sent, location, requests, callbacks }
  }
  for (const target of [listen(base, true), listen('https://auth.invalid/'), listen(base + 'extra/'),
    listen(base + '?token=test')]) {
    assert.equal(target.installed, false)
    target.deliver()
    assert.deepEqual(target.sent, [])
  }
  const moved = listen(base)
  moved.location.href = origin + '/elsewhere/'
  moved.deliver()
  assert.deepEqual(moved.sent, [])
  const clean = listen(base + '#session')
  assert.equal(clean.installed, true)
  for (const event of [{ isTrusted: false }, { data: 'DeckRemote' }, { data: 'DeckSiteReply' },
    { data: randomUUID() }, { ports: [] }]) clean.deliver(event)
  assert.deepEqual(clean.sent, [])
  clean.deliver()
  clean.deliver()
  assert.deepEqual(clean.sent, ['login'])
  const pay = () => clean.port.onmessage({
    data: JSON.stringify({ id: randomUUID(), path: '?login=qr', body: ticket, timeout: 1000 }),
  })
  await pay()
  assert.equal(clean.requests[0].init.redirect, 'error')
  assert.equal(clean.requests[0].init.mode, 'same-origin')
  assert.equal(clean.requests[0].init.body, ticket)
  clean.callbacks.get('pagehide')()
  await pay()
  assert.equal(clean.requests.length, 1)
})
