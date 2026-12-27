import { native, request, server } from './network.js'
import { nextVersion, phoneIssue, pluginProblem, readInventory, resumeAllowed, retrySeconds, terminalProblem } from './policy.js'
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
let saving = Promise.resolve()
function save(value) {
  const snapshot = JSON.stringify(value)
  const write = saving.then(() => native('store', { value: snapshot }))
  saving = write.catch(() => {})
  return write
}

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
  if (entry?.fromLocal && entry.manage?.action === 'forgetHost') {
    await forgetHost(entry.manage.id)
    return native('returnLocal')
  }
  if (entry?.fromLocal && entry.manage?.action === 'rename') {
    await rename(entry.manage, epoch)
    return native('returnLocal')
  }
  if (entry?.fromLocal && entry.manage?.action === 'add') {
    const action = await show('scanner')
    if (action?.action === 'scan') return scan(action.code)
    return native('returnLocal')
  }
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
    if (action.action === 'manage') return directory({ picker: true })
    if (action.action === 'skip') {
      if (login?.last) { delete login.last; await save(login) }
      if (current(n)) await native('skip')
      return
    }
    if (action.action === 'logout') {
      await saving
      if (!await native('forget')) return showHosts(items, problem)
      login = undefined
      return loginPage()
    }
    const host = items[action.index]
    if (action.action === 'host' && host) return connect(host, { items })
    return showHosts(items, problem)
  }).catch(() => { if (current(n)) showHosts(items, 'network') })
}

async function directory(entry, problem = '') {
  const automatic = entry && !entry.picker && !entry.fromLocal && !entry.fromSetup && !entry.target && login.last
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
    const target = automatic ? login.last.deviceId : entry?.target
    const host = items.find(item => item.deviceId === target)
    if (!host) return showHosts(items, target ? 'denied' : problem)
    if (automatic && !host.online && resumeAllowed(login, host)) return void recover(null, 'offline')
    if (automatic && !resumeAllowed(login, host)) {
      return showHosts(items, 'identity')
    }
    await connect(host, { automatic: Boolean(automatic), fromLocal: entry.fromLocal, items })
  } catch (e) {
    if (current(n) && automatic && !terminalProblem(e)) return void recover(null, 'network')
    if (current(n)) showHosts([], terminalProblem(e) || 'network')
  }
}
// This page handles only the authenticated Remote connection. The host renders
// its own DSH Web application in an isolated WebView with no DeckRemote port.
let switching = false

async function disconnect() {
  const old = link
  link = undefined
  await native('web.close').catch(() => {})
  phone?.close()
  old?.controller.abort()
  if (old?.requested) {
    await old.core.rpc('dsh.web.close', {}, undefined, { timeoutMs: 4000 }).catch(() => {})
  }
  await old?.core?.close().catch(() => {})
  await native('disconnect')
}

async function leave(local, problem = '') {
  ++epoch
  recovery = undefined
  await native('selection.clear')
  if (!problem && login) {
    delete login.last
    await save(login).catch(() => {})
  }
  await show('loading')
  await disconnect()
  if (local) return native('local')
  await directory(undefined, problem)
}

async function refreshDirectory(n) {
  const { items } = await api(await access()).deviceDirectory()
  if (!current(n)) return []
  login.hosts = summaries(items)
  await save(login)
  return items
}

// Forget cached trust on this phone only. Account membership is owned by Remote.
async function forgetHost(id) {
  if (!id || link?.host.deviceId === id || !login) return
  delete login.pins[id]
  if (login.pluginHint) delete login.pluginHint[id]
  if (login.resume) delete login.resume[id]
  if (login.last?.deviceId === id) delete login.last
  await save(login)
  notice('已清除此手机保存的主机身份。下次连接请重新核对指纹。')
}

async function rename({ id, name }, n) {
  try {
    const items = await refreshDirectory(n)
    if (!current(n)) return
    if (!items.some(row => row.deviceId === id)) throw Error()
    const client = api(await access())
    if (!current(n)) return
    const renamed = await client.renameAccountDevice(id, name)
    if (!current(n)) return
    for (const row of login.hosts) if (row.deviceId === id) row.name = renamed.name
    const active = link?.host.deviceId === id
    if (active) link.host.name = renamed.name
    await native('rename', { name: renamed.name, active })
    await save(login)
  } catch {
    if (current(n)) await native('rename')
  }
}

