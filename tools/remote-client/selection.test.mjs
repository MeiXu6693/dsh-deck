import { test } from 'node:test'
import { registerHooks } from 'node:module'
import { setImmediate as flush } from 'node:timers/promises'
import assert from 'node:assert/strict'

// Run the actual screen transitions with a one-shot reply per Compose screen.
// Only the platform and upstream APIs are replaced. No network or device is used.
const items = ['A', 'B'].map(name => ({
  deviceId: name, name, identityKey: 'key-' + name, membershipId: 'member-' + name, online: true,
}))
const prompts = []
const calls = [], responses = [], jobs = []
let installed = '0.6.14-dev.12', target = '0.6.14-dev.14'
let versionFailure, keepOldVersion = false
let screen, answer = false, supported = true, directories = 0
export class RemoteServerApi {
  async deviceFor(id) { return { ...items.find(i => i.deviceId === id), role: 'host' } }
  async discoverHostGateway() { return 'https://test.invalid' }
  async deviceDirectory() { directories++; return { items } }
}
export const identityFingerprint = key => key
export async function native(op, data) {
  if (op === 'bundle' && data.job) {
    jobs.push(data.state)
    if (data.state === 'verifyTarget') return data.installed === installed && data.target === '0.6.14-dev.14'
    if (data.state === 'webUpdate' && !keepOldVersion) installed = data.target
  }
  if (op === 'plugin.checked') responses.push(data)
  if (op === 'retry' && calls.filter(v => v === 'transport').length > 2) return new Promise(() => {})
  if (op === 'web.open') calls.push(['web', data.resume])
  if (op === 'selection.clear') calls.push('cleared')
  if (op === 'load') return { state: JSON.stringify({
    phoneSetupDone: true, identity: { deviceId: 'mobile' }, credentials: { accessTokenExpiresAt: Date.now() + 60000 },
    last: items[0], pins: { A: items[0].identityKey },
  }) }
  if (op === 'setup' && data.kind === 'hosts') {
    screen = Promise.withResolvers()
    return screen.promise
  }
  if (op === 'web.supported') return supported
  if (op === 'connect') {
    prompts.push([data.host, data.automatic])
    return answer
  }
  if (op === 'locations') return { action: 'host', id: 'B' }
  return true
}

const unused = () => { throw Error('unexpected transport or login') }
export {
  unused as default, unused as request, unused as server, unused as pairComputer,
  unused as AccountTwoFactorRequired, unused as orderedQrProviders, unused as uuidV7,
  unused as generateKeyPair,
}
export const DSH_WEB_CAPABILITY = 'dsh.web.v1', DEFAULT_ADAPTIVE_CAPABILITIES = []
export const dshWebGrantSchema = { parse: value => value }
export class AdaptiveTransport { constructor() { calls.push('transport') } }
export class ClientSecureTransport {}
export class RemoteClientCore {
  onClose() {}
  async connect() {}
  async close() {}
  async negotiateSecureMessageLimit() {}
  async rpc(method) {
    if (method === 'harness.transport.describe') return { capabilities: [DSH_WEB_CAPABILITY, 'plugin.stream.v1'] }
    if (method === 'dsh.web.open') return { expiresAt: Date.now() + 60000 }
    if (method !== 'dsh.web.close') throw Error(method)
  }
}
export class RemoteTypertGateway {
  async call(method) {
    calls.push(method)
    if (method === 'pluginManager/listBundles') return [{
      name: 'dsh-deck-bridge', installed: true, enabled: true, version: installed, update: 'registry',
    }]
    if (method === 'pluginManager/listVersions') return versionFailure || {
      status: 'listed', installed, versions: [{ version: target, bundle: true }],
    }
    throw Error(method)
  }
}
export class Phone {
  constructor(session, state) { this.session = session; this.state = state }
  async open() { calls.push(['phone', this.session]); this.state(true) }
  close() { calls.push(['close', this.session]); this.state(false) }
}

