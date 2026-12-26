import { native, request, server } from './network.js'
import { Phone } from './phone.js'
import { pairComputer } from './pairing.js'
import qrcode from 'qrcode-generator'
import { RemoteServerApi, AccountTwoFactorRequired } from '@source/app-core/src/services/api.ts'
import { orderedQrProviders } from '@source/plugin/src/client/login.ts'
import { uuidV7 } from '@source/plugin/src/ids.ts'
import { ClientSecureTransport } from '@source/plugin/src/client-secure-transport.ts'
import { generateKeyPair, identityFingerprint } from '@ds-harness-remote/crypto'
import { AdaptiveTransport, DEFAULT_ADAPTIVE_CAPABILITIES } from '@ds-harness-remote/webrtc'
import { RemoteClientCore, RemoteTypertGateway } from '@ds-harness-remote/client-core'
import { dshWebGrantSchema, DSH_WEB_CAPABILITY } from '@ds-harness-remote/protocol'

const api = token => new RemoteServerApi(server, token, request, 20000)
const notice = text => native('notice', { text }).catch(() => {})
let login, epoch = 0, link, phone, refresh
const current = n => n === epoch
function save(value) { return native('store', { value: JSON.stringify(value) }) }

// The packaged client owns authentication. Compose receives only display data and
// returns one choice through the existing main-frame message port.
function show(kind, fields = {}) { return native('setup', { kind, ...fields }) }
function begin(kind) {
  void show(kind)
  return ++epoch
}

async function loginPage(problem = '') {
  const n = ++epoch
  let providers = []
  let challenge
  const ask = (loading = false) => show('login', {
    providers: providers.map(p => p.displayName), verification: Boolean(challenge), problem, loading,
  })
  // Password login remains available while the server lists enabled providers.
  const listing = api().oauthProviders().then(items => orderedQrProviders(items, 'zhihu')).catch(() => [])
  const pending = ask(true)
  const first = await Promise.race([pending, listing])
  if (!current(n)) return
  if (Array.isArray(first)) {
    providers = first
    if (!providers.length && !problem) problem = 'providers'
  }
  let action = Array.isArray(first) ? await ask() : first
  while (current(n) && action) {
    if (action.action === 'scan') return scan(action.code)
    if (action.action === 'back') return loginPage()
    if (action.action === 'provider') return oauth(providers[action.index])
    await show('auth')
    if (!current(n)) return
    try {
      const info = challenge ? await api().verifyAccountLogin(challenge, action.secret)
        : await api().loginAccount(action.email, action.secret)
      return await enroll(n, info.token)
    } catch (error) {
      if (!current(n)) return
      if (error instanceof AccountTwoFactorRequired) {
        challenge = error.challenge
        problem = ''
      } else problem = 'login'
      providers = await listing
      if (current(n)) action = await ask()
    }
  }
}

async function enroll(n, token) {
  if (!current(n)) return
  await show('auth')
  const { account } = await api().accountMe(token)
  if (!current(n)) return
  const identity = { deviceId: uuidV7(), name: 'Deck', platform: 'android', ...generateKeyPair() }
  const credentials = await api().registerDevice(identity, token)
  if (!current(n)) return
  const value = { account, identity, credentials, pins: {} }
  await save(value)
  if (!current(n)) return
  login = value
  await afterLogin()
}

async function scan(text, resume) {
  const n = ++epoch
  let result
  try {
    result = await pairComputer({ text, resume, login, save, show, active: () => current(n) })
  } catch (error) {
    if (!current(n)) return
    const problem = error.message === 'cancel' ? '' :
      ['invalid', 'used', 'conflict', 'required'].includes(error.message) ? error.message : 'pair'
    if (login) return directory(undefined, problem)
    return loginPage(problem)
  }
  if (!current(n)) return
  login = result.value
  await afterLogin({ target: result.target })
}

async function afterLogin(entry) {
  await native('signedIn')
  // Also cover devices enrolled by a previous build that skipped the helper page.
  if (!login.phoneSetupDone) {
    const n = ++epoch
    const result = await show('phone')
    if (!current(n) || result?.action !== 'continue') return
    login.phoneSetupDone = true
    await save(login)
    if (!current(n)) return
  }
  await directory(entry)
}

