import { randomUUID } from 'node:crypto'
import { realpath, rename, stat, writeFile } from 'node:fs/promises'
import { createRequire } from 'node:module'
import { createServer } from 'node:net'
import { isAbsolute, join, relative } from 'node:path'

export const name = 'deck-host-control'
export const inject = ['agents', 'sessions', 'schedule', 'sessionPersistence', 'sessionQuery', 'llm', 'workspaceRegistry']

const requestLimit = 64 * 1024
const responseLimit = 8 * 1024 * 1024
const { control, initialWorkspace } = createRequire(import.meta.url)('./deck-phone-channel.cjs').read() ?? {}

/** A refusal with a stable machine code for the Android caller. */
class ControlError extends Error {
  constructor(code, message, hint) {
    super(message)
    this.name = 'ControlError'
    this.code = code
    this.hint = hint
  }
}

function refuse(code, message, hint) {
  throw new ControlError(code, message, hint)
}

function identifier(request) {
  const { id } = request
  if (typeof id !== 'string' || !/^[a-zA-Z0-9_-]{1,128}$/.test(id)) {
    throw new Error('Invalid identifier')
  }
  return id
}

function revision(request) {
  const { expectedUpdatedAt } = request
  if (expectedUpdatedAt !== null && typeof expectedUpdatedAt !== 'string') throw new Error('Invalid schedule revision')
  return expectedUpdatedAt
}

function service(ctx, name) {
  const found = ctx.get(name)
  if (found === undefined) refuse('service_unavailable', `The DSH ${name} service is not mounted`, name)
  return found
}

function stringField(request, key, pattern, max = 512) {
  const value = request[key]
  if (typeof value !== 'string' || value.length === 0 || value.length > max || (pattern !== undefined && !pattern.test(value))) {
    refuse('invalid_request', `Invalid ${key}`, key)
  }
  return value
}

const ROUTE = /^[a-zA-Z0-9][a-zA-Z0-9._-]{0,127}$/
const MODEL = /^[a-zA-Z0-9_./:@+-]{1,200}$/

// A shared process has one launch cwd. Persist the project as the session's
// original cwd so Harness uses it as the workspace-write boundary.
async function ensureSession(ctx, request) {
  const id = identifier(request)
  const { cwd } = request
  const root = await realpath(process.env.DECK_WORK_ROOT || process.cwd())
  const rel = typeof cwd === 'string' ? relative(root, cwd) : ''
  if (!rel || rel === '..' || rel.startsWith('../') || isAbsolute(rel) || await realpath(cwd) !== cwd || !(await stat(cwd)).isDirectory()) {
    throw new Error(`Deck session [workspace] invalid directory '${cwd}'. Choose a real project folder under '${root}'.`)
  }
  const check = entry => {
    if (entry.header.cwd !== cwd || entry.header.origin === 'subagent') throw new Error('Session belongs to a different project')
    return { id, cwd }
  }
  const saved = await ctx.sessionPersistence.stat(id)
  if (saved !== undefined) return check(saved)
  const handle = await ctx.agents.create({ sessionId: id, meta: { cwd } })
  try {
    await ctx.sessions.flush(handle.agent.session)
    return check(handle.agent.session)
  } finally {
    await handle.dispose()
  }
}

async function scheduleOutcome(ctx, request) {
  const id = identifier(request)
  const messageId = identifier({ id: request.messageId })
  const snapshot = await ctx.sessionQuery.observeSession(id, { projectionMode: 'none' })
  try {
    let turn
    let match = false
    let answer = ''
    for (const event of snapshot.events) {
      if (event.type === 'turn/start') {
        turn = event.data.turn
        match = false
      } else if (event.type === 'user/message' && event.data.id === messageId && event.data.source.kind === 'schedule') {
        match = turn !== undefined
      } else if (match && event.type === 'assistant/message' && event.data.turn === turn) {
        const text = event.data.message.content.filter(block => block.type === 'text').map(block => block.text).join('')
        if (text.trim()) answer = (answer ? answer + '\n\n' + text : text).slice(0, 48_000)
      } else if (event.type === 'turn/end' && event.data.turn === turn) {
        if (match) return { status: event.data.reason.kind, answer }
        turn = undefined
      }
    }
    return { status: 'delivered' }
  } finally {
    snapshot[Symbol.dispose]()
  }
}