test('a fresh host choice is accepted after cancelling, backgrounding or failing before selection', async t => {
  const client = new URL('./client.js', import.meta.url).href
  const hooks = registerHooks({
    resolve(id, context, next) {
      if (context.parentURL !== client || id === './policy.js') return next(id, context)
      return { url: import.meta.url, shortCircuit: true }
    },
  })
  t.after(() => hooks.deregister())
  globalThis.window = { addEventListener() {} }
  t.after(() => { delete globalThis.window })
  await import(client)
  await flush()
  assert.deepEqual(prompts, [['A', true]])
  async function choose(action, index) {
    const old = screen
    old.resolve({ action, index })
    await flush()
    assert.notEqual(screen, old, 'the host list must accept a new tap')
  }
  await choose('host', 1)
  await choose('host', 0)
  assert.equal(directories, 1, 'cancel does not require a network round trip')
  answer = 'background'
  await choose('host', 1)
  answer = false
  await choose('manage')
  supported = false
  await choose('host', 0)
  supported = true
  await choose('host', 0)
  assert.deepEqual(calls, ['cleared'], 'cancel clears the selection without opening a transport')
  assert.deepEqual(prompts.slice(1), [['B', false], ['A', false], ['B', false], ['B', false], ['A', false]])
})


test('web recovery restores the session and only the checked update can run once from DSH', async t => {
  calls.length = responses.length = 0
  answer = true
  const client = new URL('./client.js?online', import.meta.url).href
  const hooks = registerHooks({
    resolve(id, context, next) {
      if (context.parentURL !== client || id === './policy.js') return next(id, context)
      return { url: import.meta.url, shortCircuit: true }
    },
  })
  t.after(() => hooks.deregister())
  let send
  globalThis.window = { addEventListener(_, fn) {
    send = (command, session) => fn({ detail: { command, session } })
  } }
  t.after(() => { delete globalThis.window })
  await import(client)
  await flush()
  send('session', 'alpha')
  await flush()
  const id = '01234567-0123-0123-0123-012345678901'
  send('checkPlugin', id)
  await flush()
  assert.deepEqual(responses, [{ job: id, state: 'checked', ok: true,
    installed: '0.6.14-dev.12', target: '0.6.14-dev.14' }])
  assert.ok(!calls.includes('pluginManager/updateBundle'))
  send('failed')
  await flush()
  send('session', 'alpha')
  await flush()
  assert.deepEqual(calls.filter(Array.isArray), [
    ['web', undefined], ['phone', 'alpha'], ['close', 'alpha'], ['web', 'alpha'], ['phone', 'alpha'],
  ])
  assert.ok(!calls.includes('cleared'))

  // An old menu action cannot submit an update outside the DSH update job.
  const before = calls.length
  send('update')
  await flush()
  assert.equal(calls.length, before)
  target = '0.6.14-dev.15'
  send('update', id)
  await flush()
  assert.deepEqual(jobs, ['webAvailable', 'verifyTarget'])
  assert.equal(installed, '0.6.14-dev.12')
  jobs.length = 0
  target = '0.6.14-dev.14'
  versionFailure = { status: 'refused', problem: 'network', reason: 'pnpm view timed out after 20000ms' }
  send('update', id)
  await flush()
  assert.deepEqual(jobs, ['versionTimeout'])
  assert.equal(installed, '0.6.14-dev.12')
  jobs.length = 0
  versionFailure = undefined
  keepOldVersion = true
  send('update', id)
  await flush()
  assert.deepEqual(jobs, ['webAvailable', 'verifyTarget', 'webUpdate', 'unchanged'])
  assert.equal(installed, '0.6.14-dev.12')
  jobs.length = 0
  keepOldVersion = false
  send('update', id)
  await flush()
  assert.deepEqual(jobs, ['webAvailable', 'verifyTarget', 'webUpdate', 'updated'])
  assert.equal(installed, target)
  assert.ok(!calls.includes('pluginManager/updateBundle'))
  assert.ok(!calls.includes('cleared'))
})