function drawQr(data) {
  const qr = qrcode(0, 'M')
  qr.addData(data)
  qr.make()
  const canvas = document.createElement('canvas'), size = qr.getModuleCount(), cell = 6
  canvas.width = canvas.height = (size + 8) * cell
  const ctx = canvas.getContext('2d')
  ctx.fillStyle = 'white'
  ctx.fillRect(0, 0, canvas.width, canvas.height)
  ctx.fillStyle = 'black'
  for (let i = 0; i < size; i++) for (let j = 0; j < size; j++) {
    if (qr.isDark(i, j)) ctx.fillRect((j + 4) * cell, (i + 4) * cell, cell, cell)
  }
  return canvas.toDataURL('image/png').split(',')[1]
}
async function oauth(provider) {
  const n = begin('auth')
  try {
    const qr = await api().startOAuthQrLogin(provider)
    if (!current(n)) return
    void show('oauth', { provider: provider.displayName, image: drawQr(qr.scanUrl), url: qr.scanUrl })
      .then(action => { if (current(n) && action?.action === 'back') return loginPage() })
    const end = Date.now() + qr.expiresIn * 1000
    while (current(n) && Date.now() < end) {
      await new Promise(resolve => setTimeout(resolve, 2000))
      if (!current(n) || !await native('foreground') || !current(n)) continue
      const result = await api().pollOAuthQrLogin(qr.qrId)
      if (result.status === 'expired') break
      if (result.status === 'complete') return await enroll(n, result.token)
    }
  } catch { /* Return to the provider list without exposing the authorization URL. */ }
  if (current(n)) await loginPage('qr')
}

async function access() {
  const state = login
  if (state.credentials.accessTokenExpiresAt > Date.now() + 30000) return state.credentials.accessToken
  if (!refresh) refresh = (async () => {
    const credentials = await api().refreshToken(state.identity.deviceId, state.credentials.refreshToken)
    if (login !== state) throw Error()
    state.credentials = credentials
    await save(state)
    return credentials.accessToken
  })().finally(() => { refresh = undefined })
  return refresh
}

function summaries(items) {
  return items.map(({ deviceId, name, online }) => ({ deviceId, name, online }))
}
function showHosts(items, problem = '') {
  const n = epoch
  const hosts = summaries(items)
  void show('hosts', { hosts, problem }).then(async action => {
    if (!current(n) || !action || switching || link) return
    if (action.action === 'scan') return scan(action.code)
    if (action.action === 'refresh') return directory()
    if (action.action === 'skip') {
      if (login?.last) { delete login.last; await save(login) }
      if (current(n)) await native('skip')
      return
    }
    if (action.action === 'logout') {
      if (!await native('forget')) return showHosts(items, problem)
      login = undefined
      return loginPage()
    }
    const host = items[action.index]
    if (action.action === 'host' && host?.online) return connect(host)
    return showHosts(items, problem)
  }).catch(() => { if (current(n)) showHosts(items, 'network') })
}

async function directory(entry, problem = '') {
  const n = begin('refresh')
  try {
    const { items } = await api(await access()).deviceDirectory()
    if (!current(n)) return
    login.hosts = summaries(items)
    await save(login)
    if (!current(n)) return
    if (entry?.picker) {
      showHosts(items, problem)
      return await pickLocation()
    }
    const automatic = entry && !entry.fromLocal && !entry.fromSetup && !entry.target && login.last
    const target = automatic ? login.last.deviceId : entry?.target
    const host = items.find(item => item.deviceId === target)
    if (!host?.online) return showHosts(items, problem)
    if (automatic && (login.pins[target] !== host.identityKey || login.last.membershipId !== host.membershipId)) {
      return showHosts(items, 'identity')
    }
    await connect(host, { automatic: Boolean(automatic), fromLocal: entry.fromLocal })
  } catch (e) {
    if (current(n)) showHosts([], e.status === 401 ? 'expired' : 'network')
  }
}
// This page handles only the authenticated Remote connection. The host renders
// its own DSH Web application in an isolated WebView with no DeckRemote port.
let switching = false

async function disconnect() {
  const old = link
  link = undefined
  phone?.close()
  old?.controller.abort()
  await native('web.close').catch(() => {})
  if (old?.requested) {
    await old.core.rpc('dsh.web.close', {}, undefined, { timeoutMs: 4000 }).catch(() => {})
  }
  await old?.core?.close().catch(() => {})
  await native('disconnect')
}

async function leave(local, problem = '') {
  if (local && link && !await native('switch.confirm')) return
  ++epoch
  if (!problem && login) {
    delete login.last
    await save(login).catch(() => {})
  }
  await show('loading')
  await disconnect()
  if (local) return native('local')
  await directory(undefined, problem)
}

async function pickLocation() {
  if (switching || !login) return
  const previous = link, n = epoch
  const result = await native('locations', { hosts: login.hosts || [], current: link?.host.deviceId || '' })
  if (!result || !current(n) || previous !== link) return
  if (result === 'local') return leave(true)
  const { items } = await api(await access()).deviceDirectory()
  if (!current(n) || previous !== link) return
  login.hosts = summaries(items)
  await save(login)
  const target = items.find(host => host.deviceId === result)
  if (!target?.online) return notice('目标主机已离线，请稍后重试。')
  if (current(n)) await connect(target)
}

