import { dshModule } from './deck-runtime.mjs'
import { randomUUID } from 'node:crypto'
import { realpath, rename, stat, writeFile } from 'node:fs/promises'
import { createRequire } from 'node:module'
import { createServer } from 'node:net'
import { isAbsolute, join, relative } from 'node:path'
const { BlockAssembler, createUserMessage } = await dshModule('dsh-llm')
const { setSandboxMode } = await dshModule('dsh-sandbox-policy')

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

const skillPrompt = '__DECK_PROMPT_skill__'

async function draftSkill(ctx, request, signal) {
  const sessionId = identifier(request)
  const { provider, model, input } = request
  if (typeof input !== 'string' || Buffer.byteLength(input) > 60 * 1024 || !input.trim() ||
      typeof provider !== 'string' || !ROUTE.test(provider) ||
      typeof model !== 'string' || !MODEL.test(model)) {
    throw new Error('Invalid skill draft request')
  }
  const deadline = AbortSignal.any([signal, AbortSignal.timeout(50_000)])
  const call = await ctx.llm.prepareCall({ provider, model, maxTokens: 6_000 }, deadline)
  const assembler = new BlockAssembler()
  const messages = [createUserMessage({ content: [{ type: 'text', text: input }], source: { kind: 'deck-teach' } })]
  for await (const chunk of call.stream({
    ...call.config, messages, system: skillPrompt, tools: [], sessionId, signal: deadline,
  })) {
    deadline.throwIfAborted()
    assembler.push(chunk)
  }
  const text = assembler.blocks().filter(block => block.type === 'text').map(block => block.text).join('').trim()
  if (!text || Buffer.byteLength(text) > 48 * 1024) throw new Error('Invalid skill draft response')
  return text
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

async function settingsWritePath(ctx, request) {
  const settings = service(ctx, 'settings')
  const namespace = stringField(request, 'namespace', /^[a-z][a-zA-Z0-9-]{0,63}$/)
  const path = request.path
  if (!Array.isArray(path) || path.length === 0 || path.length > 8 ||
      path.some(key => typeof key !== 'string' || !/^[A-Za-z0-9_.-]{1,64}$/.test(key))) {
    refuse('invalid_request', 'Invalid settings path', 'path')
  }
  if (!Object.hasOwn(request, 'value')) refuse('invalid_request', 'Missing settings value', 'value')
  const expected = request.revision
  if (expected !== undefined && (!Number.isSafeInteger(expected) || expected < 0)) {
    refuse('invalid_request', 'Invalid settings revision', 'revision')
  }
  try {
    await settings.mutate(namespace, [{ op: 'set', path, value: request.value }], expected)
  } catch (error) {
    if (error?.code === 'SETTINGS_CONFLICT') refuse('settings_conflict', error.message ?? 'Settings changed since the form was read', namespace)
    throw error
  }
  const descriptor = settings.describe({ redactSecrets: true }).find(row => row.ns === namespace)
  return { namespace, revision: descriptor?.revision ?? null, saved: true }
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
  if (advertised.length > 0) advertised.forEach(push)
  for (const [id, capability] of MODE_CAPABILITY) if (capability.available) push(id)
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

function sessionSandboxMode(ctx, request) {
  const id = identifier(request)
  const session = ctx.sessions.get(id)
  if (session === undefined) refuse('unknown_session', 'The session is not live in this host', id)
  const policy = sandboxPolicy(ctx)
  const override = policy.overrideOf(session)
  if (!Object.hasOwn(request, 'mode')) {
    return sandboxPayload(ctx, {
      sessionId: id,
      mode: override ?? policy.defaultMode,
      source: override === undefined ? 'deployment' : 'session',
      defaultMode: policy.defaultMode,
    }, [override])
  }
  const mode = request.mode
  requireSandboxMode(ctx, mode)
  setSandboxMode(session, mode)
  const applied = policy.overrideOf(session) ?? policy.defaultMode
  return sandboxPayload(ctx, {
    sessionId: id,
    mode: applied,
    source: 'session',
    defaultMode: policy.defaultMode,
    saved: true,
  }, [applied])
}

// ---------------------------------------------------------------------------
// Timeline projection

/**
 * Read the Timeline view of one live session. The timeline plugin registers the
 * `timeline` projection; the registry's `stateOf(session, key)` compatibility
 * read materializes it at the session cursor and returns its host state, whose
 * `view` is exactly the wire view the Timeline client renders.
 */
async function timelineView(ctx, request) {
  const sessionId = stringField(request, 'sessionId', /^[a-zA-Z0-9_-]{1,128}$/)
  const session = ctx.sessions.get(sessionId)
  if (session === undefined) return { error: 'unknown_session' }
  const projections = ctx.get('sessionProjections')
  if (projections === undefined) return { error: 'timeline_unavailable' }
  let state
  try {
    state = projections.stateOf(session, 'timeline')
  } catch {
    return { error: 'timeline_unavailable' }
  }
  if (state === undefined || state === null) return { error: 'timeline_unavailable' }
  return { view: state.view ?? null }
}

// ---------------------------------------------------------------------------
// Provider catalog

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

async function credentialState(ctx, ref) {
  try {
    const credentials = ctx.get('credentials')
    if (credentials === undefined) return { configured: false, source: null, writable: false, code: 'service_unavailable' }
    const info = await credentials.describe(ref)
    return { configured: info.configured === true, source: info.source ?? null, writable: info.writable === true }
  } catch (error) {
    return { configured: false, source: null, writable: false, code: error?.code ?? 'describe_failed' }
  }
}

async function routeModels(llm, provider, active, profile) {
  const found = []
  const seen = new Set()
  if (active) {
    try {
      for (const model of await llm.listModels(provider)) {
        if (seen.has(model.id)) continue
        seen.add(model.id)
        found.push({ id: model.id, name: model.name ?? model.id, inputModalities: model.inputModalities ?? null })
      }
    } catch {
      // A dormant or credential-less route offers no live catalog; configured models still show.
    }
  }
  for (const model of Array.isArray(profile?.models) ? profile.models : []) {
    if (typeof model?.id !== 'string' || seen.has(model.id)) continue
    seen.add(model.id)
    found.push({ id: model.id, name: typeof model.name === 'string' ? model.name : model.id, inputModalities: null })
  }
  return found
}

async function buildRoute(ctx, entry, active, forms) {
  const profile = routeProfile(entry, forms)
  const explicitRef = typeof profile?.apiKeyEnv === 'string' && profile.apiKeyEnv !== '' ? profile.apiKeyEnv : undefined
  const nativeAuth = entry.nativeAuth
  const credentialRef = explicitRef ?? (nativeAuth === undefined ? deriveKeyRef(entry.provider) : undefined)
  const oauthOnly = nativeAuth?.oauth === true && explicitRef === undefined && entry.defaultBaseURL === undefined
  const credential = credentialRef === undefined ? null : await credentialState(ctx, credentialRef)
  const baseURL = typeof profile?.baseURL === 'string' ? profile.baseURL : entry.defaultBaseURL ?? null
  const authKind = credentialRef !== undefined ? 'api-key' : oauthOnly ? 'oauth' : nativeAuth !== undefined ? 'native' : 'none'
  let configured = credential?.configured === true
  if (authKind === 'native') configured = active
  const models = await routeModels(ctx.llm, entry.provider, active, profile)
  return {
    id: entry.provider,
    name: entry.displayName ?? entry.provider,
    settingsNs: entry.settingsNs,
    settingsPath: [...entry.settingsPath],
    active,
    routeConfigured: profile !== undefined,
    configured,
    removable: profile !== undefined && !active,
    declared: entry.declared === true,
    auth: { kind: authKind, credentialRef: credentialRef ?? null, oauth: nativeAuth?.oauth === true, credential },
    baseURL,
    models,
    reasoningEfforts: [],
    error: entry.error ?? null,
    oauthOnly,
  }
}

async function providerCatalog(ctx) {
  const llm = service(ctx, 'llm')
  const forms = settingsForms(ctx)
  const defaultModel = ctx.get('agentDefaultModel')?.currentSelection() ?? null
  const registered = llm.listProviders()
  const directory = llm.listConfigurableProviders()
  const activeIds = new Set(registered.map(provider => provider.id))
  const routes = []
  const excluded = []
  const seen = new Set()
  for (const entry of directory) {
    if (seen.has(entry.provider)) continue
    seen.add(entry.provider)
    const route = await buildRoute(ctx, entry, activeIds.has(entry.provider), forms)
    if (route.oauthOnly) {
      excluded.push({ id: route.id, code: 'native_oauth_unavailable', name: route.name })
      continue
    }
    delete route.oauthOnly
    routes.push(route)
  }
  for (const provider of registered) {
    if (seen.has(provider.id)) continue
    seen.add(provider.id)
    const route = await buildRoute(ctx, {
      provider: provider.id, displayName: provider.name, settingsNs: '', settingsPath: [], declared: true,
    }, true, forms)
    delete route.oauthOnly
    routes.push(route)
  }
  const preferred = defaultModel?.provider
  routes.sort((left, right) => Number(right.id === preferred) - Number(left.id === preferred)
    || Number(right.active) - Number(left.active) || left.id.localeCompare(right.id))
  const revisions = Object.fromEntries([...forms].map(([namespace, form]) => [namespace, form.revision]))
  return { default: defaultModel, routes, excluded, revisions }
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
    const sessionId = target.id ?? (await run.sessions.create({})).sessionId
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

async function execute(ctx, request, signal) {
  switch (request.operation) {
    case 'settings/read':
    case 'settings/write': {
      const { namespace, field, value, revision } = request
      if (![namespace, field].every(key => typeof key === 'string' && /^[a-z][a-zA-Z0-9-]{0,63}$/.test(key))) {
        throw new Error('Invalid settings field')
      }
      const settings = ctx.get('settings')
      const form = settings?.describe({ redactSecrets: true }).find(entry => entry.ns === namespace)
      if (!form) throw new Error('Settings form unavailable')
      if (request.operation === 'settings/read') {
        const current = Object.hasOwn(form.value ?? {}, field) && form.value[field]
        return { value: typeof current === 'string' ? current : null, revision: form.revision }
      }
      if (!Number.isSafeInteger(revision) || revision < 0 || typeof value !== 'string' || value.length > 120) {
        throw new Error('Invalid settings mutation')
      }
      try {
        await settings.mutate(namespace, [{ op: 'set', path: [field], value }], revision)
        return true
      } catch (error) {
        if (error?.code === 'SETTINGS_CONFLICT') return false
        throw error
      }
    }
    case 'settings/write-path':
      return settingsWritePath(ctx, request)
    case 'settings/default-sandbox-mode':
      return defaultSandboxMode(ctx, request)
    case 'session/sandbox-mode':
      return sessionSandboxMode(ctx, request)
    case 'provider/catalog':
      return providerCatalog(ctx)
    case 'bash/limits':
      return ctx.get('deckBashLimits') ?? globalThis.__deckBashLimits ?? null
    case 'voice/wake':
    case 'voice/begin':
    case 'voice/audio':
    case 'voice/transcribe':
    case 'voice/confirm':
    case 'voice/cancel':
      return voiceControl(ctx, request)
    case 'skill/draft':
      return draftSkill(ctx, request, signal)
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
    // 会话状态同步:DSH 的 workspace 注册表存着归档集合和置顶集合(Web 端同名操作改的就是它们)。
    case 'session/state': {
      const registry = ctx.get('workspaceRegistry')
      if (registry === undefined) refuse('workspace_registry_missing', 'The DSH workspace registry is unavailable', 'operation')
      const id = identifier(request)
      try {
        if (typeof request.archived === 'boolean') {
          // 与 Web 端「停止并归档」一致:会话还在跑时先收掉活动,再写归档集合。
          if (request.archived) await registry.archiveSession(id, { stopActivity: true })
          else await registry.unarchiveSession(id)
        }
        if (typeof request.pinned === 'boolean') {
          if (request.pinned) await registry.pinSession(id)
          else await registry.unpinSession(id)
        }
      } catch (error) {
        // 没在 DSH 里存在过的会话:写不进去,调用方据此把待办清掉。
        if (error?.name === 'WorkspaceUnknownSessionError') return { unknown: true }
        throw error
      }
      return { applied: true }
    }
    // 会话改名:DSH 的标题是写进 live 会话的 session/title 事件,没 resume 过的会话改不了。
    case 'session/title': {
      const id = identifier(request)
      const title = request.title
      if (typeof title !== 'string' || title.trim().length === 0 || Buffer.byteLength(title, 'utf8') > 2048) {
        refuse('bad_title', 'Invalid session title', 'title')
      }
      const agent = ctx.agents.get(id)
      const titles = ctx.get('sessionTitle')
      if (agent === undefined || titles === undefined) return { live: false }
      await titles.rename(agent.session, title)
      return { live: true }
    }
    // 时间线视图:读 live 会话的 timeline 投影,设置页据此渲染任务树与报告。
    case 'timeline/view':
      return timelineView(ctx, request)
    default:
      refuse('unsupported_operation', `Unsupported operation ${String(request.operation)}`, 'operation')
  }
}

async function serve(ctx, socket, requestText) {
  const lifetime = new AbortController()
  socket.once('close', () => lifetime.abort())
  try {
    const request = JSON.parse(requestText)
    if (request?.authorization !== control.authorization) refuse('unauthorized', 'Host authorization required')
    const result = await execute(ctx, request, lifetime.signal)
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

// 旧版 App 兼容：0.1.125-dev.14 前的本机工作区使用旧挂载点。旧 APK 退出使用、
// 旧工作区完成迁移后删除。只修改同一已授权目录的别名，不碰历史会话或用户自建同名目录。
async function migratePhoneWorkspaces(registry) {
  const store = registry.environments
  if (!store?.setResources || process.env.DECK_SESSION_CONTROLLER_SHIM !== '0') return
  const oldRoot = '/workspace/手机存储'
  for (const project of registry.list()) {
    const id = project.defaultEnvironmentId
    const resources = store.get(id)?.resources
    if (!resources) continue
    const next = resources.slice()
    for (const [i, item] of resources.entries()) {
      if (item.kind !== 'dir' || (item.path !== oldRoot && !item.path.startsWith(oldRoot + '/'))) continue
      const path = '/workspace/storage' + item.path.slice(oldRoot.length)
      if (resources.some(other => other.path === path)) continue
      try {
        const [before, after] = await Promise.all([stat(item.path, { bigint: true }), stat(path, { bigint: true })])
        if (before.isDirectory() && before.dev === after.dev && before.ino === after.ino) next[i] = { ...item, path }
      } catch { /* Grant absent or mount not ready. Leave the old entry alone. */ }
    }
    if (next.some((item, i) => item !== resources[i])) {
      try { await store.setResources(id, next) }
      catch { console.warn('[deck-workspace] phone directory migration deferred') }
    }
  }
}

export async function apply(ctx) {
  const timing = process.env.DECK_SESSION_CONTROLLER_SHIM === '0'
    ? createRequire(import.meta.url)('./deck-cua-compat.cjs').startup : undefined
  timing?.control(ctx)
  await migratePhoneWorkspaces(ctx.workspaceRegistry)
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
