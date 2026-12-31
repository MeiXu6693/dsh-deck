import assert from 'node:assert/strict'
import test from 'node:test'
import { readFile } from 'node:fs/promises'
import { join, resolve } from 'node:path'
import { pathToFileURL } from 'node:url'
import { inflateRawSync } from 'node:zlib'
import vm from 'node:vm'

const script = await readFile(new URL('../../app/src/main/assets/webshell/device-panel.js', import.meta.url), 'utf8')
const key = '__DECK_PANEL_KEY__'
function setup(fetch, main = true) {
  const listeners = {}
  const sent = []
  const port = { postMessage(raw) {
    assert.ok(raw.startsWith(key))
    sent.push(JSON.parse(raw.slice(key.length)))
  } }
  const window = { DeckDevicePanelPort: port,
    addEventListener(event, fn) { listeners[event] = fn },
  }
  window.top = main ? window : {}
  vm.runInNewContext(script, { window, fetch, btoa, performance, AbortController })
  return {
    panel: window.DeckDevicePanel, sent,
    click: isTrusted => listeners.click({ isTrusted }),
    window, listeners,
    respond: result => port.onmessage({ data: JSON.stringify(result) }),
  }
}

test('device actions require the main document and a fresh click', async () => {
  assert.equal(setup(null, false).panel, undefined)
  const page = setup(() => assert.fail('No session was selected'))
  assert.equal(page.panel.supportsAppLogs, true)
  page.click(false)
  await assert.rejects(page.panel.request('edit', {}))
  page.click(true)
  const submit = page.panel.request('submit', { message: 'fixture', files: [], session: '' })
  await assert.rejects(page.panel.request('submit', {}))
  assert.equal(page.sent.length, 1)
  await page.respond({ id: 1, value: { id: 'fixture-id' } })
  assert.equal((await submit).id, 'fixture-id')
})

test('real DSH export uses a single session and byte-exact, bounded pulls', async () => {
  const runtime = resolve(process.env.DECK_HARNESS_RUNTIME ?? import.meta.dirname)
  const module = join(runtime, 'node_modules/@deepseek-ai/dsh-session-log-export/lib/index.js')
  const { streamSessionLogZip, serializeSessionLog, SESSION_LOG_FILENAME } = await import(pathToFileURL(module))
  const header = { id: 'selected', version: 1, createdAt: 12345, isSeeded: false }
  const events = Array.from({ length: 1800 }, (_, index) => ({
    type: 'fixture', index, text: '保留空格  ' + crypto.randomUUID() + crypto.randomUUID(),
  }))
  const raw = serializeSessionLog(header, events)
  let calls = 0
  const page = setup(async (url, init) => {
    calls++
    assert.equal(url, '/api/session.export?sessionId=selected&includeDescendants=false')
    assert.equal(init.credentials, 'same-origin')
    assert.equal(init.redirect, 'error')
    return new Response(streamSessionLogZip({}, raw, header.id, false, 6, init.signal))
  })
  page.click(true)
  const pending = page.panel.request('submit', { session: header.id, files: [] })
  assert.equal(calls, 0)
  assert.equal(page.sent.shift().action, 'submit')
  const chunks = []
  for (let n = 0; n < 500; n++) {
    await page.respond({ id: 1, pull: true })
    const chunk = page.sent.shift()
    assert.equal(chunk.action, 'chunk')
    assert.ok(chunk.data.length <= 65536)
    assert.notEqual(chunk.data, '!')
    if (!chunk.data) break
    chunks.push(Buffer.from(chunk.data, 'base64'))
  }
  assert.equal(calls, 1)
  assert.ok(chunks.length > 1)
  const zip = Buffer.concat(chunks)
  const nameLength = zip.readUInt16LE(26)
  assert.equal(zip.subarray(30, 30 + nameLength).toString(), SESSION_LOG_FILENAME)
  const log = inflateRawSync(zip.subarray(30 + nameLength + zip.readUInt16LE(28)))
  assert.deepEqual(log, Buffer.from(raw))
  await page.respond({ id: 1, packed: true })
  await page.respond({ id: 1, value: { id: 'test' } })
  assert.equal((await pending).id, 'test')
})

test('a missing export fails without sending a partial report', async () => {
  const page = setup(async () => new Response('gone', { status: 404 }))
  page.click(true)
  const submit = page.panel.request('submit', { session: 'gone' })
  await page.respond({ id: 1, pull: true })
  assert.equal(page.sent.at(-1).data, '!')
  await page.respond({ id: 1, error: '无法导出' })
  await assert.rejects(submit, /无法导出/)
})

test('script errors are bounded, omit messages and URLs, and require app logs at submission', async () => {
  const page = setup()
  const error = { name: 'TypeError', message: 'Cannot read properties of private',
    stack: 'TypeError: private\n at fn (https://private/plugins/ui-settings-models.js?private:12:13)' }
  page.listeners.error({ target: page.window, error })
  page.listeners.unhandledrejection({ reason: error })
  page.listeners.error({ target: { tagName: 'SCRIPT', src: 'https://private/assets/secret.js' } })
  assert.equal(page.sent.length, 0)
  for (const appLogs of [false, true]) {
    page.click(true)
    const wait = page.panel.request('submit', { appLogs })
    const row = page.sent.at(-1)
    const entries = row.data.webErrors
    if (!appLogs) assert.equal(entries, undefined)
    else {
      assert.deepEqual(entries.map(e => e.entry), ['script models TypeError property models:12:13',
        'promise models TypeError property models:12:13', 'resource other Error unknown asset:0:0'])
      assert.doesNotMatch(JSON.stringify(entries), /private|https|secret/)
    }
    await page.respond({ id: row.id, value: {} })
    await wait
  }
  for (let lineno = 1; lineno <= 30; lineno++) page.listeners.error({ target: page.window, lineno })
  page.click(true)
  const wait = page.panel.request('submit', { appLogs: true })
  assert.equal(page.sent.at(-1).data.webErrors.length, 24)
  await page.respond({ id: page.sent.at(-1).id, value: {} })
  await wait
})