async function connect(host, { automatic = false, fromLocal = false } = {}) {
  if (switching || host.deviceId === link?.host.deviceId) return
  switching = true
  const previous = link
  const l = { host, controller: new AbortController() }
  const { signal } = l.controller
  const n = ++epoch
  let stage = 'connect'
  try {
    if (!previous) await show('loading')
    if (!await native('web.supported')) throw Error('profile')
    const token = await access()
    const peer = await api(token).deviceFor(host.deviceId, signal)
    const pin = login.pins[host.deviceId]
    if (peer.deviceId !== host.deviceId || peer.role !== 'host' || peer.membershipId !== host.membershipId ||
        peer.identityKey !== host.identityKey || (pin && pin !== peer.identityKey)) throw Error('identity')
    const gateway = await api(token).discoverHostGateway(host.deviceId)
    if (!current(n) || previous !== link) return
    if (!await native('connect', { host: host.name, fingerprint: identityFingerprint(peer.identityKey), gateway, automatic })) {
      if (automatic) { delete login.last; await save(login) }
      if (fromLocal) return await native('returnLocal')
      if (!previous && current(n)) return await directory()
      return
    }
    if (!current(n) || previous !== link) return
    await show('openingWeb')
    if (previous) await disconnect()
    if (!current(n)) return
    link = l
    await native('authorize')
    const identity = login.identity
    const transport = new AdaptiveTransport(gateway.replace(/^https:/, 'wss:') + '/ws/v1/connect', {
      role: 'client', deviceId: identity.deviceId, accessToken: token, targetDeviceId: host.deviceId,
      capabilities: [...DEFAULT_ADAPTIVE_CAPABILITIES, 'gateway.discovery.v1'],
      forceRelay: true, preferredTransports: ['relay'], signal, refreshAccessToken: access,
    })
    const secure = new ClientSecureTransport(transport, identity, { deviceId: host.deviceId, publicKey: peer.identityKey })
    const core = l.core = new RemoteClientCore(secure, 60000)
    core.onClose(() => {
      if (link === l) void leave(false, 'lost')
    })
    await core.connect()
    signal.throwIfAborted()
    login.pins[host.deviceId] = peer.identityKey
    await save(login)
    await core.negotiateSecureMessageLimit(signal)
    const info = await core.rpc('harness.transport.describe', {}, signal)
    if (!Array.isArray(info?.capabilities) || !info.capabilities.includes(DSH_WEB_CAPABILITY)) {
      throw Error('unsupported')
    }
    l.canControl = info.capabilities.includes('plugin.stream.v1')
    // Only the built-in DSH Web app. No port, LAN handoff or plaintext fallback.
    stage = 'service'
    l.requested = true
    const grant = dshWebGrantSchema.parse(await core.rpc('dsh.web.open', {}, signal, { timeoutMs: 45000 }))
    signal.throwIfAborted()
    stage = 'web'
    if (grant.expiresAt <= Date.now() || !await native('web.open', {
      ...grant, name: host.name, controls: l.canControl,
    })) throw Error('web')
    signal.throwIfAborted()
    login.last = { deviceId: host.deviceId, membershipId: host.membershipId }
    await save(login)
    signal.throwIfAborted()
    await native('connected', { name: host.name })
    signal.throwIfAborted()
    await show('web')
    void deckPlugin(l).catch(() => {})
  } catch (error) {
    if (!current(n)) return
    if (previous && link === previous) return notice('切换失败。请核对主机身份和网络，当前连接已保留。')
    if (link === l) await disconnect()
    if (automatic) { delete login.last; await save(login).catch(() => {}) }
    const problem = ['identity', 'unsupported', 'profile'].includes(error.message) ? error.message :
      error.code === 'RATE_LIMITED' ? 'limit' : error.code === 'FEATURE_NOT_SUPPORTED' ? 'unsupported' : stage
    if (current(n)) await directory(undefined, problem)
  } finally {
    switching = false
  }
}

