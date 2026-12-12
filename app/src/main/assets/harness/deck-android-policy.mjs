import { AsyncLocalStorage } from 'node:async_hooks'
import { dirname, isAbsolute, resolve, relative } from 'node:path'
import { realpath } from 'node:fs/promises'
import { dshModule } from './deck-runtime.mjs'
import { openSandboxChannel } from './deck-android-subprocess.mjs'

const { SandboxPolicyService } = await dshModule('dsh-sandbox-policy')
const { approveEscalation, validateEscalationArgs, SandboxEscalationError } = await dshModule('dsh-sandbox')

const scope = new AsyncLocalStorage()
const full = 'danger-full-access'
const downloads = '/sdcard/Download/'
const files = new Set(['write', 'edit', 'apply_patch', 'read', 'read_image', 'glob', 'grep'])
const fileAccess = new AsyncLocalStorage()
const sameOrBelow = (root, path) => {
  const rel = relative(root, path)
  return rel !== '..' && !rel.startsWith('../') && !isAbsolute(rel)
}

// Local file tools run inside Node, outside the command launcher. Limit reads as
// well as writes to the resolved project. Leave DSH's internal storage alone.
export function checkToolPath(path) {
  const access = fileAccess.getStore()
  if (!access) return
  const grant = currentGrant(access)
  if (sameOrBelow(access.workspaceRoot, path) || (grant?.mode === full && grant.target === path)) return
  throw new Error(`Deck sandbox [files] '${path}' is outside '${access.workspaceRoot}'. Select the project or request one-shot access.`)
}

async function runFileTool(exec, policy, next) {
  const root = policy.workspaceRoot
  const base = process.env.DECK_WORK_ROOT || '/workspace'
  if (!sameOrBelow(base, root) || (base === root && process.env.DECK_SHARED_WORKSPACES === '1') ||
      await realpath(root).catch(() => '') !== root) {
    throw new Error(`Deck sandbox [files] invalid session.cwd '${root}'. Select a real workspace under '${base}'.`)
  }
  return fileAccess.run(policy, async () => {
    // The upstream search tools spawn a fixed ripgrep command directly.
    if (exec.name === 'glob' || exec.name === 'grep') {
      const path = exec.arguments.path ?? '.'
      if (typeof path !== 'string' || path.split('/').includes('..')) throw new Error('Deck sandbox [search] invalid path')
      const target = resolve(root, path)
      checkToolPath(target)
      checkToolPath(await realpath(target))
    }
    return next()
  })
}

// A copied session or a profile with a persistent "danger" setting is not consent.
// A scoped override is observed by the upstream tool for this dispatch only.
export default class DeckPolicy extends SandboxPolicyService {
  constructor(ctx, config) {
    super(ctx, { ...config, additionalWritableRoots: [], mode: config.mode === 'read-only' ? 'read-only' : 'workspace-write' })
  }
  overrideOf(session) {
    const mode = super.overrideOf(session)
    return mode === full ? 'workspace-write' : mode
  }
  resolve(request = {}) {
    const policy = super.resolve(request)
    const grant = currentGrant(policy)
    return {
      ...policy,
      additionalWritableRoots: undefined,
      mode: grant?.mode ?? (policy.mode === full ? 'workspace-write' : policy.mode),
    }
  }
}

export function currentGrant(policy) {
  const grant = scope.getStore()
  if (!grant || grant.closed || grant.sessionId !== policy.sessionId || grant.root !== policy.workspaceRoot) return
  return grant
}

export function consumeBashGrant(policy, command) {
  const grant = currentGrant(policy)
  if (!grant || grant.mode !== full || grant.command !== command || grant.consumed) {
    throw new Error('Deck sandbox [approval] this command has no matching one-shot approval')
  }
  grant.consumed = true
  return grant.target
}

