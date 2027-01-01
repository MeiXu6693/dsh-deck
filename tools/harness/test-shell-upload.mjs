import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import test from 'node:test'
import vm from 'node:vm'

const script = new vm.Script(readFileSync(new URL('../../app/src/main/assets/webshell/deck-shell.js', import.meta.url), 'utf8'))
const origin = 'http://127.0.0.1:41527'
function inject(window, baseURI = origin + '/') {
  window.location ??= { origin }
  window.top ??= window
  const install = script.runInNewContext({ window, document: { baseURI }, Element: window.Element, URL })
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

test('voice opt-in needs a matching switch and a fresh, trusted confirmation in the local dialog', () => {
  const calls = [], listeners = {}
  class Element {
    constructor(setting, confirm) { this.setting = setting; this.confirm = confirm }
    getAttribute(name) { return name === 'data-deck-setting' ? this.setting : this.confirm }
    closest(selector) {
      if (selector === '[data-deck-setting]') return this.setting ? this : null
      if (selector === '[data-deck-voice-confirm]') return this.confirm ? this : null
      return selector.includes('aria-modal') && this.confirm ? this : null
    }
  }
  const window = {
    Element, addEventListener(type, listener) { listeners[type] = listener },
    DeckNative: {
      requestVoiceSetting(...args) { calls.push(args); return true },
      previewWakeReply(...args) { calls.push(args); return true },
    },
  }
  inject(window)
  const click = (target, isTrusted = true) => {
    const event = { target, isTrusted, eventPhase: 1 }
    listeners.click(event)
    return event
  }
  const change = window.DeckShellBridge.requestVoiceSetting
  const toggle = new Element('vendorWake:on')
  const accept = new Element(null, 'vendorWake')
  assert.equal(change('vendorWake', true), false)
  click(toggle)
  assert.equal(change('vendorWake', true), false)
  click(accept, false)
  assert.equal(change('vendorWake', true), false)
  click(toggle)
  listeners['deck-update-background']()
  click(accept)
  assert.equal(change('vendorWake', true), false)
  click(toggle)
  click(accept).eventPhase = 0
  assert.equal(change('vendorWake', true), false)
  click(toggle)
  click(accept)
  assert.equal(change('voiceAutoSubmit', true), false)
  click(toggle)
  click(accept)
  assert.equal(change('vendorWake', true), true)
  assert.equal(change('vendorWake', true), false)
  click(new Element('vendorWake:off'))
  assert.equal(change('vendorWake', false), true)
  assert.deepEqual(calls, [['proof', 'vendorWake', true], ['proof', 'vendorWake', false]])
  click(new Element('lockedWake:on'))
  click(accept)
  assert.equal(change('lockedWake', true), false)
  click(new Element('lockedWake:on'))
  click(new Element(null, 'lockedWake'))
  assert.equal(change('lockedWake', true), true)
  click(new Element('lockedWake:off'))
  assert.equal(change('lockedWake', false), true)
  click(new Element('wakeReply:on'))
  assert.equal(change('wakeReply', true), false)
  click(new Element('wakeReply:on'))
  click(accept)
  assert.equal(change('wakeReply', true), false)
  click(new Element('wakeReply:on'))
  click(new Element(null, 'wakeReply'))
  assert.equal(change('wakeReply', true), true)
  assert.deepEqual(calls.at(-1), ['proof', 'wakeReply', true])
  click(new Element('wakeReply:off'))
  assert.equal(change('wakeReply', false), true)
  const preview = window.DeckShellBridge.previewWakeReply
  assert.equal(preview(), false)
  click(new Element('wakeReply:preview'), false)
  assert.equal(preview(), false)
  click(new Element('wakeReply:preview'))
  assert.equal(preview(), true)
  assert.equal(preview(), false)
  assert.deepEqual(calls.at(-1), ['proof'])
})