// The upstream Gateway exposes inventory and upgrades, not first installs.
// Use the same authenticated parent as the phone stream. Never run commands,
// install arbitrary names, or grant the plugin a stream from a web page.
const bundleName = 'dsh-deck-bridge'
const versionText = v => typeof v === 'string' && /^\d+\.\d+\.\d+(?:-[a-zA-Z0-9.-]+)?$/.test(v) && v.length <= 64
async function deckPlugin(l, update = false) {
  if (!l || l !== link) return
  if (l.checking) {
    if (update) notice('正在检查主机插件，请稍候。')
    return
  }
  l.checking = true
  if (update) notice('正在检查主机上的 Android Use…')
  const { signal } = l.controller
  const gateway = new RemoteTypertGateway(l.core)
  // Match HarnessAlphaClient.callValue for hosts wrapping Typert results.
  const call = async (method, args, timeoutMs = 15000) => {
    const value = await gateway.call('pluginManager/' + method, { args }, signal, { timeoutMs })
    if (value?.ok === false) throw Error()
    return value?.ok === true ? value.value : value
  }
  const report = (state, fields = {}) => {
    if (link !== l || signal.aborted) return false
    if (!update && state !== 'ready' && login.pluginHint?.[l.host.deviceId] === state) return false
    return native('bundle', { state, manual: update, ...fields }).then(async delivered => {
      if (!update && delivered && link === l && !signal.aborted) {
        login.pluginHint = { ...login.pluginHint, [l.host.deviceId]: state }
        await save(login)
      }
      return delivered
    })
  }
  const inventory = async () => {
    const bundles = await call('listBundles', {})
    if (!Array.isArray(bundles)) throw Error()
    return bundles.find(row => row?.name === bundleName)
  }
  let started = false
  try {
    const row = await inventory()
    if (!row?.installed) return await report('missing')
    if (!row.enabled || row.error) return await report('disabled')
    if (!update) return await report('ready')
    const installed = row.version
    if (!versionText(installed) || row.readOnlyReason !== undefined || !(row.update === 'registry' || row.updatable === true))
      return await report('readonly')
    const list = await call('listVersions', { name: bundleName })
    if (list?.status !== 'listed' || list.installed !== installed || !Array.isArray(list.versions)) throw Error()
    const target = list.versions.find(v => versionText(v?.version) && v.bundle && !v.incompatible && !v.deprecated &&
      (installed.includes('-') || (!v.prerelease && !v.version.includes('-'))))?.version
    if (!target || target === installed) return await report('latest', { installed })
    // Some DSH versions support registry updates in the Web UI only. The
    // Remote plugin checks the legacy updatable flag before it will dispatch.
    if (row.updatable !== true) return await report('readonly')
    if (!await report('confirm', { installed, target })) return
    const fresh = await inventory()
    if (!fresh?.installed || fresh.version !== installed || !fresh.enabled || fresh.updatable !== true ||
        fresh.readOnlyReason !== undefined || signal.aborted || link !== l) throw Error()
    started = true
    const reply = await call('updateBundle', { name: bundleName, version: target }, 120000)
    const result = reply?.result ?? reply
    if (!result?.changed || result.error || ['failed', 'cancelled'].includes(result.application)) throw Error()
    const after = await inventory()
    if (after?.version !== target || !after.enabled || after.error) throw Error()
    await report('updated', { installed: target })
  } catch {
    await report(started ? 'unverified' : 'unknown')
  } finally {
    l.checking = false
  }
}

async function enablePhone(session) {
  const l = link
  if (!l?.canControl || phone || !session) return
  const p = phone = new Phone(session, (active, reason) => {
    if (phone !== p) return
    if (!active) phone = undefined
    void native('phone.state', { active, handoff: Boolean(active && p.handoff), reason: reason || '' })
  })
  try { await p.open(l.core, l.host) }
  catch { p.close('未能连接手机，请检查主机的 Deck 插件和 Remote 授权。') }
}

async function action({ command, session }) {
  if (command === 'revoke') return phone?.close()
  if (command === 'failed' && link) return leave(false, 'web')
  if (switching) return
  if (command === 'location') return pickLocation()
  if (!link) return
  if (command === 'disconnect') return leave(false)
  if (command === 'update') return deckPlugin(link, true)
  if (command === 'phone') return enablePhone(session)
  if (command === 'handoff' && phone?.handoff) {
    if (!await native('phone.handoff', { handle: phone.handle, requestId: phone.handoff })) {
      notice('请等待手机进入接管状态后再试。')
    }
  }
}
window.addEventListener('deck-action', event => {
  void action(event.detail).catch(() => notice('操作未完成，请检查连接后重试。'))
})

async function start() {
  const n = epoch
  const entry = await native('load')
  if (!current(n)) return
  if (!entry.state) return loginPage()
  const { pendingPair, ...saved } = JSON.parse(entry.state)
  login = saved.credentials ? saved : undefined
  if (pendingPair) return scan(undefined, pendingPair)
  if (!login) return loginPage()
  await afterLogin(entry)
}
start().catch(() => showHosts([], 'storage'))