// Pair a second computer without tearing down the active DSH Web grant. Only
// selecting the new entry and accepting its risk prompt switches the host.
async function addHost(n) {
  const previous = link
  phone?.close()
  const active = () => current(n) && previous === link
  const choice = await show('scanner')
  if (!active()) return
  try {
    if (choice?.action !== 'scan') return
    const keepLast = value => save({ ...value, last: login.last })
    const result = await pairComputer({ text: choice.code, login, save: keepLast, show, active })
    if (!active()) return
    login = { ...result.value, last: login.last }
    await refreshDirectory(n)
  } catch (e) {
    if (active() && e.message !== 'cancel') {
      await native('pair.error', { problem: e.message })
    }
  } finally {
    if (active()) await show('web')
  }
}

let picking = false
async function pickLocation() {
  if (switching || picking || !login) return
  const previous = link, n = epoch
  picking = true
  try {
    // Open immediately, then revalidate the selected ID against the live directory below.
    if (link && !login.hosts?.length) await refreshDirectory(n).catch(() => notice('暂时无法刷新主机列表。'))
    while (current(n) && previous === link) {
      const result = await native('locations', { hosts: login.hosts || [], current: link?.host.deviceId || recovery?.target || '' })
      if (!result || !current(n) || previous !== link) return
      if (result.action === 'local') return leave(true)
      if (result.action === 'add') {
        if (!link) {
          const choice = await show('scanner')
          if (!current(n)) return
          if (choice?.action === 'scan') return scan(choice.code)
          return directory()
        }
        await addHost(n)
        continue
      }
      if (result.action === 'forgetHost') {
        await forgetHost(result.id)
        continue
      }
      if (result.action === 'rename') {
        await rename(result, n)
        if (!link && !recovery) return directory()
        continue
      }
      const items = await refreshDirectory(n)
      if (!current(n) || previous !== link) return
      if (result.action === 'refresh') {
        if (!link && !recovery) return showHosts(items)
        continue
      }
      const target = items.find(host => host.deviceId === result.id)
      if (!target) return notice('主机已不在账号列表中，请刷新后重试。')
      return connect(target, { items })
    }
  } finally { picking = false }
}

// A location belongs to the user, a transport only to one attempt. Keep the
// location on failure and never transfer a pending call to the next attempt.
let recovery
async function stopRecovery(problem, items) {
  recovery = undefined
  await native('selection.clear')
  return showHosts(items, problem)
}

async function recover(l, problem = 'lost', terminal, immediate) {
  if (l && (link !== l || !l.live)) return
  if (!login.last) return directory()
  const n = ++epoch
  const target = login.last.deviceId
  const state = recovery = { n, target }
  if (l) l.live = false
  switching = true
  try {
    if (l) await disconnect()
    if (!current(n)) return
    switching = false
    let items = []
    for (let attempt = 0; current(n) && recovery === state && login.last?.deviceId === target; attempt++) {
      if (terminal) {
        if (!items.length) items = await refreshDirectory(n).catch(() => [])
        if (current(n)) return stopRecovery(terminal, items)
        return
      }
      const name = login.hosts?.find(row => row.deviceId === target)?.name || login.last.name || ''
      const choice = immediate || await native('retry', { seconds: retrySeconds(attempt), name, problem })
      immediate = undefined
      if (!current(n) || recovery !== state) return
      if (choice === 'manage') {
        try { await pickLocation() } catch { notice('主机列表暂时无法刷新，保留当前选择。') }
        if (!current(n)) return
        attempt = -1
        continue
      }
      try {
        items = await refreshDirectory(n)
        if (!current(n)) return
        const host = items.find(h => h.deviceId === target)
        if (!host) { terminal = 'denied'; continue }
        if (!resumeAllowed(login, host)) { terminal = 'identity'; continue }
        if (!host.online) { problem = 'offline'; continue }
        const next = await connect(host, { automatic: true, recovering: true })
        if (!current(n) || !next) return
        problem = next.problem
        terminal = next.terminal
      } catch (error) {
        if (!current(n)) return
        terminal = terminalProblem(error)
        problem = 'network'
      }
    }
  } finally {
    if (recovery === state) recovery = undefined
  }
}