// Identify a proposed destination for display only. The Android service constructs
// the actual binds and validates the staged file after exit. No shell text is executed here.
export function requestedTarget(name, args, root) {
  if (name === 'bash') {
    if (typeof args.command !== 'string' || !args.command.trim()) throw new Error('Missing command')
    if (/^(?:\/sbin\/)?apk[ \t]+add(?:[ \t]|$)/.test(args.command.trim())) return '/sbin/apk'
    const explicit = args.justification?.match(/(?:^|\n)target=(\/[^\n]+)$/)?.[1]
    if (explicit) return explicit
    const matches = [...args.command.matchAll(/(?:^|[\s"'<>])(?<file>\/sdcard\/Download\/[^\s"'<>;&|$`\\]+)/g)]
    if (matches.length === 1) return matches[0].groups.file
    return resolve(root, args.workdir ?? '.')
  }
  return resolve(root, args.file_path ?? '.')
}

function downloadName(path) {
  const name = path.slice(downloads.length)
  if (!name || name === '.' || name === '..' || name.trim() !== name || /[\/\\\p{Cc}\p{Cf}\p{Zl}\p{Zp}]/u.test(name) || Buffer.byteLength(name) > 240) {
    throw new Error(`Deck sandbox [Downloads] use one plain file name under ${downloads}`)
  }
  return name
}

async function publishText(exec, policy, target, content) {
  const body = Buffer.from(content)
  if (body.length > 100 * 1024 * 1024) throw new Error('Deck sandbox [Downloads] file exceeds 100 MiB')
  const request = {
    v: 1, sessionId: policy.sessionId, root: policy.workspaceRoot, cwd: policy.workspaceRoot,
    mode: full, op: 'download', approvedTarget: target, size: body.length,
  }
  const output = []
  const channel = openSandboxChannel({
    path: process.env.DECK_ANDROID_SANDBOX_SOCKET,
    request,
    onReady() {
      channel.writeInput(body)
      channel.endInput()
    },
    onOutput(type, payload) { if (type === 'O') output.push(payload) },
  })
  const abort = () => channel.cancel()
  exec.signal?.addEventListener('abort', abort, { once: true })
  try {
    exec.signal?.throwIfAborted()
    const result = await channel.settled
    exec.signal?.throwIfAborted()
    if (result.code !== 0) throw new Error(result.failure ?? 'MediaStore could not save the download')
    const path = Buffer.concat(output).toString('utf8')
    if (!path.startsWith(downloads)) throw new Error('MediaStore returned an invalid download path')
    return {
      isError: false,
      value: { path, operation: 'create', before: null, after: content },
    }
  } finally {
    exec.signal?.removeEventListener('abort', abort)
    channel.cancel()
  }
}

// DSH's tools/execute waterfall runs after the ordinary tool permission checks.
// Keep the same DSH escalation protocol and the original frozen tool arguments.
// A scope exists only after "allowed-once" and is invalidated even on cancellation.
export async function withApproval(ctx, exec, next) {
  if (exec.host || (exec.name !== 'bash' && !files.has(exec.name))) return next()
  // 0.2 dispatches by name. 0.3 also carries the resolved definition on exec.
  if (!exec.definition && !exec.agent?.ctx.get('tools')?.get(exec.name, exec.agent)) {
    throw new Error('Deck sandbox [tools] cannot verify the tool registration')
  }
  const args = exec.arguments
  if (!args || typeof args !== 'object') return next()
  const session = exec.agent?.session
  const policy = ctx.get('sandboxPolicy')?.resolve({ session })
  const mode = args.sandbox_permissions
  if (!policy || !session || !policy.sessionId) {
    throw new Error('Deck sandbox [approval] session unavailable')
  }
  const dispatch = () => files.has(exec.name) ? runFileTool(exec, policy, next) : next()
  const root = policy.workspaceRoot
  const destination = typeof args.file_path === 'string' ? resolve(root, args.file_path) : undefined
  const download = exec.name === 'write' && destination?.startsWith(downloads)
  if (download) {
    if (args.file_path !== destination || typeof args.content !== 'string') throw new Error('Invalid Downloads write')
    downloadName(destination)
    if (mode !== full) throw new Error(`Deck sandbox [Downloads] '${destination}' needs sandbox_permissions danger-full-access and justification`)
  }
  if (mode === undefined || mode === policy.mode) return dispatch()
  validateEscalationArgs(mode, args.justification)
  const target = requestedTarget(exec.name, args, root)
  if (/[\p{Cc}\p{Cf}\p{Zl}\p{Zp}]/u.test(target)) throw new Error('Deck sandbox [approval] invalid destination')
  if (exec.name === 'bash' && mode === full) {
    if (args.run_in_background) throw new Error('Deck sandbox [approval] use a foreground command for one-shot access')
    if (target.startsWith(downloads)) downloadName(target)
  }
  if (destination && !download && !sameOrBelow(root, destination)) {
    const work = process.env.DECK_WORK_ROOT
    if (!work || dirname(destination) === work || !sameOrBelow(work, destination) || await realpath(dirname(destination)).catch(() => '') !== dirname(destination)) {
      throw new Error(`Deck sandbox [files] '${destination}' is outside the managed workspaces. Use Downloads or an Android folder grant.`)
    }
  }
  const detail = target === '/sbin/apk' ? `${target} · ${args.command.trim()}` : target
  let granted
  try {
    granted = await approveEscalation({
      requestedMode: mode, effectiveMode: policy.mode, subject: exec.name === 'bash' ? 'command' : 'operation',
      justification: `仅本次，目标 ${detail}\n${args.justification}`,
    }, {
      approver: exec.agent.ctx?.get('approval') ?? ctx.get('approval'),
      agent: exec.agent, callId: exec.callId, toolName: exec.name, signal: exec.signal,
    })
  } catch (error) {
    if (error.code !== 'SANDBOX_ESCALATION_REJECTED') throw error
    throw new SandboxEscalationError(`用户拒绝了本次授权，目标 ${target}。未执行操作。`, error.code)
  }
  exec.signal?.throwIfAborted()
  if (granted !== mode) throw new Error('Deck sandbox [approval] no matching permission')
  if (download) return publishText(exec, policy, target, args.content)
  const grant = { sessionId: policy.sessionId, root, mode, target, command: args.command, closed: false, consumed: false }
  try {
    return await scope.run(grant, dispatch)
  } finally {
    grant.closed = true
  }
}