// Android consumes only this derived time. DSH retains the plans, receipts,
// timer policy, and control over which missed occurrences to deliver.
function projectNextAlarm(ctx) {
  if (process.env.DECK_ALARM_PROJECTION !== '1') return
  const alarm = join(process.env.DSH_HOME || '/opt/deck-dsh-home', 'deck-next-alarm.json')
  let update = Promise.resolve()
  let published
  const publish = () => {
    update = update.catch(() => {}).then(async () => {
      const entries = await ctx.schedule.catalog()
      const now = Date.now()
      const times = entries.filter(entry => entry.status === 'active')
        .map(entry => Math.max(Date.parse(entry.scheduledAt), Date.parse(entry.deliveryFloorEndsAt ?? entry.scheduledAt)))
      if (entries.some(entry => entry.executionActive)) times.push(now)
      const nextAt = times.filter(Number.isFinite).reduce((next, at) => Math.min(next, at), Infinity)
      const value = Number.isFinite(nextAt) ? nextAt : null
      if (value === published) return
      const tmp = alarm + '.' + randomUUID() + '.tmp'
      await writeFile(tmp, JSON.stringify({ nextAt: value }), { mode: 0o600, flag: 'wx' })
      await rename(tmp, alarm)
      published = value
      // A hint only. Both Android host readers reload the private projection.
      process.stderr.write('[deck-schedule] changed\n')
    })
    update.catch(() => ctx.logger.warn('Unable to publish the Android alarm time'))
  }
  ctx.on('schedule/changed', publish)
  ctx.effect(() => () => update.catch(() => {}))
  publish()
}

// ---------------------------------------------------------------------------
// Settings

function atPath(value, path) {
  let current = value
  for (const key of path) {
    if (current === null || typeof current !== 'object' || Array.isArray(current)) return undefined
    current = current[key]
  }
  return current
}

// ---------------------------------------------------------------------------
// Sandbox policy

// What Deck can actually enforce on this Android build. The option set itself comes
// from DSH; this table only answers "can this mode run here?" and why not.
const MODE_CAPABILITY = new Map([
  ['read-only', { available: true }],
  ['workspace-write', { available: true }],
  ['danger-full-access', { available: false, reason: 'one_shot_approval_required' }],
])

function sandboxPolicy(ctx) {
  return service(ctx, 'sandboxPolicy')
}

function modeCapability(id) {
  return MODE_CAPABILITY.get(id) ?? { available: false, reason: 'verification_required' }
}

/** DSH's own sandbox modes, when this runtime exposes an enumeration. */
function advertisedSandboxModes(ctx) {
  const policy = sandboxPolicy(ctx)
  const found = []
  if (Array.isArray(policy.modes)) found.push(...policy.modes)
  else if (Array.isArray(policy.allowedModes)) found.push(...policy.allowedModes)
  const editor = ctx.get('configEditor')
  let entry
  try {
    entry = editor?.entries().find(row => row.options.id === 'sandbox-policy')
  } catch {
    entry = undefined
  }
  const declared = entry?.schema?.choices ?? entry?.schema?.values ?? entry?.schema?.properties?.mode?.enum
    ?? entry?.options?.choices ?? entry?.values ?? entry?.choices
  if (Array.isArray(declared)) found.push(...declared)
  return found.filter(id => typeof id === 'string' && id.length > 0 && id.length <= 64)
}

/**
 * The option set: what DSH advertises, plus the modes Deck can promise when the
 * runtime exposes none. The current/default mode is always kept so the client
 * can show the value that is actually in effect.
 */
function sandboxModeCatalog(ctx, keep = []) {
  const policy = sandboxPolicy(ctx)
  const advertised = advertisedSandboxModes(ctx)
  const ids = []
  const push = id => {
    if (typeof id === 'string' && id.length > 0 && !ids.includes(id)) ids.push(id)
  }
  if (advertised.length > 0) {
    advertised.forEach(push)
  } else {
    for (const [id, capability] of MODE_CAPABILITY) if (capability.available) push(id)
  }
  for (const id of keep) push(id)
  push(policy.defaultMode)
  return {
    source: advertised.length > 0 ? 'dsh' : 'fallback',
    modes: ids.map(id => ({ id, ...modeCapability(id) })),
  }
}