async function connect(host, { automatic = false, fromLocal = false, reconnect = false, recovering = false, items } = {}) {
  if (switching || (!reconnect && host.deviceId === link?.host.deviceId)) return
  const previous = link
  const l = { host, controller: new AbortController() }
  // Navigation can advance epoch before this attempt exits. Only its owner
  // may release the switch, even if a new screen is already visible.
  switching = l
  const { signal } = l.controller
  let n = epoch
  let stage = 'connect', selected = false
  try {
    if (!await native('web.supported')) throw Error('profile')
    const pin = login.pins[host.deviceId]
    if (!host.identityKey || !host.membershipId || (pin && pin !== host.identityKey)) throw Error('identity')
    const binding = JSON.stringify([host.deviceId, host.membershipId, host.identityKey])
    const choice = await native('connect', {
      host: host.name, fingerprint: identityFingerprint(host.identityKey), binding, automatic,
    })
    if (!current(n) || previous !== link) return
    if (choice === 'background') {
      if (recovering) return { problem: 'lost' }
      if (automatic) return void recover(null)
      if (!previous && !recovery) return items ? showHosts(items) : directory()
      return
    }
    if (!choice) {
      if (automatic) { delete login.last; await save(login); await native('selection.clear') }
      if (fromLocal) return native('returnLocal')
      if (!previous && (!recovery || automatic)) return items ? showHosts(items) : directory()
      return
    }
    if (!recovering) {
      n = ++epoch
      recovery = undefined
      await show('openingWeb')
    }
    if (previous) await disconnect()
    if (!current(n)) return
    await native('select', { binding, name: host.name })
    selected = true
    login.last = { deviceId: host.deviceId, membershipId: host.membershipId, name: host.name }
    login.pins[host.deviceId] = host.identityKey
    await save(login)
    if (!current(n)) return
    if (!host.online) throw Error('offline')
    link = l
    const token = await access()
    const peer = await api(token).deviceFor(host.deviceId, signal)
    if (peer.deviceId !== host.deviceId || peer.role !== 'host' || peer.membershipId !== host.membershipId ||
        peer.identityKey !== host.identityKey) throw Error('identity')
    const gateway = await api(token).discoverHostGateway(host.deviceId)
    if (!current(n) || link !== l) return
    await native('authorize', { binding, gateway })
    const identity = login.identity
    const transport = new AdaptiveTransport(gateway.replace(/^https:/, 'wss:') + '/ws/v1/connect', {
      role: 'client', deviceId: identity.deviceId, accessToken: token, targetDeviceId: host.deviceId,
      capabilities: [...DEFAULT_ADAPTIVE_CAPABILITIES, 'gateway.discovery.v1'],
      forceRelay: true, preferredTransports: ['relay'], signal, refreshAccessToken: access,
    })
    const secure = new ClientSecureTransport(transport, identity, { deviceId: host.deviceId, publicKey: peer.identityKey })
    const core = l.core = new RemoteClientCore(secure, 60000)
    core.onClose(error => {
      if (link !== l) return
      l.failure = error
      if (error?.code === 'TOKEN_EXPIRED' && link === l) login.credentials.accessTokenExpiresAt = 0
      if (link === l && l.live) void recover(l, 'lost', terminalProblem(error))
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
      resume: login.resume?.[host.deviceId]?.membershipId === host.membershipId ?
        login.resume[host.deviceId].session : undefined,
    })) throw Error('web')
    signal.throwIfAborted()
    await native('connected', { name: host.name })
    signal.throwIfAborted()
    await show('web')
    signal.throwIfAborted()
    l.live = true
    if (!await native('online') && l === link && l.live) return void recover(l, 'lost')
    if (l !== link || !l.live) return
    recovery = undefined
    void deckPlugin(l).catch(() => {})
  } catch (error) {
    if (!current(n)) return
    if (previous && link === previous) return notice('切换失败。请核对主机身份和网络，当前连接已保留。')
    if (link === l) await disconnect()
    if (!current(n)) return
    const terminal = terminalProblem(l.failure) || terminalProblem(error)
    if (l.failure?.code === 'TOKEN_EXPIRED' || error.code === 'TOKEN_EXPIRED') login.credentials.accessTokenExpiresAt = 0
    const problem = terminal || (error.message === 'offline' ? 'offline' : stage)
    if (recovering) return { problem, terminal }
    if ((selected || automatic) && login.last) return void recover(null, problem, terminal)
    await directory(undefined, problem)
  } finally {
    if (switching === l) switching = false
  }
}

