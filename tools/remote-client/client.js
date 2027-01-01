import { native, request, server } from './network.js'
import { nextVersion, phoneIssue, pluginProblem, readInventory, resumeAllowed, retrySeconds, terminalProblem } from './policy.js'
import { Phone } from './phone.js'
import { OfficialConnection, officialAddress, siteFor } from './official.js'
import { forget, hostsOf, readHosts, signOut, sourceFor, summaries } from './hosts.js'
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
let login, epoch = 0, link, phone, managingLocal = false, browserOnly = false
const refreshes = new WeakMap()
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

async function loginPage(problem = '', account = false) {
  const n = ++epoch
  if (!account) {
    phone?.close()
    const hosts = summaries(allHosts())
    const choice = await show('login', { problem, compact: true, hosts, active: Boolean(link),
      account: Boolean(login?.credentials), saved: Boolean(hosts.length || link || managingLocal) })
    if (!current(n) || !choice) return
    if (choice.action === 'scan') return scan(choice.code, undefined, choice.manual, managingLocal)
    if (choice.action === 'back') {
      if (link) return returnToHost()
      if (managingLocal) return native('returnLocal')
      return directory()
    }
    if (choice.action === 'logout') return logout()
    if (choice.action === 'rename') {
      await rename(choice, n)
      if (current(n)) return loginPage()
      return
    }
    if (choice.action === 'forgetHost' || choice.action === 'removeHost') {
      await forgetHost(choice.id, choice.action === 'removeHost')
      if (current(n)) return loginPage()
      return
    }
    if (choice.action === 'host') return chooseHost(hosts[choice.index]?.deviceId)
    if (choice.action === 'account') return loginPage('', true)
    return
  }
  let providers, challenge, failed = false
  // An account-only server can return an empty list. Only a failed lookup needs a retry.
  const listing = api().oauthProviders().then(items => orderedQrProviders(items, 'zhihu'))
    .catch(() => { failed = true; return [] })
  while (current(n)) {
    const loading = !providers && !challenge
    const retryMethods = failed && !loading && !challenge
    const pending = show('login', {
      providers: (providers || []).map(p => p.displayName), verification: Boolean(challenge),
      problem: problem || (retryMethods ? 'providers' : ''), loading, retryMethods,
    })
    // Discovery may update the account form, but must never delay a password error or a challenge.
    const action = loading ? await Promise.race([pending, listing]) : await pending
    if (!current(n) || !action) return
    if (Array.isArray(action)) {
      providers = action
      continue
    }
    if (action.action === 'scan') return scan(action.code, undefined, action.manual)
    if (action.action === 'back') return loginPage()
    if (action.action === 'retryMethods' && retryMethods) return loginPage('', true)
    if (action.action === 'provider' && providers?.[action.index]) return oauth(providers[action.index])
    if (action.action !== 'submit') return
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
  const value = { ...login, account, identity, credentials, pins: login?.pins || {}, hosts: [] }
  await save(value)
  if (!current(n)) return
  login = value
  if (link) {
    try { await refreshDirectory(n) } catch { return loginPage('network') }
    if (current(n)) return loginPage()
  } else await afterLogin()
}

async function scan(text, resume, manual = false, fromLocal = false) {
  const n = ++epoch
  let result
  try {
    if (!resume) {
      const address = officialAddress(text, manual)
      if (address) {
        if (link) await returnToHost()
        if (current(n)) return connectSite(address, fromLocal)
        return
      }
      if (manual) throw Error('invalid')
    }
    result = await pairComputer({ text, resume, login, save, show, active: () => current(n) })
  } catch (error) {
    if (!current(n)) return
    const problem = error.message === 'cancel' ? '' :
      ['invalid', 'https', 'used', 'conflict', 'required'].includes(error.message) ? error.message : 'pair'
    if (link || managingLocal || !login) return loginPage(problem)
    return directory(undefined, problem)
  }
  if (!current(n)) return
  login = Object.assign(login || {}, result.value)
  if (link) return chooseHost(result.target)
  await afterLogin({ target: result.target })
}

async function afterLogin(entry) {
  const manage = entry?.fromLocal && entry.manage
  if (manage && ['forgetHost', 'removeHost', 'rename'].includes(manage.action)) {
    if (manage.action === 'rename') await rename(manage, epoch)
    else await forgetHost(manage.id, manage.action === 'removeHost')
    return native('returnLocal')
  }
  if (manage?.action === 'manage') {
    managingLocal = true
    return loginPage()
  }
  await native('signedIn')
  // Native onboarding precedes the DSH chooser. Preserve the resume flag for older clients.
  if (!login.phoneSetupDone) {
    const n = epoch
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

async function access(source = login) {
  if (!source?.credentials) throw Error('No Remote login')
  if (source.credentials.accessTokenExpiresAt > Date.now() + 30000) return source.credentials.accessToken
  if (!refreshes.has(source)) {
    const old = source.credentials
    const result = api().refreshToken(source.identity.deviceId, old.refreshToken).then(async credentials => {
      if (source.credentials !== old || (source !== login && !login?.pairs?.includes(source))) throw Error()
      source.credentials = credentials
      await save(login)
      return credentials.accessToken
    }).finally(() => refreshes.delete(source))
    refreshes.set(source, result)
  }
  return refreshes.get(source)
}

const allHosts = (items = []) => hostsOf(login, items)
const findSite = id => login?.sites?.find(site => site.deviceId === id)
async function connectSite(address, fromLocal) {
  const host = siteFor(login, address)
  const existing = Boolean(findSite(host.deviceId))
  return connect(host, { address, fromLocal, fresh: !existing })
}
function showHosts(items, problem = '') {
  const n = epoch
  const hosts = summaries(items)
  void show('hosts', { hosts, problem, account: Boolean(login?.credentials) }).then(async action => {
    if (!current(n) || !action || switching || link) return
    if (action.action === 'scan') return scan(action.code, undefined, action.manual)
    if (action.action === 'account') return loginPage('', true)
    if (action.action === 'refresh') return directory()
    if (action.action === 'manage') return loginPage()
    if (action.action === 'skip') {
      if (login?.last) { delete login.last; await save(login) }
      if (current(n)) await native('skip')
      return
    }
    if (action.action === 'logout') return logout()
    const host = items[action.index]
    if (action.action === 'host' && host)
      return host.official || host.identityKey ? connect(host, { items }) : chooseHost(host.deviceId)
    return showHosts(items, problem)
  }).catch(() => { if (current(n)) showHosts(items, 'network') })
}

async function directory(entry, problem = '') {
  const automatic = entry && !entry.picker && !entry.fromLocal && !entry.fromSetup && !entry.target && login.last
  const n = ++epoch
  try {
    // A saved Web host needs only local state, even when a Remote account exists.
    const direct = findSite(automatic ? login.last.deviceId : entry?.target)
    if (direct && automatic && direct.root !== login.last.membershipId)
      return stopRecovery('identity', allHosts())
    if (direct) return await connect(direct, { automatic: Boolean(automatic), fromLocal: entry?.fromLocal })
    if (login?.credentials || login?.pairs?.length) void show('refresh')
    const items = await refreshDirectory(n, automatic ? login.last.deviceId : entry?.target)
    if (!current(n)) return
    if (entry?.picker) {
      showHosts(items, problem)
      return await pickLocation()
    }
    const target = automatic ? login.last.deviceId : entry?.target
    const host = items.find(item => item.deviceId === target)
    if (automatic && !host) return stopRecovery('denied', allHosts())
    if (!host) return showHosts(items.length ? items : allHosts(), target ? 'denied' : problem)
    if (automatic && !host.online && resumeAllowed(login, host)) return void recover(null, 'offline')
    if (automatic && !resumeAllowed(login, host)) {
      return stopRecovery('identity', items)
    }
    await connect(host, { automatic: Boolean(automatic), fromLocal: entry.fromLocal, items })
  } catch (e) {
    if (current(n) && automatic) {
      const terminal = terminalProblem(e)
      if (terminal) return stopRecovery(terminal, allHosts([]))
      return void recover(null, 'network')
    }
    if (current(n)) showHosts(allHosts([]), terminalProblem(e) || 'network')
  }
}
// This page handles only the authenticated Remote connection. The host renders
// its own DSH Web application in an isolated WebView with no DeckRemote port.
let switching = false

async function disconnect(interrupted = false) {
  const old = link
  link = undefined
  if (old) cancelPhoneRetry(old)
  phone?.close()
  await native('web.close', { interrupted }).catch(() => {})
  old?.controller.abort()
  if (old?.requested) {
    await old.core.rpc('dsh.web.close', {}, undefined, { timeoutMs: 4000 }).catch(() => {})
  }
  await old?.core?.close?.().catch(() => {})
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
  await show('closing')
  await disconnect()
  if (local) return native('local')
  await directory(undefined, problem)
}

async function refreshDirectory(n, target, notify) {
  const state = login
  if (!state) return []
  const valid = () => current(n) && login === state
  const items = await readHosts(state, async source => api(await access(source)).deviceDirectory(), target, valid, notify)
  if (!valid()) return []
  if (state.credentials || state.pairs?.length) await save(state)
  return items
}

async function returnToHost() {
  if (!link) return
  await show('web')
  void restorePhone(link).catch(() => {})
}

async function chooseHost(id) {
  const n = epoch
  if (!id || !login) return
  try {
    const site = findSite(id)
    const items = site ? allHosts() : await refreshDirectory(n, id)
    if (!current(n)) return
    const host = items.find(item => item.deviceId === id)
    if (!host) return loginPage('denied')
    if (link) await returnToHost()
    if (current(n)) return connect(host, { items, fromLocal: managingLocal })
  } catch {
    if (current(n)) return loginPage('network')
  }
}

async function logout() {
  if (!login?.credentials || !await native('logout')) return loginPage()
  if (link && !link.host.official && !link.host.paired) {
    await disconnect()
    await native('selection.clear')
  }
  signOut(login)
  await save(login)
  return loginPage()
}

// Forget trust without deleting a QR host, or remove only its local credential.
async function forgetHost(id, remove = false) {
  if (!id || !login) return
  const site = findSite(id)
  if (remove && !site && !login.pairs?.some(item => item.deviceId === id)) return
  if (link?.host.deviceId === id) {
    await disconnect()
    await native('selection.clear')
  }
  if (site) await native('official.forget', { siteId: id })
  forget(login, id, remove)
  await save(login)
  notice(remove ? '已从此手机移除主机。' : '已重置此主机的信任。')
}

async function rename({ id, name }, n) {
  try {
    const site = findSite(id)
    if (site) {
      const saved = login.sites.map(row => row === site ? { ...row, name } : row)
      await save({ ...login, sites: saved })
      if (!current(n)) return
      site.name = name
      return native('rename', { name, active: link?.host.deviceId === id })
    }
    const pair = login.pairs?.find(item => item.deviceId === id)
    if (pair) {
      const pairs = login.pairs.map(row => row === pair ? { ...row, alias: name } : row)
      await save({ ...login, pairs })
      if (!current(n)) return
      pair.alias = name
      if (link?.host.deviceId === id) link.host.name = name
      return native('rename', { name, active: link?.host.deviceId === id })
    }
    const items = await refreshDirectory(n, id)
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

// Paint cached names first. Probe in parallel without holding up a choice.
async function presence(n, requestId) {
  const send = (hosts, done = false) => native('presence', { requestId, hosts, done }).catch(() => {})
  try { await refreshDirectory(n, undefined, rows => { void send(rows) }) }
  catch { /* A failed probe leaves that host's status unknown. */ }
  if (current(n)) await send([], true)
}

let picking = false
// setup(web) can finish before the last await of activate(). An Android
// notification during this interval belongs to this connection attempt only.
function finishSwitch(l) {
  if (switching !== l) return
  switching = false
  if (l.openLocation && link === l && l.live) {
    void pickLocation().catch(() => notice('主机列表暂时无法刷新，保留当前选择。'))
  }
}
async function pickLocation() {
  if (switching || picking || !login) return
  const previous = link, n = epoch
  picking = true
  try {
    while (current(n) && previous === link) {
      const requestId = crypto.randomUUID()
      const picked = native('locations', { requestId, hosts: summaries(allHosts()),
        current: link?.host.deviceId || recovery?.target || '' })
      if (login.credentials || login.pairs?.length) void presence(n, requestId)
      const result = await picked
      if (!result || !current(n) || previous !== link) return
      if (result.action === 'local') return leave(true)
      if (result.action === 'manage') return loginPage()
      if (['forgetHost', 'removeHost'].includes(result.action)) {
        await forgetHost(result.id, result.action === 'removeHost')
        if (!link && !recovery) return directory()
        continue
      }
      if (result.action === 'rename') {
        await rename(result, n)
        if (!link && !recovery) return directory()
        continue
      }
      return chooseHost(result.id)
    }
  } finally { picking = false }
}

// A location belongs to the user, a transport only to one attempt. Keep the
// location on failure and never transfer a pending call to the next attempt.
let recovery
async function stopRecovery(problem, items) {
  recovery = undefined
  await native('selection.clear')
  if (problem === 'expired') {
    const paired = login.pairs?.some(row => row.deviceId === login.last?.deviceId)
    return loginPage(problem, !paired)
  }
  return showHosts(items, problem)
}

async function recover(l, problem = 'lost', terminal, immediate) {
  if (l && (link !== l || !l.live)) return
  if (!login.last) return directory()
  const n = ++epoch
  const target = login.last.deviceId
  const state = recovery = { n, target }
  const interrupted = Boolean(l && !terminal && problem === 'lost')
  if (l) l.live = false
  switching = true
  try {
    if (l) await disconnect(interrupted)
    if (!current(n)) return
    switching = false
    let items = []
    for (let attempt = 0; current(n) && recovery === state && login.last?.deviceId === target; attempt++) {
      // An explicit refusal must not wait on another network request.
      if (terminal) return stopRecovery(terminal, items.length ? items : allHosts())
      const name = allHosts().find(row => row.deviceId === target)?.name || login.last.name || ''
      const choice = immediate || await native('retry', {
        seconds: retrySeconds(attempt), fast: interrupted && attempt === 0, name, problem,
      })
      immediate = undefined
      if (!current(n) || recovery !== state) return
      if (choice === 'manage') {
        try { await pickLocation() } catch { notice('主机列表暂时无法刷新，保留当前选择。') }
        if (!current(n)) return
        attempt = -1
        continue
      }
      try {
        items = findSite(target) ? allHosts() : await refreshDirectory(n, target)
        if (!current(n)) return
        const host = items.find(h => h.deviceId === target)
        if (!host) { terminal = 'denied'; continue }
        if (host.official ? host.root !== login.last.membershipId : !resumeAllowed(login, host)) { terminal = 'identity'; continue }
        if (!host.official && !host.online) { problem = 'offline'; continue }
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

async function activate(l) {
  const { signal } = l.controller
  managingLocal = false
  await native('connected', { name: l.host.name })
  signal.throwIfAborted()
  await show('web')
  signal.throwIfAborted()
  // onClose can run before the UI acknowledgement, while live is still
  // false. Preserve its reason, especially replacement and revocation.
  if (l.failure) throw l.failure
  l.live = true
  if (!await native('online') && l === link && l.live) return void recover(l, 'lost')
  if (l !== link || !l.live) return
  recovery = undefined
  void deckPlugin(l).catch(() => {})
}

function rememberSite(host) {
  if (!findSite(host.deviceId)) login.sites = [...(login.sites || []), host]
  login.phoneSetupDone = true
}

async function connectOfficial(host, { automatic = false, fromLocal = false, recovering = false,
  reconnect = false, address, fresh = false }) {
  if (switching || (!reconnect && !address && host.deviceId === link?.host.deviceId)) return
  const previous = link
  const controller = new AbortController()
  const binding = JSON.stringify(['web', host.deviceId, host.root])
  const l = { host, controller, canControl: true, core: new OfficialConnection(native, binding, controller.signal) }
  switching = l
  let n = epoch, selected = false
  const back = async problem => {
    if (fromLocal && !problem) return native('returnLocal')
    if (!login?.credentials && !login?.sites?.length && !login?.pairs?.length) return loginPage(problem)
    return showHosts(allHosts(), problem)
  }
  try {
    if (!await native('web.supported')) throw Error('profile')
    const choice = await native('connect', { host: host.name, address: host.root, binding, automatic })
    if (!current(n) || previous !== link) return
    if (choice === 'background' && automatic) return recovering ? { problem: 'lost' } : void recover(null)
    if (choice !== true) {
      if (previous || recovery) return
      if (automatic) { delete login.last; await save(login); await native('selection.clear') }
      return back('')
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
    login ??= { pins: {} }
    const last = { deviceId: host.deviceId, membershipId: host.root, name: host.name }
    if (!fresh && !browserOnly) { login.last = last; await save(login) }
    if (!current(n)) return
    link = l
    const opened = await native('web.open', {
      official: true, binding, url: host.root, deviceId: host.deviceId, name: host.name, controls: true,
      ticket: address?.ticket, token: address?.token, fresh,
      resume: login.resume?.[host.deviceId]?.membershipId === host.root ? login.resume[host.deviceId].session : undefined,
    })
    if (!current(n) || link !== l) return
    // Closing a verified visit also saves the site if its earlier READY
    // notification was delayed. Never activate a phone or plugin session here.
    if (opened !== 'closed' && opened !== true) throw Error(opened || 'network')
    rememberSite(host)
    if (opened === 'closed') return leave(false)
    login.last = last
    await save(login)
    if (!current(n)) return
    await native('signedIn')
    if (!current(n) || link !== l) return
    await activate(l)
  } catch (error) {
    if (!current(n)) return
    if (previous && previous === link) return notice('切换失败，当前连接已保留。')
    if (link === l) await disconnect()
    if (!current(n)) return
    const problem = ['used', 'profile', 'cancel', 'denied', 'invalid', 'certificate', 'address'].includes(error.message)
      ? error.message : 'network'
    if (recovering && problem === 'network') return { problem }
    if (selected && !fresh && !browserOnly && problem === 'network') return void recover(null, problem)
    recovery = undefined
    if (selected) {
      if (login.last?.deviceId === host.deviceId) delete login.last
      await save(login)
      await native('selection.clear')
    }
    return back(({ cancel: '', network: 'directNetwork', denied: 'siteDenied' })[problem] ?? problem)
  } finally {
    finishSwitch(l)
  }
}

async function connect(host, options = {}) {
  if (host.official) return connectOfficial(host, options)
  const { automatic = false, fromLocal = false, reconnect = false, recovering = false, items } = options
  if (switching || (!reconnect && host.deviceId === link?.host.deviceId)) return
  const previous = link
  const l = { host, controller: new AbortController() }
  // Navigation can advance epoch before this attempt exits. Only its owner
  // may release the switch, even if a new screen is already visible.
  switching = l
  const { signal } = l.controller
  let n = epoch
  const source = sourceFor(login, host.deviceId)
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
    if (!browserOnly) login.last = { deviceId: host.deviceId, membershipId: host.membershipId, name: host.name }
    login.pins[host.deviceId] = host.identityKey
    await save(login)
    if (!current(n)) return
    if (!host.online) throw Error('offline')
    link = l
    const token = await access(source)
    const peer = await api(token).deviceFor(host.deviceId, signal)
    if (peer.deviceId !== host.deviceId || peer.role !== 'host' || peer.membershipId !== host.membershipId ||
        peer.identityKey !== host.identityKey) throw Error('identity')
    const gateway = await api(token).discoverHostGateway(host.deviceId)
    if (!current(n) || link !== l) return
    await native('authorize', { binding, gateway })
    const identity = source.identity
    const transport = new AdaptiveTransport(gateway.replace(/^https:/, 'wss:') + '/ws/v1/connect', {
      role: 'client', deviceId: identity.deviceId, accessToken: token, targetDeviceId: host.deviceId,
      capabilities: [...DEFAULT_ADAPTIVE_CAPABILITIES, 'gateway.discovery.v1'],
      forceRelay: true, preferredTransports: ['relay'], signal, refreshAccessToken: () => access(source),
    })
    const secure = new ClientSecureTransport(transport, identity, { deviceId: host.deviceId, publicKey: peer.identityKey })
    const core = l.core = new RemoteClientCore(secure, 60000)
    core.onClose(error => {
      if (link !== l) return
      l.failure = error
      if (error?.code === 'TOKEN_EXPIRED' && link === l) source.credentials.accessTokenExpiresAt = 0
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
    if (grant.expiresAt <= Date.now()) throw Error('web')
    const opened = await native('web.open', {
      ...grant, name: host.name, controls: l.canControl,
      resume: login.resume?.[host.deviceId]?.membershipId === host.membershipId ?
        login.resume[host.deviceId].session : undefined,
    })
    signal.throwIfAborted()
    if (!current(n) || link !== l) return
    if (opened === 'closed' || opened === 'cancel') return leave(false)
    if (opened !== true) throw Error(opened === 'profile' ? 'profile' : 'web')
    await activate(l)
  } catch (error) {
    if (!current(n)) return
    if (previous && link === previous) return notice('切换失败。请核对主机身份和网络，当前连接已保留。')
    if (link === l) await disconnect()
    if (!current(n)) return
    const terminal = terminalProblem(l.failure) || terminalProblem(error)
    if (l.failure?.code === 'TOKEN_EXPIRED' || error.code === 'TOKEN_EXPIRED') source.credentials.accessTokenExpiresAt = 0
    const problem = terminal || (error.message === 'offline' ? 'offline' : stage)
    if (recovering) return { problem, terminal }
    if (browserOnly && selected) await native('selection.clear')
    else if ((selected || automatic) && login.last) return void recover(null, problem, terminal)
    await directory(undefined, problem)
  } finally {
    finishSwitch(l)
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
  if (!checkOnly) {
    l.checking = true
    if (!update) cancelPhoneRetry(l)
  }
  const { signal } = l.controller
  const direct = l.host.official === true
  const gateway = direct ? null : new RemoteTypertGateway(l.core)
  // Match HarnessAlphaClient.callValue for hosts wrapping Typert results.
  const call = async (method, args, timeoutMs = 15000) => {
    if (direct) return l.core.plugin(method, args)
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
  const probe = () => {
    l.phoneAvailable = undefined
    return l.core.supportsPhone()
  }
  let step = 'inventory'
  try {
    const row = await inventory()
    if (link !== l || signal.aborted) return
    if (direct && (!row?.enabled || !row.installed || row.error || row.availability === 'missing')) {
      l.phoneAvailable = false
    } else if (direct && !checkOnly && !update) {
      l.phoneAvailable = await probe()
      if (!l.phoneAvailable) { await report('upgrade'); return false }
    } else if (!direct) l.phoneAvailable = !phoneIssue(row, l.canControl)
    if (!row?.installed || row.availability === 'missing') { await report('missing'); return false }
    if (!row.enabled || row.error) { await report(row.error ? 'load' : 'disabled'); return false }
    if (!update && !checkOnly) {
      const issue = direct ? undefined : phoneIssue(row, l.canControl)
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
    const web = row.update === 'registry' && row.updatable === undefined && !direct
    if (web && !await report('webAvailable')) return await report('webUnavailable')
    if (!web && !direct && row.updatable !== true) return await report('readonly')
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
    l.phoneAvailable = direct ? await probe() : !phoneIssue(after, l.canControl)
    await report('updated', { installed: target })
  } catch (error) {
    // Unknown retries read-only discovery. A refused or unsupported probe
    // stays unavailable until the plugin or login changes.
    if (direct && !checkOnly && l.phoneAvailable === undefined && !schedulePhoneRetry(l, error)) {
      l.phoneAvailable = false
    }
    if (guide || update || checkOnly) await report(guide ? 'unknown' : pluginProblem(step, error))
  } finally {
    if (!checkOnly) l.checking = false
    if (l.phoneAvailable || update ||
        (direct && l.phoneAvailable === undefined && l === link && !signal.aborted)) {
      void restorePhone(l).catch(() => {})
    }
  }
}

function cancelPhoneRetry(l) {
  clearTimeout(l.phoneRetry)
  l.phoneRetry = undefined
}

// One timer per official connection. A lost HTTP handle (410) needs a new
// stream. Never repeat the command, reply or write from the previous stream.
function schedulePhoneRetry(l, error) {
  if (l !== link || !l.live || !l.host.official || l.controller.signal.aborted) return false
  const status = Number(error?.status)
  if (terminalProblem(error) || pluginProblem('inventory', error) === 'denied' ||
      (status >= 400 && status < 500 && ![408, 409, 410, 425, 429].includes(status))) return false
  const session = l.session
  cancelPhoneRetry(l)
  const delay = retrySeconds(l.phoneFailures || 0)
  l.phoneFailures = (l.phoneFailures || 0) + 1
  l.phoneRetry = setTimeout(() => {
    l.phoneRetry = undefined
    if (l === link && l.live && l.session === session) void restorePhone(l).catch(() => {})
  }, delay * 1000)
  return true
}

// undefined: no binding. null: one v2 Host connection. A v1 plugin can
// still bind just the Session explicitly opened by the old composer.
async function restorePhone(l) {
  if (l !== link || !l?.live || phone || l.checking || l.phoneRetry != null) return
  if (l.host.official && l.phoneAvailable === undefined) return deckPlugin(l)
  if (!l.phoneAvailable || l.session === undefined) return
  const session = l.session
  const p = phone = new Phone(session, (active, reason, setup, error) => {
    if (phone !== p) return
    if (!active) phone = undefined
    if (!active && reason && reason !== 'helper' && reason !== 'upgrade' &&
        schedulePhoneRetry(l, error)) {
      reason = ''
    } else if (active || reason) {
      l.phoneFailures = 0
      if (l.host.official && error?.status === 403) reason = '主机拒绝手机连接，请检查当前账号的权限。'
    }
    void native('phone.state', { active, handle: p.handle, setup, reason: reason || '' })
  })
  try { await p.open(l.core, l.host) }
  catch (error) {
    p.close(l.host.official ? '未能连接手机，请检查 Android Use 和当前 DSH 登录。' :
      '未能连接手机，请检查主机的 Deck 插件和 Remote 授权。', error)
  }
}

// Only the native one-tap prompt may start an install or enable an existing
// bundle. A lost response is reconciled by reading inventory, never by retrying a write.
async function setupOfficial(l, enable) {
  if (!l?.live || !l.host.official || l.installing || l.checking) return
  l.installing = true
  try {
    const dev = await native('official.dev')
    if (l !== link) return
    notice(enable ? '正在启用 Android Use…' : '正在安装 Android Use…')
    const result = await l.core.setup(enable, dev)
    if (l !== link || result === 'cancelled') return
    if (result === 'restart') return notice('Android Use 已安装，重启主机上的 DSH 后生效。')
    if (result !== 'ready') return notice('Android Use 未就绪，请在 DSH 插件页查看安装记录。')
    await deckPlugin(l, 'guide')
    if (l === link) await native('official.reload')
  } catch {
    if (link === l) {
      const ready = await deckPlugin(l, 'guide').catch(() => false)
      if (ready && l === link) await native('official.reload')
      else notice('无法确认 Android Use 是否已安装，请在 DSH 插件页查看安装记录。')
    }
  } finally { l.installing = false }
}

async function action({ command, session }) {
  if (command === 'browserReady') {
    if (browserOnly && link?.host.official && link.host.deviceId === session && !findSite(session)) {
      rememberSite(link.host)
      return save(login)
    }
    return
  }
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
  if (command === 'revoke') {
    if (link) {
      cancelPhoneRetry(link)
      link.phoneFailures = 0
    }
    return phone?.close()
  }
  if (command === 'sessionClosed' && link) { link.session = undefined; return }
  if (command === 'phoneHost' && link) {
    if (link.session !== null) cancelPhoneRetry(link)
    link.session = null
    if (link.live) return restorePhone(link)
    return
  }
  if ((command === 'session' || command === 'resumeSession') && link && /^[a-zA-Z0-9_-]{1,128}$/.test(session)) {
    const host = link.host
    if (command === 'session' && link.session !== null) {
      if (link.session !== session) cancelPhoneRetry(link)
      link.session = session
      if (link.live) void restorePhone(link).catch(() => {})
    }
    login.resume = { ...login.resume, [host.deviceId]: { membershipId: host.membershipId, session } }
    return save(login)
  }
  if (command === 'failed' && link?.live) return recover(link, 'web')
  if (command === 'location' && switching && switching === link) {
    switching.openLocation = true
    return
  }
  if (switching) return
  if (command === 'location') return pickLocation()
  if (!link) return
  if (command === 'disconnect') return leave(false)
  if (command === 'guide') return deckPlugin(link, 'guide')
  if (command === 'install' || command === 'enable') return setupOfficial(link, command === 'enable')
  if (command === 'reconnect') {
    if (link.host.official) return connect(link.host, { reconnect: true })
    const previous = link, n = epoch
    const items = await refreshDirectory(n)
    if (!current(n) || previous !== link) return
    const host = items.find(item => item.deviceId === previous.host.deviceId)
    if (host?.online) return connect(host, { reconnect: true })
    return notice('主机离线，请在主机恢复后重试。')
  }
  if (command === 'checkPlugin' && /^[0-9a-f-]{36}$/.test(session)) return deckPlugin(link, 'check', session)
  if (command === 'update' && /^[0-9a-f-]{36}$/.test(session)) return deckPlugin(link, 'update', session)
  if (command === 'pluginReady') {
    if (link.live && link.host.official && !link.phoneAvailable && !link.installing && !link.checking) {
      return deckPlugin(link)
    }
    return
  }
  if (command === 'phoneReady') return restorePhone(link)
}
window.addEventListener('deck-action', event => {
  void action(event.detail).catch(() => notice('操作未完成，请检查连接后重试。'))
})

async function start() {
  const n = epoch
  const entry = await native('load')
  if (!current(n)) return
  if (entry.probe) {
    login = JSON.parse(entry.state)
    return presence(n, entry.probe)
  }
  managingLocal = Boolean(entry.fromLocal && entry.manage?.action === 'manage')
  const { pendingPair, ...saved } = entry.state ? JSON.parse(entry.state) : {}
  login = saved.credentials || saved.sites?.length || saved.pairs?.length ? saved : undefined
  // A foreground-only visit always needs a new, explicit confirmation, including
  // retries after a network failure before the page could be verified.
  browserOnly = entry.browserOnly === true
  if (entry.disconnected || browserOnly) delete saved.last
  if (pendingPair && !entry.background) return scan(undefined, pendingPair)
  if (!login) return loginPage()
  if (entry.background && (!login.last || !login.phoneSetupDone)) return showHosts(allHosts())
  await afterLogin(entry)
}
start().catch(() => showHosts([], 'storage'))