/** Resolve one requested mode against the catalog, refusing anything Deck cannot run. */
function requireSandboxMode(ctx, mode) {
  if (typeof mode !== 'string' || mode.length === 0) {
    refuse('invalid_mode', 'The sandbox mode must be a non-empty string', 'mode')
  }
  const option = sandboxModeCatalog(ctx).modes.find(row => row.id === mode)
  if (option === undefined) refuse('mode_not_allowed', 'The DSH deployment does not offer this sandbox mode', mode)
  if (!option.available) refuse('mode_not_allowed', 'Deck cannot enforce this sandbox mode on Android', mode)
}

function sandboxPayload(ctx, extra, keep = []) {
  const catalog = sandboxModeCatalog(ctx, keep)
  return { ...extra, modes: catalog.modes, modesSource: catalog.source }
}

async function defaultSandboxMode(ctx, request) {
  const policy = sandboxPolicy(ctx)
  if (!Object.hasOwn(request, 'mode')) {
    return sandboxPayload(ctx, { mode: policy.defaultMode, defaultMode: policy.defaultMode })
  }
  const mode = request.mode
  requireSandboxMode(ctx, mode)
  const editor = service(ctx, 'configEditor')
  const entry = editor.entries().find(row => row.options.id === 'sandbox-policy')
  if (entry === undefined || entry.options.id !== 'sandbox-policy') {
    refuse('entry_unavailable', 'The sandbox-policy configuration row is not addressable', 'sandbox-policy')
  }
  await editor.edit(entry, () => ({ mode }))
  let observed = undefined
  for (let attempt = 0; attempt < 50; attempt++) {
    observed = ctx.get('sandboxPolicy')?.defaultMode
    if (observed === mode) break
    await new Promise(resolve => setTimeout(resolve, 100))
  }
  return sandboxPayload(ctx, {
    mode: observed ?? policy.defaultMode,
    requested: mode,
    saved: observed === mode,
    defaultMode: policy.defaultMode,
  }, [observed])
}

// ---------------------------------------------------------------------------
// Provider status

function deriveKeyRef(provider) {
  return `${provider.toUpperCase().replace(/[^A-Z0-9]+/g, '_')}_API_KEY`
}

function settingsForms(ctx) {
  const settings = ctx.get('settings')
  return settings === undefined ? new Map() : new Map(settings.describe({ redactSecrets: true }).map(row => [row.ns, row]))
}

/** The resolved profile object a directory entry addresses, when the namespace is configurable. */
function routeProfile(entry, forms) {
  if (entry.settingsNs === '') return undefined
  const form = forms.get(entry.settingsNs)
  if (form === undefined) return undefined
  const value = entry.settingsPath.length === 0 ? form.value : atPath(form.value, entry.settingsPath)
  return value !== null && typeof value === 'object' && !Array.isArray(value) ? value : undefined
}

async function credentialConfigured(ctx, ref) {
  const credentials = ctx.get('credentials')
  if (credentials === undefined) return false
  return (await credentials.describe(ref)).configured === true
}

// One native capsule press per host. The client only gets labels and can confirm
// an index, never supply a replacement prompt or redirect it to a different id.
let voice

// Cordis wraps each service lookup in a fresh caller proxy. Like the DSH
// gateway, compare the original identity, but always call through the proxy.
function sameService(ctx, name, captured) {
  const current = ctx.get(name)
  const original = Symbol.for('cordis.original')
  return current && (current[original] ?? current) === (captured[original] ?? captured)
}

function dropVoice(run) {
  if (voice !== run) return
  voice = undefined
  clearTimeout(run.timer)
  run.abort.abort()
  run.chunks.length = 0
}

async function voiceTargets(ctx, run) {
  const { items } = await run.sessions.list({}, run.abort.signal)
  const archived = new Set(ctx.workspaceRegistry.archivedSessionIds)
  const active = items.filter(row => row.running === true && row.origin !== 'subagent' && !archived.has(row.sessionId))
  if (!active.length) return [{ label: null }]
  return active.map(row => {
    const id = row.sessionId
    const title = row.projections?.values?.title
    const label = typeof title === 'string'
      ? title.replace(/[\x00-\x1f\u202a-\u202e\u2066-\u2069]/g, ' ').trim() : ''
    return { id, label: (label || id).slice(0, 96) }
  })
}