// The upstream Gateway exposes inventory and upgrades, not first installs.
// Use the same authenticated parent as the phone stream. Never run commands,
// install arbitrary names, or grant the plugin a stream from a web page.
const bundleName = 'dsh-deck-bridge'
const versionText = v => typeof v === 'string' && /^\d+\.\d+\.\d+(?:-[a-zA-Z0-9.-]+)?$/.test(v) && v.length <= 64
async function deckPlugin(l, mode = 'inventory', job) {
  const checkOnly = mode === 'check'
  const guide = mode === 'guide'
  const update = mode === 'update'
  if (!l || l !== link) return
  if (!checkOnly && l.checking) {
    if (job) return native('bundle', { state: 'busy', job })
    return
  }
  if (!checkOnly) l.checking = true
  const { signal } = l.controller
  const gateway = new RemoteTypertGateway(l.core)
  // Match HarnessAlphaClient.callValue for hosts wrapping Typert results.
  const call = async (method, args, timeoutMs = 15000) => {
    const value = await gateway.call('pluginManager/' + method, { args }, signal, { timeoutMs })
    if (value?.ok === false) throw value.error || Error()
    return value?.ok === true ? value.value : value
  }
  const report = (state, fields = {}) => {
    if (link !== l || signal.aborted) return false
    if (checkOnly) return native('plugin.checked', { job, state, ok: state === 'checked', ...fields })
    if (!update && !guide && state !== 'ready' && login.pluginHint?.[l.host.deviceId] === 'setup2.' + state) return false
    return native('bundle', { state, job, ...fields }).then(async delivered => {
      if (!update && delivered && link === l && !signal.aborted) {
        login.pluginHint = { ...login.pluginHint, [l.host.deviceId]: 'setup2.' + state }
        await save(login)
      }
      return delivered
    })
  }
  const read = (method, args) => readInventory(call, method, args, signal, async () => {
    await new Promise(resolve => setTimeout(resolve, 1000))
  })
  const inventory = async () => {
    const bundles = await read('listBundles', {})
    if (!Array.isArray(bundles)) throw Error()
    return bundles.find(row => row?.name === bundleName)
  }
  let step = 'inventory'
  try {
    const row = await inventory()
    if (link !== l || signal.aborted) return
    l.phoneAvailable = !phoneIssue(row, l.canControl)
    if (!row?.installed || row.availability === 'missing') { await report('missing'); return false }
    if (!row.enabled || row.error) { await report(row.error && (update || checkOnly) ? 'load' : 'disabled'); return false }
    if (!update && !checkOnly) {
      const issue = phoneIssue(row, l.canControl)
      if (!guide && (issue === 'noStream' || issue === 'upgrade')) return
      await report(issue || 'ready')
      return !issue
    }
    const installed = row.version
    if (!versionText(installed) || row.readOnlyReason !== undefined || !(row.update === 'registry' || row.updatable === true))
      return await report('readonly')
    step = 'versions'
    const list = await read('listVersions', { name: bundleName })
    if (list?.status !== 'listed' || !Array.isArray(list.versions)) return await report(pluginProblem(step, list))
    if (list.installed !== installed) return await report('changed')
    const target = nextVersion(installed, list.versions)
    step = 'inventory'
    if (checkOnly) return await report('checked', { installed, target: target || installed })
    if (!target || target === installed) return await report('latest', { installed })
    // New hosts advertise a registry install in DSH Web. Let that page's
    // official manager handle it. Never retry a rejected update on another path.
    const web = row.update === 'registry' && row.updatable === undefined
    if (web && !await report('webAvailable')) return await report('webUnavailable')
    if (!web && row.updatable !== true) return await report('readonly')
    if (!await report('verifyTarget', { installed, target })) return
    const fresh = await inventory()
    if (!fresh?.installed || fresh.version !== installed || !fresh.enabled || fresh.error ||
        fresh.readOnlyReason !== undefined || fresh.update !== row.update ||
        fresh.updatable !== row.updatable || signal.aborted || link !== l) return await report('changed')
    step = 'install'
    phone?.close()
    if (web) {
      // A successful hot reload can tear down the Web reply port before
      // updateBundle resolves. Poll only inventory and never repeat the write.
      const applied = report('webUpdate', { installed, target })
      const deadline = Date.now() + 120000
      while (Date.now() < deadline && link === l && !signal.aborted) {
        const done = await Promise.race([applied, new Promise(resolve => setTimeout(resolve, 2500))])
        if (done !== undefined || link !== l || signal.aborted) break
        const row = await inventory().catch(() => null)
        if (row?.version === target && row.enabled && !row.error) break
      }
    } else {
      const reply = await call('updateBundle', { name: bundleName, version: target }, 120000)
      const result = reply?.result ?? reply
      if (result?.application === 'cancelled') return await report('cancelled')
      if (!result?.changed || result.error || result.application === 'failed') {
        if (reply?.restore?.application === 'failed') return await report('restoreFailed')
        if (reply?.restore?.changed && ['applied', 'restart-required'].includes(reply.restore.application)) return await report('rolledBack')
        return await report(pluginProblem(result?.stage === 'enable' ? 'activation' : step, result?.error))
      }
    }
    step = 'unverified'
    const after = await inventory()
    if (after?.error || after?.enabled === false) return await report('activation')
    if (after?.version === installed) return await report('unchanged')
    if (after?.version !== target || !after.enabled) return await report('unverified')
    l.phoneAvailable = !phoneIssue(after, l.canControl)
    await report('updated', { installed: target })
  } catch (error) {
    if (guide || update || checkOnly) await report(guide ? 'unknown' : pluginProblem(step, error))
  } finally {
    if (!checkOnly) l.checking = false
    void restorePhone(l).catch(() => {})
  }
}

