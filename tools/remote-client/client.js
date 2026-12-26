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
import { RemoteClientCore } from '@ds-harness-remote/client-core'
import { HarnessAlphaClient } from '@source/client-core/src/harness-alpha-client.ts'
import { probeRemoteHostFeatures } from '@source/client-core/src/remote-gateway.ts'

const $ = id => document.getElementById(id)
const api = token => new RemoteServerApi(server, token, request, 20000)
const status = text => { $('status').textContent = text }
const notice = text => { $('notice').textContent = text }
let login, epoch = 0, link, phone, selected, refresh
const current = n => n === epoch
function run(el, fn) {
  el.onclick = async () => {
    if (el.disabled) return
    el.disabled = true
    notice('')
    const n = epoch
    try { await fn() }
    catch { if (current(n)) notice('请求未完成，请检查连接和权限后重试。') }
    finally { el.disabled = false }
  }
}
function button(label, fn) {
  const b = document.createElement('button')
  b.textContent = label
  run(b, fn)
  return b
}
function save(value) { return native('store', { value: JSON.stringify(value) }) }

// The packaged client owns authentication. Compose receives only display data and
// returns one choice through the existing main-frame message port.
function show(kind, fields = {}) { return native('setup', { kind, ...fields }) }
function begin(kind) {
  $('chat').hidden = true
  status('')
  notice('')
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
    const automatic = entry && !entry.fromLocal && !entry.target && login.last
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
function disconnect(resetNetwork = true) {
  const old = link
  link = undefined
  phone?.close()
  selected = undefined
  old?.controller.abort()
  old?.client?.close(false).catch(() => {})
  old?.core?.close().catch(() => {})
  $('panel').close()
  $('log').replaceChildren()
  $('approvals').replaceChildren()
  $('workspaces').hidden = true
  $('prompt').value = ''
  if (resetNetwork) void native('disconnect').catch(() => {})
}
async function chooseLocal() {
  if (link && !await native('switch.confirm')) return
  ++epoch
  disconnect()
  await native('local')
}
run($('disconnect'), async () => {
  disconnect()
  delete login.last
  await save(login)
  await directory()
})
$('settings').onclick = () => $('panel').showModal()
$('done').onclick = () => $('panel').close()
let switching = false
async function pickLocation() {
  if (switching || !login) return
  $('panel').close()
  const previous = link, n = epoch
  const result = await native('locations', { hosts: login.hosts || [], current: link?.host.deviceId || '' })
  if (!result || !current(n) || previous !== link) return
  if (result === 'local') return chooseLocal()
  const { items } = await api(await access()).deviceDirectory()
  if (!current(n) || previous !== link) return
  login.hosts = summaries(items)
  await save(login)
  const target = items.find(host => host.deviceId === result)
  if (!target?.online) return notice('目标主机已离线，请稍后重试。')
  if (current(n)) await connect(target)
}
run($('position'), pickLocation)
window.addEventListener('deck-location', () => { void pickLocation().catch(() => notice('无法刷新主机列表。')) })

async function connect(host, { automatic = false, fromLocal = false } = {}) {
  if (switching || host.deviceId === link?.host.deviceId) return
  switching = true
  const previous = link
  const l = { host, controller: new AbortController(), approvals: new Map() }
  const { signal } = l.controller
  const n = ++epoch
  if (previous) status('正在核对主机身份…')
  else await show('loading')
  try {
    const token = await access()
    const peer = await api(token).deviceFor(host.deviceId, signal)
    signal.throwIfAborted()
    const pin = login.pins[host.deviceId]
    if (peer.deviceId !== host.deviceId || peer.role !== 'host' || peer.membershipId !== host.membershipId ||
        peer.identityKey !== host.identityKey || (pin && pin !== peer.identityKey)) {
      throw Error('identity')
    }
    const gateway = await api(token).discoverHostGateway(host.deviceId)
    signal.throwIfAborted()
    if (!current(n) || previous !== link) return
    if (!await native('connect', { host: host.name, fingerprint: identityFingerprint(peer.identityKey), gateway, automatic })) {
      if (automatic) { delete login.last; await save(login) }
      if (fromLocal) return await native('returnLocal')
      if (!previous) return await directory()
      status('')
      return
    }
    if (!current(n) || previous !== link) {
      await native('disconnect')
      return
    }
    disconnect(false)
    link = l
    $('chat').hidden = true
    await show('loading')
    status('正在建立端到端加密连接…')
    const identity = login.identity
    const transport = new AdaptiveTransport(gateway.replace(/^https:/, 'wss:') + '/ws/v1/connect', {
      role: 'client', deviceId: identity.deviceId, accessToken: token, targetDeviceId: host.deviceId,
      capabilities: [...DEFAULT_ADAPTIVE_CAPABILITIES, 'gateway.discovery.v1'],
      forceRelay: true, preferredTransports: ['relay'], signal, refreshAccessToken: access,
    })
    const secure = new ClientSecureTransport(transport, identity, { deviceId: host.deviceId, publicKey: peer.identityKey })
    const core = l.core = new RemoteClientCore(secure, 60000)
    core.onClose(() => {
      if (link !== l) return
      disconnect()
      void directory(undefined, 'lost')
    })
    await core.connect()
    signal.throwIfAborted()
    login.pins[host.deviceId] = peer.identityKey
    await save(login)
    await core.negotiateSecureMessageLimit(signal)
    const features = await probeRemoteHostFeatures(core, host.clientVersion)
    signal.throwIfAborted()
    if (!features.remoteGateway || features.sessionFormat !== 3) throw Error('format')
    l.canControl = features.capabilities.includes('plugin.stream.v1')
    const client = l.client = new HarnessAlphaClient(core, {
      sessionFormat: 3, capabilities: features.capabilities,
      harnessVersion: host.harnessVersion, clientVersion: host.clientVersion,
    }, frame => { if (link === l) onFrame(frame) })
    client.start()
    const sessions = await client.sessionList()
    signal.throwIfAborted()
    login.last = { deviceId: host.deviceId, membershipId: host.membershipId }
    await save(login)
    signal.throwIfAborted()
    await native('connected', { name: host.name })
    signal.throwIfAborted()
    ++epoch
    status('')
    notice('')
    $('chat').hidden = false
    await show('chat')
    signal.throwIfAborted()
    $('host').textContent = host.name + '  ›'
    $('prompt').placeholder = '发送给' + host.name.slice(0, 28) + '…'
    $('sessions').replaceChildren()
    for (const s of sessions) if (s.origin !== 'subagent') addSession(s)
    await selectSession()
  } catch (error) {
    if (link !== l && (!current(n) || previous !== link)) return
    if (link === l || !previous) {
      if (link === l) disconnect()
      const problem = ['identity', 'format'].includes(error.message) ? error.message : 'connect'
      return await directory(undefined, problem)
    }
    status('')
    notice(error.message === 'identity' ? '主机身份发生变化，已停止连接。请在主机上核对。'
      : error.message === 'format' ? '该主机未提供 Harness v3 会话，请更新 Remote。'
      : '未能建立加密会话。请检查主机在线状态和版本。')
  } finally {
    switching = false
  }
}

function addSession(s) {
  $('sessions').add(new Option(s.title || s.cwd || '新会话', s.sessionId))
}
function renderEvent(event) {
  if (!selected || !['assistant/message', 'user/message'].includes(event?.type)) return
  const content = event.data?.message?.content ?? event.data?.content
  const text = typeof content === 'string' ? content : Array.isArray(content)
    ? content.filter(c => c.type === 'text').map(c => c.text).join('\n') : ''
  if (!text) return
  const el = document.createElement('div')
  el.className = 'msg' + (event.type === 'user/message' ? ' mine' : '')
  el.textContent = text
  selected.messages.set(event.seq, el)
}
function renderLog() {
  const log = $('log')
  const atEnd = log.scrollHeight - log.scrollTop - log.clientHeight < 64
  const entries = [...selected.messages].sort(([a], [b]) => a - b)
  log.replaceChildren(...entries.map(([, el]) => el))
  if (atEnd) log.scrollTop = log.scrollHeight
}
function onFrame({ rpcId, payload }) {
  if (payload.type === 'question/resolved' || payload.type === 'approval/resolved') {
    link.approvals.delete(payload.questionRpcId || payload.approvalId)
    approvals()
  }
  if (payload.type === 'approval/requested' || payload.type === 'question/requested') {
    link.approvals.set(rpcId, payload)
    approvals()
  }
  if (selected && payload.type === 'session/event' && payload.sessionId === selected.id) {
    renderEvent(payload.event)
    if (!selected.loading) renderLog()
  }
}
function questionForm(l, box, id, item) {
  const fields = []
  for (const q of item.questions) {
    const title = document.createElement('b')
    title.textContent = q.question
    const detail = document.createElement('p')
    detail.textContent = q.detail || ''
    box.append(title, detail)
    const options = [], custom = document.createElement('input')
    custom.placeholder = '填写其他回答'
    for (const option of q.options || []) {
      const line = document.createElement('label')
      line.className = 'choice'
      const input = document.createElement('input')
      input.type = q.multiSelect ? 'checkbox' : 'radio'
      input.name = 'choice-' + id + '-' + q.id
      input.value = option.label
      input.onchange = () => { if (!q.multiSelect) custom.value = '' }
      line.append(input, [option.label, option.description].filter(Boolean).join(' · '))
      options.push(input)
      box.append(line)
    }
    custom.oninput = () => {
      if (!q.multiSelect && custom.value.trim()) for (const o of options) o.checked = false
    }
    box.append(custom)
    fields.push(() => ({ id: q.id, selected: options.filter(o => o.checked).map(o => o.value),
      ...(custom.value.trim() ? { custom: custom.value.trim() } : {}) }))
  }
  box.append(button('提交给主机', async () => {
    if (l !== link || selected?.id !== item.sessionId || l.approvals.get(id) !== item) return
    const answers = fields.map(read => read())
    if (answers.some(a => !a.selected.length && !a.custom)) return notice('请先回答每一项。')
    l.approvals.delete(id)
    box.remove()
    await l.client.respondQuestion(id, item.sessionId, { answers })
  }))
}
function approvals() {
  $('approvals').replaceChildren()
  const l = link
  for (const [id, item] of l.approvals) {
    if (!selected || item.sessionId !== selected.id) continue
    const box = document.createElement('div')
    box.className = 'card'
    if (item.type === 'question/requested') {
      questionForm(l, box, id, item)
      $('approvals').append(box)
      continue
    }
    const title = document.createElement('p')
    title.textContent = [item.toolName, item.reason].filter(Boolean).join('\n')
    const reply = async outcome => {
      if (l !== link || item.sessionId !== selected?.id || !l.approvals.delete(id)) return
      box.remove()
      await l.client.respondApproval(id, item.sessionId, item.approvalId, outcome)
    }
    box.append(title, button('拒绝', () => reply('rejected')), button('仅允许一次', () => reply('allowed-once')))
    $('approvals').append(box)
  }
}
function updatePhone(reason) {
  $('handoff').hidden = !phone?.handoff
  $('phone').textContent = phone ? '停止手机控制' : '使用手机'
  $('phone').className = phone ? 'active' : 'text'
  $('phone').hidden = !selected
  $('phoneHint').hidden = !reason
  $('phoneHint').textContent = reason || ''
}
async function selectSession() {
  phone?.close()
  const id = $('sessions').value
  selected = id ? { id, messages: new Map(), loading: true } : undefined
  const choice = selected
  $('log').replaceChildren()
  $('prompt').value = ''
  $('composer').hidden = !id
  updatePhone()
  approvals()
  if (!id) return notice('尚无会话，请新建一个会话。')
  notice('')
  try {
    const { events } = await link.client.sessionHistory(id)
    if (selected !== choice) return
    events.forEach(entry => renderEvent(entry.event))
    renderLog()
  } catch { if (selected === choice) notice('读取历史失败，重新选择会话可重试。') }
  finally { if (selected === choice) choice.loading = false }
}
$('sessions').onchange = selectSession
run($('create'), async () => {
  const l = link, panel = $('workspaces')
  if (!panel.hidden) { panel.hidden = true; return }
  const { items } = await l.client.workspaceList()
  if (link !== l) return
  panel.hidden = false
  panel.replaceChildren('选择工作区')
  for (const w of items.length ? items : [{}]) {
    panel.append(button(w.title || w.path || '默认工作区', async () => {
      panel.hidden = true
      const s = await l.client.sessionCreate(w.workspaceId, w.path)
      if (link !== l) return
      addSession(s)
      $('sessions').value = s.sessionId
      await selectSession()
    }))
  }
})
run($('send'), async () => {
  const choice = selected, input = $('prompt'), text = input.value.trim()
  if (!choice || !text) return
  await link.client.sessionPrompt(choice.id, text)
  if (choice === selected && input.value.trim() === text) input.value = ''
})
run($('stop'), () => {
  phone?.close()
  return link.client.sessionCancel(selected.id)
})
run($('handoff'), async () => {
  const p = phone
  if (!p?.handoff) return
  if (!await native('phone.handoff', { handle: p.handle, requestId: p.handoff })) {
    notice('请等待手机进入接管状态后再试。')
  }
})
run($('permissions'), () => native('permissions'))
$('phone').onclick = async () => {
  if (phone) return phone.close()
  if (!selected) return
  notice('')
  if (!link?.canControl) return notice('这台主机暂不支持手机控制，请先更新电脑上的 Remote 插件。')
  const p = phone = new Phone(selected.id, (active, why) => {
    if (phone !== p) return
    if (!active) phone = undefined
    updatePhone(why)
  })
  updatePhone()
  try { await p.open(link.core, link.host) }
  catch { p.close('无法启用手机，请检查主机插件和权限。') }
}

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