async function voiceRequest(ctx, request) {
  if (process.env.DECK_SESSION_CONTROLLER_SHIM !== '0') return { status: 'disabled' }
  const id = identifier(request)
  const wake = request.operation === 'voice/wake'
  if (wake || request.operation === 'voice/begin') {
    if (voice) dropVoice(voice)
    const speech = ctx.get('speechController')
    const sessions = ctx.get('sessionController')
    if (!speech?.catalog || !speech.transcribe) return { status: 'disabled' }
    if (!sessions?.list || !sessions.create || !sessions.prompt) return { status: 'unavailable' }
    const catalog = speech.catalog()
    const { providerId, language } = catalog.selection
    const provider = catalog.providers.find(p => p.id === providerId)
    const phase = provider?.preparation?.phase
    if (!['ready', 'standby', 'waking'].includes(phase)) {
      return { status: phase === 'unavailable' ? 'signin' : 'unprepared' }
    }
    const limit = Math.min(catalog.maxAudioBytes, 44 + 32000 * Math.min(60, catalog.maxDurationSeconds))
    if (!Number.isFinite(limit) || limit <= 44) return { status: 'unavailable' }
    const run = { id, wake, speech, sessions, providerId, language, limit, abort: new AbortController(),
      phase: 'starting', chunks: [], size: 0 }
    voice = run
    run.timer = setTimeout(() => dropVoice(run), 160_000)
    // A wake command always creates its own session, even while other agents run.
    run.targets = wake ? [{ label: null }] : await voiceTargets(ctx, run)
    if (voice !== run || run.targets.length > 64) return { status: 'changed' }
    run.phase = 'recording'
    return { status: 'ready' }
  }
  const run = voice
  if (!run || run.id !== id || !sameService(ctx, 'sessionController', run.sessions) ||
      !sameService(ctx, 'speechController', run.speech)) return { status: 'changed' }
  if (request.operation === 'voice/audio' && run.phase === 'recording') {
    // Preserve the 64 KiB authenticated control frame limit, including for audio.
    const chunk = stringField(request, 'chunk', undefined, 48 * 1024)
    run.size += chunk.length
    if (request.index !== run.chunks.length || run.chunks.length >= Math.ceil(run.limit / (36 * 1024)) ||
        run.size > Math.ceil(run.limit / 3) * 4) return { status: 'invalid' }
    run.chunks.push(chunk)
    return { status: 'received' }
  }
  if (request.operation === 'voice/transcribe' && run.phase === 'recording') {
    run.phase = 'transcribing'
    const { providerId, language } = run.speech.catalog().selection
    if (providerId !== run.providerId || language !== run.language) return { status: 'changed' }
    const audioBase64 = run.chunks.join('')
    run.chunks.length = 0
    if (!audioBase64 || Buffer.byteLength(audioBase64, 'base64') > run.limit) return { status: 'invalid' }
    const { text } = await run.speech.transcribe({ providerId, language, audioBase64 }, run.abort.signal)
    if (voice !== run || !sameService(ctx, 'speechController', run.speech)) return { status: 'changed' }
    const selected = run.speech.catalog().selection
    if (providerId !== selected.providerId || language !== selected.language) return { status: 'changed' }
    if (!text?.trim()) return { status: 'empty' }
    if (text.length > 8192) return { status: 'invalid' }
    run.text = text
    run.phase = 'review'
    clearTimeout(run.timer)
    run.timer = setTimeout(() => dropVoice(run), 90_000)
    return { status: 'review', text, targets: run.targets.map(row => row.label) }
  }
  if (request.operation === 'voice/confirm' && run.phase === 'review' && Number.isInteger(request.index)) {
    run.phase = 'sending'
    const target = run.targets[request.index]
    if (!target || (!run.wake && !(await voiceTargets(ctx, run)).some(row => row.id === target.id))) {
      return { status: 'changed' }
    }
    if (voice !== run || !sameService(ctx, 'sessionController', run.sessions)) return { status: 'changed' }
    let options = {}
    if (run.wake) {
      // Only the registry knows the original default, including renamed phone folders.
      // Never create a replacement directory or fall back to an unrelated workspace.
      let workspace
      try {
        workspace = await ctx.workspaceRegistry.initializeDefault(() => {
          throw new Error('Default workspace not initialized')
        })
      } catch {
        return { status: 'workspace' }
      }
      if (!workspace?.id) return { status: 'workspace' }
      if (voice !== run || !sameService(ctx, 'sessionController', run.sessions)) return { status: 'changed' }
      options = { workspaceId: workspace.id }
    }
    const sessionId = target.id ?? (await run.sessions.create(options)).sessionId
    if (!sessionId || voice !== run || !sameService(ctx, 'sessionController', run.sessions) ||
        ctx.workspaceRegistry.archivedSessionIds.includes(sessionId)) return { status: 'changed' }
    const result = await run.sessions.prompt({ sessionId, requestId: id, mode: 'queue',
      content: [{ type: 'text', text: run.text }] }, run.abort.signal)
    return { status: result.accepted ? 'sent' : 'send-failed' }
  }
  return { status: 'closed' }
}