// The plugin reports the active DSH composer. Only its current session can
// use the existing phone channel. Per-app permission stays with Android Use.
async function restorePhone(l) {
  if (l !== link || !l?.live || !l.phoneAvailable || !l.session || phone || l.checking) return
  const session = l.session
  const p = phone = new Phone(session, (active, reason, setup) => {
    if (phone !== p) return
    if (!active) phone = undefined
    void native('phone.state', { active, handle: p.handle, setup, handoff: Boolean(active && p.handoff), reason: reason || '' })
  })
  try { await p.open(l.core, l.host) }
  catch { p.close('未能连接手机，请检查主机的 Deck 插件和 Remote 授权。') }
}

async function action({ command, session }) {
  if (command === 'recovery' && recovery && !picking) {
    // Stop the old attempt before navigating. Stale directory replies cannot
    // replace a new selection or continue a partially opened phone channel.
    const n = ++epoch
    recovery = undefined
    switching = true
    await disconnect()
    if (!current(n)) return
    switching = false
    if (session === 'disconnect') return leave(false)
    return recover(null, 'lost', undefined, session === 'manage' ? 'manage' : 'again')
  }
  if (command === 'revoke') return phone?.close()
  if (command === 'sessionClosed' && link) { link.session = undefined; return }
  if (command === 'session' && link && /^[a-zA-Z0-9_-]{1,128}$/.test(session)) {
    const host = link.host
    link.session = session
    if (link.live) void restorePhone(link).catch(() => {})
    login.resume = { ...login.resume, [host.deviceId]: { membershipId: host.membershipId, session } }
    return save(login)
  }
  if (command === 'failed' && link?.live) return recover(link, 'web')
  if (switching) return
  if (command === 'location') return pickLocation()
  if (!link) return
  if (command === 'disconnect') return leave(false)
  if (command === 'guide') return deckPlugin(link, 'guide')
  if (command === 'reconnect') {
    const previous = link, n = epoch
    const items = await refreshDirectory(n)
    if (!current(n) || previous !== link) return
    const host = items.find(item => item.deviceId === previous.host.deviceId)
    if (host?.online) return connect(host, { reconnect: true })
    return notice('主机离线，请在主机恢复后重试。')
  }
  if (command === 'checkPlugin' && /^[0-9a-f-]{36}$/.test(session)) return deckPlugin(link, 'check', session)
  if (command === 'update' && /^[0-9a-f-]{36}$/.test(session)) return deckPlugin(link, 'update', session)
  if (command === 'phoneReady') return restorePhone(link)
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
  if (!entry.state && entry.manage?.action === 'add') {
    const choice = await show('scanner')
    if (choice?.action === 'scan') return scan(choice.code)
    return native('returnLocal')
  }
  if (!entry.state) return loginPage()
  const { pendingPair, ...saved } = JSON.parse(entry.state)
  login = saved.credentials ? saved : undefined
  if (pendingPair) return scan(undefined, pendingPair)
  if (!login) return loginPage()
  await afterLogin(entry)
}
start().catch(() => showHosts([], 'storage'))
