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
  async oauthProviders() { return [{ displayName: 'Sample' }] }
  async loginAccount() { return { token: 'test' } }
  async accountMe() { return { account: { id: 'owner' } } }
  async registerDevice() { return { accessTokenExpiresAt: Date.now() + 60000 } }
  async deviceFor(id) { return { ...items.find(i => i.deviceId === id), role: 'host' } }
  async discoverHostGateway() { return 'https://test.invalid' }
  async deviceDirectory() { directories++; return { items } }
}
export const identityFingerprint = key => key
export { forget, hostsOf, readHosts, signOut, sourceFor, summaries } from './hosts.js'
export { OfficialConnection, officialAddress, siteFor } from './official.js'
let directHarness, activePhone, closedGrants = 0
export async function native(op, data) {
  if (directHarness) return directHarness(op, data)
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
  if (op === 'setup' && data.kind === 'login' && data.compact) {
    assert.deepEqual(data.hosts.map(h => h.name), ['A', 'B'])
    return { action: 'host', index: 1 }
  }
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
export { unused as default, unused as request, unused as server, unused as pairComputer }
export class AccountTwoFactorRequired extends Error { challenge = 'pending' }
export const orderedQrProviders = rows => rows
export const uuidV7 = () => 'new-account-device'
export const generateKeyPair = () => ({})
export const DSH_WEB_CAPABILITY = 'dsh.web.v1', DEFAULT_ADAPTIVE_CAPABILITIES = []
export const dshWebGrantSchema = { parse: value => value }
export class AdaptiveTransport { constructor() { calls.push('transport') } }
export class ClientSecureTransport {}
let closeCore, grants = 0
export class RemoteClientCore {
  onClose(handler) { closeCore = handler }
  async connect() {}
  async close() {}
  async negotiateSecureMessageLimit() {}
  async rpc(method) {
    if (method === 'harness.transport.describe') return { capabilities: [DSH_WEB_CAPABILITY, 'plugin.stream.v1'] }
    if (method === 'dsh.web.open') return { browserGrant: 'fixture-' + ++grants, expiresAt: Date.now() + 60000 }
    if (method !== 'dsh.web.close') throw Error(method)
    closedGrants++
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
  async open(_, host) {
    this.official = host.official
    this.ready = true
    activePhone = this
    calls.push(['phone', this.session])
    this.state(true)
  }
  close(reason) { calls.push(['close', this.session]); this.state(false, reason) }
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

// Drive the same close/activation race as the real bridge. A pending retry
// represents Android's timer or its wait for a usable network.
async function relay(t, closeAtCommit = false) {
  const client = new URL('./client.js?' + encodeURIComponent(t.name), import.meta.url).href
  const hooks = registerHooks({ resolve(id, context, next) {
    if (context.parentURL !== client || id === './policy.js') return next(id, context)
    return { url: import.meta.url, shortCircuit: true }
  } })
  const original = items[0]
  t.after(() => {
    items[0] = original
    hooks.deregister()
    directHarness = undefined
    delete globalThis.window
  })
  let command
  globalThis.window = { addEventListener(_, fn) {
    command = (command, session) => fn({ detail: { command, session } })
  } }
  const events = [], waits = []
  const args = op => events.filter(e => e.op === op).map(e => e.data)
  directHarness = async (op, data) => {
    events.push({ op, data })
    if (op === 'load') return { state: JSON.stringify({
      phoneSetupDone: true, identity: { deviceId: 'mobile' }, credentials: { accessTokenExpiresAt: Date.now() + 60000 },
      last: original, pins: { A: original.identityKey },
    }) }
    if (op === 'setup' && data.kind === 'web' && closeAtCommit) closeCore({ code: 'CONNECTION_REPLACED' })
    if (op === 'setup' && data.kind === 'hosts') return new Promise(() => {})
    if (op === 'retry') {
      const wait = Promise.withResolvers()
      waits.push(wait)
      return wait.promise
    }
    return true
  }
  await import(client)
  await flush()
  return { args, command, waits }
}

test('relay loss retries once quickly, backs off offline and renews only the checked host and session', async t => {
  const { args, command, waits } = await relay(t)
  command('session', 'alpha')
  await flush()
  const previous = closeCore
  previous({ code: 'TRANSPORT_CLOSED' })
  await flush()
  assert.equal(args('web.close')[0].interrupted, true)
  assert.equal(args('retry')[0].fast, true)
  assert.deepEqual(args('setup').map(s => s.kind), ['refresh', 'openingWeb', 'web'])
  items[0] = { ...items[0], online: false }
  waits[0].resolve('again')
  await flush()
  assert.equal(args('retry')[1].fast, false)
  assert.equal(args('retry')[1].problem, 'offline')
  assert.equal(args('web.open').length, 1)
  items[0] = { ...items[0], online: true }
  waits[1].resolve('again')
  await flush()
  const [first, second] = args('web.open')
  assert.notEqual(first.browserGrant, second.browserGrant)
  assert.equal(second.resume, 'alpha')
  assert.equal(args('authorize').length, 2)
  assert.deepEqual(args('authorize')[1], args('authorize')[0])
  assert.ok(args('connect').every(c => c.automatic))
  previous({ code: 'CONNECTION_REPLACED' })
  await flush()
  assert.equal(args('selection.clear').length, 0)
  assert.equal(args('web.close').length, 1)
  assert.equal(args('setup').at(-1).kind, 'web')
})

test('a terminal close while committing the page stops without a retry or another directory request', async t => {
  const initial = directories
  const { args, waits } = await relay(t, true)
  assert.equal(waits.length, 0)
  assert.equal(args('selection.clear').length, 1)
  assert.equal(args('setup').at(-1).problem, 'denied')
  assert.equal(directories, initial + 1)
})

test('changing the pinned identity during recovery cannot open another page', async t => {
  const { args, waits } = await relay(t)
  closeCore({ code: 'TRANSPORT_CLOSED' })
  await flush()
  items[0] = { ...items[0], identityKey: 'different' }
  waits[0].resolve('again')
  await flush()
  assert.equal(args('authorize').length, 1)
  assert.equal(args('web.open').length, 1)
  assert.equal(args('selection.clear').length, 1)
  assert.equal(args('setup').at(-1).problem, 'identity')
})

test('disconnect while offline discards a late retry wake-up', async t => {
  const { args, waits, command } = await relay(t)
  closeCore({ code: 'TRANSPORT_CLOSED' })
  await flush()
  command('recovery', 'disconnect')
  await flush()
  waits[0].resolve('again')
  await flush()
  assert.equal(args('web.open').length, 1)
  assert.equal(args('setup').at(-1).kind, 'hosts')
  assert.equal(JSON.parse(args('store').at(-1).value).last, undefined)
})

test('direct-only first run, rename, cold start, cancellation, retry and removal never use the Remote directory', async t => {
  const directoryBefore = directories
  const { randomBytes } = await import('node:crypto')
  const invitation = randomBytes(32).toString('base64url')
  const url = 'https://work.invalid:10456/dsh/'
  let storage, input, current, command, resume, prompt = true, disconnected = false, supportsPhone = true
  const openings = [], sheets = [], inventory = [], locations = [], steps = []
  const replies = []
  const errors = []
  async function run(id, extra = {}) {
    const client = new URL('./client.js?direct=' + id, import.meta.url).href
    const hooks = registerHooks({ resolve(source, context, next) {
      if (context.parentURL !== client || source === './policy.js') return next(source, context)
      return { url: import.meta.url, shortCircuit: true }
    } })
    globalThis.window = { addEventListener(type, listener) {
      if (type === 'deck-action') command = (name, session = '') => listener({ detail: { command: name, session } })
    } }
    directHarness = async (op, data) => {
      switch (op) {
        case 'load': return { state: storage, ...extra }
        case 'setup':
          current = data
          steps.push(data.kind)
          input = Promise.withResolvers()
          assert.notEqual(data.kind, 'phone', 'the native setup already handled phone and assistant choices')
          if (['login','hosts','scanner'].includes(data.kind)) return input.promise
          return
        case 'connect':
          sheets.push(data)
          return prompt
        case 'web.open':
          openings.push(data)
          return replies.shift() ?? true
        case 'store':
          storage = data.value
          assert.ok(!storage.includes(invitation) && !storage.includes('login=qr'))
          return
        case 'locations':
          locations.push(data)
          return resume?.shift() || null
        case 'official.request':
          inventory.push(data.method)
          if (data.method === 'phone' && !supportsPhone) return { status: 404 }
          return data.method === 'phone' ? { status: 200, value: 'phone.v1' } :
            { status: 200, value: { ok: true, value: [{ name: 'dsh-deck-bridge', installed: true,
              enabled: true, version: '0.6.16-dev.1', update: 'registry' }] } }
        case 'retry': return 'again'
        case 'web.supported': case 'online': case 'bundle': case 'foreground': return true
        case 'disconnect': disconnected = true; return
        case 'web.close': case 'signedIn': case 'select': case 'selection.clear':
        case 'connected': case 'phone.state': case 'rename': case 'notice': case 'official.forget': case 'returnLocal': return
        default: errors.push(op); throw Error(op)
      }
    }
    try { await import(client); await flush() } finally { hooks.deregister() }
  }
  t.after(() => { directHarness = undefined; delete globalThis.window })
  const respond = async obj => { input.resolve(obj); await flush(); await flush() }
  replies.push('used')
  await run('local-add', { fromLocal: true, manage: { action: 'manage' } })
  assert.equal(current.kind, 'login')
  await respond({ action: 'scan', code: url + '?login=qr#' + invitation })
  assert.equal(current.kind, 'login')
  assert.equal(current.problem, 'used')
  assert.equal(JSON.parse(storage).sites, undefined)
  for (const visit of ['cancel', 'closed']) {
    storage = undefined
    replies.push(visit)
    await run('first-browser-' + visit, { fromSetup: true })
    await respond({ action: 'scan', code: url + '?login=qr#' + invitation })
    const state = JSON.parse(storage)
    assert.equal(state.last, undefined)
    assert.equal(state.sites?.[0]?.root, visit === 'closed' ? url : undefined)
    assert.equal(current.kind, visit === 'closed' ? 'hosts' : 'login')
    assert.deepEqual(inventory, [])
  }
  storage = undefined
  openings.length = sheets.length = 0
  steps.length = 0
  await run('new', { fromSetup: true })
  assert.deepEqual(steps, ['login'])
  assert.equal(openings.length, 0)
  assert.equal(storage, undefined)
  assert.equal(current.kind, 'login')
  await respond({ action: 'scan', code: url + '?login=qr#' + invitation })
  assert.equal(current.kind, 'web')
  assert.equal(sheets[0].address, url)
  assert.equal(openings[0].ticket, invitation)
  assert.deepEqual(inventory, ['listBundles', 'phone'])
  const saved = JSON.parse(storage)
  assert.equal(saved.phoneSetupDone, true)
  assert.equal(steps.filter(step => step === 'phone').length, 0)
  assert.equal(saved.credentials, undefined)
  assert.equal(saved.sites.length, 1)
  assert.equal(saved.last.deviceId, saved.sites[0].deviceId)
  const id = saved.last.deviceId
  resume = [{ action: 'rename', name: 'Work', id }]
  command('location')
  await flush()
  assert.equal(JSON.parse(storage).sites[0].name, 'Work')
  assert.equal(locations.at(-1).current, id)
  const beforeCold = steps.length
  await run('cold')
  assert.deepEqual(steps.slice(beforeCold), ['openingWeb', 'web'])
  assert.equal(current.kind, 'web')
  assert.equal(steps.filter(step => step === 'phone').length, 0)
  assert.equal(sheets.at(-1).automatic, true)
  assert.equal(openings.at(-1).ticket, undefined)
  assert.equal(openings.at(-1).name, 'Work')
  command('session', 'session-a')
  await flush()
  const original = activePhone
  original.close('poll closed')
  await new Promise(done => setTimeout(done, 1120))
  assert.notEqual(activePhone, original)
  assert.equal(activePhone.session, 'session-a')
  assert.equal(openings.length, 2, 'a closed phone poll does not replace the Web session')
  replies.push('network',true)
  command('failed')
  await flush(); await flush()
  assert.equal(current.kind, 'web')
  assert.equal(openings.at(-1).resume, 'session-a')
  assert.equal(openings.at(-1).ticket, undefined)
  assert.equal(disconnected, true)
  prompt = false
  await run('cancel')
  assert.equal(current.kind, 'hosts')
  assert.equal(JSON.parse(storage).last, undefined)
  prompt = true
  await respond({ action: 'host', index: 0 })
  assert.equal(current.kind, 'web')
  command('disconnect')
  await flush()
  assert.equal(current.kind, 'hosts')
  assert.equal(JSON.parse(storage).last, undefined)
  await run('removed', { fromLocal: true, manage: { action: 'removeHost', id } })
  assert.equal(JSON.parse(storage).sites.length, 0)

  // A host-side installation can hot-load into the existing Web application.
  // It must not require a second login or a new active composer.
  storage = JSON.stringify(saved)
  supportsPhone = false
  activePhone = undefined
  await run('upgrade-in-place')
  command('session', 'active-before-upgrade')
  await flush()
  assert.equal(activePhone, undefined)
  const previous = openings.length
  supportsPhone = true
  inventory.length = 0
  command('pluginReady')
  command('pluginReady')
  await flush()
  assert.deepEqual(inventory, ['listBundles', 'phone'])
  assert.equal(activePhone.session, 'active-before-upgrade')
  assert.equal(openings.length, previous)
  assert.equal(directories, directoryBefore)
  assert.deepEqual(errors, [])
})

async function signInScreen(t) {
  const client = new URL('./client.js?' + encodeURIComponent(t.name), import.meta.url).href
  const hooks = registerHooks({ resolve(source, context, next) {
    if (context.parentURL !== client || source === './policy.js') return next(source, context)
    return { url: import.meta.url, shortCircuit: true }
  } })
  t.after(() => { directHarness = undefined; delete globalThis.window })
  globalThis.window = { addEventListener() {} }
  const lookups = [], screens = []
  t.mock.method(RemoteServerApi.prototype, 'oauthProviders', () => {
    const next = Promise.withResolvers()
    lookups.push(next)
    return next.promise
  })
  let input
  directHarness = async (op, data) => {
    if (op === 'load') return {}
    assert.equal(op, 'setup')
    screens.push(data)
    input?.resolve(null)
    if (data.kind === 'login') {
      input = Promise.withResolvers()
      return input.promise
    }
  }
  try { await import(client); await flush() } finally { hooks.deregister() }
  const choose = async action => { input.resolve({ action }); await flush() }
  await choose('account')
  return { lookups, screens, choose, page: () => screens.at(-1) }
}

test('sign-in methods retry in place and an empty provider list still allows password login', async t => {
  const { lookups, screens, choose, page } = await signInScreen(t)
  assert.equal(page().loading, true)
  lookups[0].reject(Error('offline'))
  await flush()
  assert.equal(page().problem, 'providers')
  assert.equal(page().retryMethods, true)
  await choose('retryMethods')
  assert.equal(lookups.length, 2)
  assert.equal(page().loading, true)
  assert.equal(page().problem, '')
  assert.equal(page().retryMethods, false)
  lookups[1].resolve([{ displayName: 'Sample' }])
  await flush()
  assert.deepEqual(page().providers, ['Sample'])
  assert.ok(screens.slice(1).every(p => p.kind === 'login' && !p.compact))
  await choose('back')
  assert.equal(page().compact, true)
  await choose('account')
  lookups[2].resolve([])
  await flush()
  assert.deepEqual(page().providers, [])
  assert.equal(page().loading, false)
  assert.equal(page().problem, '')
  assert.equal(page().retryMethods, false)
})

test('leaving a pending provider request ignores its late reply', async t => {
  const { lookups, choose, page } = await signInScreen(t)
  await choose('back')
  const entry = page()
  assert.equal(entry.compact, true)
  lookups[0].resolve([{ displayName: 'Late' }])
  await flush()
  assert.equal(page(), entry)
})

test('password errors and two-factor verification never wait for or yield to provider discovery', async t => {
  const { lookups, choose, page } = await signInScreen(t)
  const login = t.mock.method(RemoteServerApi.prototype, 'loginAccount', async () => {
    throw new AccountTwoFactorRequired()
  })
  login.mock.mockImplementationOnce(async () => { throw Error('rejected') })
  await choose('submit')
  assert.equal(page().problem, 'login')
  await choose('submit')
  const verification = page()
  assert.equal(verification.verification, true)
  assert.equal(verification.problem, '')
  lookups[0].reject(Error('offline'))
  await flush()
  assert.equal(page(), verification)
})

test('a paired host and a live official Web session survive a separate Remote account login and logout', async t => {
  const site = { deviceId: 'official', name: 'Web', root: 'https://web.invalid/', official: true }
  const pair = { ...items[1], identity: { deviceId: 'mobile-b' },
    credentials: { accessTokenExpiresAt: Date.now() + 60000 } }
  let saved = { sites: [site], pairs: [pair], pins: { B: pair.identityKey }, phoneSetupDone: true }
  let input, page, command, closed = 0
  const failures = []
  const client = new URL('./client.js?mixed', import.meta.url).href
  const hooks = registerHooks({ resolve(source, context, next) {
    if (context.parentURL !== client || source === './policy.js') return next(source, context)
    return { url: import.meta.url, shortCircuit: true }
  } })
  t.after(() => { directHarness = undefined; delete globalThis.window })
  globalThis.window = { addEventListener(_, listener) {
    command = name => listener({ detail: { command: name } })
  } }
  directHarness = async (op, data) => {
    switch (op) {
      case 'load': return { state: JSON.stringify(saved), target: site.deviceId, fromLocal: true }
      case 'store': saved = JSON.parse(data.value); return
      case 'locations': return { action: 'manage' }
      case 'web.close': closed++; return
      case 'setup':
        page = data
        if (data.kind === 'login') {
          input = Promise.withResolvers()
          return input.promise
        }
        return
      case 'official.request':
        return data.method === 'phone' ? { status: 200, value: 'phone.v1' } :
          { status: 200, value: { ok: true, value: [{ name: 'dsh-deck-bridge', installed: true, enabled: true }] } }
      case 'connect': case 'web.open': case 'web.supported': case 'online': case 'bundle':
      case 'foreground': case 'logout': return true
      case 'signedIn': case 'select': case 'connected': case 'presence': case 'notice':
      case 'phone.state': case 'rename': return
      default: failures.push(op); throw Error(op)
    }
  }
  try { await import(client); await flush() } finally { hooks.deregister() }
  const choose = async (action, fields = {}) => { input.resolve({ action, ...fields }); await flush(); await flush() }
  assert.equal(page.kind, 'web')
  command('location')
  await flush()
  assert.equal(page.kind, 'login')
  assert.equal(page.account, false)
  assert.equal(page.hosts.find(row => row.deviceId === 'B').paired, true)
  await choose('account')
  assert.deepEqual(page.providers, ['Sample'])
  await choose('submit')
  assert.equal(page.account, true)
  assert.equal(saved.identity.deviceId, 'new-account-device')
  assert.deepEqual(page.hosts.map(row => row.deviceId), ['official','A','B'])
  assert.equal(page.hosts[2].paired, true)
  assert.ok(page.hosts.every(row => !row.credentials && !row.identity))
  await choose('logout')
  assert.equal(page.account, false)
  assert.equal(saved.credentials, undefined)
  assert.deepEqual(page.hosts.map(row => row.deviceId), ['official','B'])
  assert.equal(saved.pairs[0].identity.deviceId, 'mobile-b')
  await choose('forgetHost', { id: 'B' })
  assert.equal(saved.pins.B, undefined)
  assert.equal(saved.pairs.length, 1)
  await choose('removeHost', { id: 'B' })
  assert.deepEqual(saved.pairs, [])
  assert.equal(saved.last.deviceId, site.deviceId)
  await choose('back')
  assert.equal(page.kind, 'web')
  assert.equal(closed, 0)
  assert.deepEqual(failures, [])
})

test('a temporary browser visit returns to the directory without phone activation or a retry', async t => {
  t.after(() => { directHarness = undefined; delete globalThis.window })
  globalThis.window = { addEventListener() {} }
  for (const official of [true, false]) for (const result of ['closed', 'cancel', 'network']) {
    const client = new URL('./client.js?browser=' + official + result, import.meta.url).href
    const site = { deviceId: 'web-00000000-0000-0000-0000-000000000001', name: 'work',
      official: true, root: 'https://work.invalid/', membershipId: 'https://work.invalid/' }
    const initial = official ? { sites: [site], pins: {}, last: site } : {
      identity: { deviceId: 'mobile' }, credentials: { accessTokenExpiresAt: Date.now() + 60000 },
      last: items[0], pins: { A: items[0].identityKey },
    }
    let stored = { ...initial, phoneSetupDone: true }
    const events = [], writes = [], choices = []
    let problem
    const hooks = registerHooks({ resolve(id, ctx, next) {
      if (ctx.parentURL !== client || id === './policy.js') return next(id, ctx)
      return { url: import.meta.url, shortCircuit: true }
    } })
    const before = calls.length
    const grants = closedGrants
    directHarness = async (op, data) => {
      events.push(op === 'setup' ? data.kind : op)
      switch (op) {
        case 'load': return { state: JSON.stringify(stored), browserOnly: true, target: initial.last.deviceId }
        case 'setup':
          if (data.kind === 'hosts') { problem = data.problem; return new Promise(() => {}) }
          return
        case 'connect': choices.push(data.automatic); return true
        case 'web.supported': return true
        case 'web.open': return result
        case 'store': stored = JSON.parse(data.value); writes.push(stored.last); return
        case 'retry': return new Promise(() => {})
      }
    }
    try {
      await import(client)
      await flush()
      await flush()
    } finally {
      hooks.deregister()
    }
    assert.equal(events.filter(op => op === 'web.open').length, 1)
    assert.equal(events.at(-1), 'hosts')
    assert.deepEqual(choices, [false])
    assert.equal(problem, result === 'network' ? (official ? 'directNetwork' : 'web') : '')
    assert.ok(writes.every(last => last === undefined))
    assert.equal(events.filter(op => op === 'web.close').length, 1)
    assert.equal(closedGrants - grants, official ? 0 : 1)
    assert(events.includes('web.close') && events.includes('disconnect') && events.includes('selection.clear'))
    assert(!events.some(op => ['web', 'connected', 'retry', 'phone.open', 'bundle', 'official.request'].includes(op)))
    assert(!calls.slice(before).some(op => typeof op === 'string' && op.startsWith('pluginManager/')))
    assert.equal(stored.last, undefined)
    if (official) assert.equal(stored.sites[0].root, site.root)
    else assert.equal(stored.pins.A, items[0].identityKey)
  }
})

test('an official browser login is saved on verified READY, before exit, without selecting it for recovery', async t => {
  const client = new URL('./client.js?browser-ready', import.meta.url).href
  const hooks = registerHooks({ resolve(id, ctx, next) {
    if (ctx.parentURL !== client || id === './policy.js') return next(id, ctx)
    return { url: import.meta.url, shortCircuit: true }
  } })
  t.after(() => { hooks.deregister(); directHarness = undefined; delete globalThis.window })
  const mount = 'https://work.invalid/dsh/'
  const ticket = (await import('node:crypto')).randomBytes(32).toString('base64url')
  const choice = Promise.withResolvers(), confirmation = Promise.withResolvers(), visit = Promise.withResolvers()
  const pages = [], writes = [], unexpected = []
  let opened, command
  globalThis.window = { addEventListener(name, listener) {
    if (name === 'deck-action') command = (session) => listener({ detail: { command: 'browserReady', session } })
  } }
  directHarness = async (op, data) => {
    switch (op) {
      case 'load': return { browserOnly: true, fromSetup: true }
      case 'setup':
        pages.push(data.kind)
        if (data.kind === 'login') return choice.promise
        if (data.kind === 'hosts') return new Promise(() => {})
        return
      case 'web.supported': return true
      case 'connect': return confirmation.promise
      case 'select': case 'selection.clear': case 'web.close': case 'disconnect': return
      case 'web.open': opened = data; return visit.promise
      case 'store': writes.push(data.value); return
      default: unexpected.push(op)
    }
  }
  await import(client)
  await flush()
  assert.deepEqual(pages, ['login'])
  choice.resolve({ action: 'scan', code: mount + '?login=qr#' + ticket })
  await flush()
  assert.deepEqual(pages, ['login'])
  assert.equal(opened, undefined)
  confirmation.resolve(true)
  await flush()
  assert.deepEqual(pages, ['login', 'openingWeb'])
  assert.equal(opened.fresh, true)
  assert.equal(opened.ticket, ticket)
  assert.equal(writes.length, 0)
  command('stale-visit')
  await flush()
  assert.equal(writes.length, 0)
  command(opened.deviceId)
  command(opened.deviceId)
  await flush()
  assert.equal(writes.length, 1)
  const stored = JSON.parse(writes[0])
  assert.equal(stored.sites.length, 1)
  assert.equal(stored.sites[0].root, mount)
  assert.equal(stored.sites[0].deviceId, opened.deviceId)
  assert.equal(stored.last, undefined)
  visit.resolve('closed')
  await flush()
  command(opened.deviceId)
  await flush()
  assert.deepEqual(pages, ['login', 'openingWeb', 'closing', 'hosts'])
  assert.deepEqual(JSON.parse(writes.at(-1)), stored)
  assert.ok(writes.every(value => !value.includes(ticket)))
  assert.deepEqual(unexpected, [])
})