async function voiceControl(ctx, request) {
  let answer
  try {
    answer = await voiceRequest(ctx, request)
  } catch (error) {
    answer = { status: error?.details?.code === 'sign-in-required' ? 'signin' : 'unavailable' }
  } finally {
    if (voice && voice.id === request.id && !['ready', 'received', 'review'].includes(answer?.status)) dropVoice(voice)
  }
  return answer
}

async function execute(ctx, request) {
  switch (request.operation) {
    case 'settings/default-sandbox-mode':
      return defaultSandboxMode(ctx, request)
    case 'voice/wake':
    case 'voice/begin':
    case 'voice/audio':
    case 'voice/transcribe':
    case 'voice/confirm':
    case 'voice/cancel':
      return voiceControl(ctx, request)
    case 'model/selection': {
      // Return the process default only. No provider enumeration or key lookup during SDK startup.
      const { provider, model, reasoningEffort } = service(ctx, 'agentDefaultModel').currentSelection()
      return { provider, model, reasoningEffort }
    }
    case 'provider/configured': {
      // Report configured routes, never credential values or the provider directory.
      const llm = service(ctx, 'llm')
      const active = new Set(llm.listProviders().map(route => route.id))
      const forms = settingsForms(ctx)
      for (const entry of llm.listConfigurableProviders()) {
        if (!active.has(entry.provider)) continue
        if (routeProfile(entry, forms) !== undefined) return true
        for (const ref of entry.nativeAuth?.env ?? [deriveKeyRef(entry.provider)]) {
          if (await credentialConfigured(ctx, ref)) return true
        }
      }
      return false
    }
    case 'schedule/outcome':
      return scheduleOutcome(ctx, request)
    case 'schedule/catalog':
      return ctx.schedule.catalog()
    case 'schedule/set-active': {
      const id = identifier(request)
      const { active } = request
      if (typeof active !== 'boolean') throw new Error('Invalid schedule status')
      return ctx.schedule.edit({ id, action: 'update', patch: { active }, expectedUpdatedAt: revision(request) })
    }
    case 'schedule/delete':
      return ctx.schedule.edit({ id: identifier(request), action: 'delete', expectedUpdatedAt: revision(request) })
    case 'schedule/run':
      return ctx.schedule.run({ id: identifier(request) })
    case 'session/ensure':
      return ensureSession(ctx, request)
    case 'session/directory': {
      const session = await ctx.sessionPersistence.stat(identifier(request))
      return session?.header.origin === 'subagent' ? null : session?.header.cwd ?? null
    }
    case 'session/catalog': {
      const sessions = await ctx.sessionPersistence.list()
      return sessions.filter(({ header }) => header.origin !== 'subagent').map(({ header }) => ({
        id: header.id,
        cwd: header.cwd,
      }))
    }
    case 'session/cancel': {
      const agent = ctx.agents.get(identifier(request))
      if (agent === undefined) return false
      agent.cancel({ kind: 'user' })
      return true
    }
    default:
      refuse('unsupported_operation', `Unsupported operation ${String(request.operation)}`, 'operation')
  }
}

async function serve(ctx, socket, requestText) {
  try {
    const request = JSON.parse(requestText)
    if (request?.authorization !== control.authorization) refuse('unauthorized', 'Host authorization required')
    const result = await execute(ctx, request)
    const response = JSON.stringify({ result })
    if (Buffer.byteLength(response) > responseLimit) throw new Error('Response exceeds limit')
    socket.end(response + '\n')
  } catch (error) {
    const known = error instanceof ControlError
    const response = JSON.stringify({
      error: {
        code: known ? error.code : 'harness_error',
        message: known ? error.message : 'Harness control request failed',
        ...(known && error.hint !== undefined ? { hint: error.hint } : {}),
      },
    })
    socket.end(response + '\n')
  }
}

export async function apply(ctx) {
  const timing = process.env.DECK_SESSION_CONTROLLER_SHIM === '0'
    ? createRequire(import.meta.url)('./deck-cua-compat.cjs').startup : undefined
  timing?.control(ctx)
  // Only the registry decides first-use eligibility. A changed or removed workspace
  // must never cause Deck to register the process cwd or rename an existing entry.
  if (ctx.workspaceRegistry.list().length === 0) {
    let privateRoot = false
    const first = await ctx.workspaceRegistry.initializeDefault(async () => {
      const root = process.env.DECK_WORK_ROOT || '/workspace'
      if (initialWorkspace) {
        const mounted = join(root, 'storage')
        const rel = relative(mounted, initialWorkspace)
        if (!rel || rel === '..' || rel.startsWith('../') || isAbsolute(rel)
          || join(mounted, rel) !== initialWorkspace) throw Error('Invalid initial workspace')
        // Existing authorized folders only. Never create a stand-in if mounting failed.
        if (!(await stat(initialWorkspace)).isDirectory() || await realpath(initialWorkspace) !== initialWorkspace) {
          throw Error('Phone workspace unavailable')
        }
        return initialWorkspace
      }
      privateRoot = true
      return root
    })
    if (privateRoot && first) await first.setTitle('default-workspace')
  }
  // The SDK owns session activation and the selected model. Its profile lacks
  // the Web controller that Schedule uses to persist a reserved session.
  if (process.env.DECK_SESSION_CONTROLLER_SHIM !== '0' && ctx.get('sessionController') === undefined) {
    ctx.provide('sessionController', {
      async create({ sessionId, cwd, agentPreset }) {
        if (agentPreset !== undefined) throw new Error('The Deck SDK profile does not select agent presets')
        return ensureSession(ctx, { id: sessionId, cwd })
      },
      async resolveAgent(sessionId) {
        const agent = ctx.agents.get(sessionId)
        return agent === undefined ? { error: new Error('Session must be activated through the SDK') } : { agent }
      },
    })
  }
  timing?.mark('workspaceReady')
  projectNextAlarm(ctx)
  // Android supplies a per-process secret separately from the abstract socket name.
  // A host started without the private startup channel has no control listener.
  if (typeof control?.url !== 'string' || !/^@deck-control-[\da-f-]+$/.test(control.url)
    || typeof control.authorization !== 'string' || !control.authorization) return
  const socketPath = '\0' + control.url.slice(1)
  const sockets = new Set()
  const server = createServer(socket => {
    sockets.add(socket)
    socket.on('close', () => sockets.delete(socket))
    socket.on('error', () => socket.destroy())
    socket.setTimeout(60_000, () => socket.destroy())

    let input = Buffer.alloc(0)
    const receive = chunk => {
      if (input.length + chunk.length > requestLimit) return socket.destroy()
      input = Buffer.concat([input, chunk])
      const delimiter = input.indexOf(10)
      if (delimiter < 0) return
      socket.off('data', receive)
      socket.pause()
      void serve(ctx, socket, input.subarray(0, delimiter).toString('utf8'))
    }
    socket.on('data', receive)
  })
  ctx.effect(() => async () => {
    if (voice) dropVoice(voice)
    for (const socket of sockets) socket.destroy()
    if (server.listening) await new Promise(resolve => server.close(resolve))
  })
  await new Promise((resolve, reject) => {
    server.once('error', reject)
    server.listen(socketPath, () => {
      timing?.mark('controlListening')
      server.off('error', reject)
      server.on('error', () => ctx.logger.error('Deck host control socket failed'))
      resolve()
    })
  })
}
