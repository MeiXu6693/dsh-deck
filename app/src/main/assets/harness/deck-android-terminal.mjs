import { createConnection } from 'node:net'
import channel from './deck-phone-channel.cjs'

export const name = 'deck-android-terminal'
export const inject = ['terminals', 'systemPrompt', 'sandboxPolicy']

export function apply(ctx) {
  ctx.terminals.registerBackend({ type: 'android', spawn: spec => spawn(ctx, spec) })
  ctx.systemPrompt.section({
    name: 'tool:deck-android',
    order: ctx.systemPrompt.getSectionOrder('TOOL_PTY'),
    text: 'Use terminal_open({type:"android"}) for Android shell commands. The device selects the transport. Check motd for its actual identity and Deck home screen shortcut customization (name, color, user image). Android sh starts at / outside Appine and requires unrestricted sandbox mode. Line input only, no PTY, signals or sidebar takeover.',
    retirement: 'The Android terminal is no longer available.',
  })
}

async function spawn(ctx, { owner, signal }) {
  // Match terminal-panel: resolve the owner policy at launch and before writing.
  const policy = () => ctx.sandboxPolicy.resolve({ session: owner.session })
  const initial = policy()
  if (initial.mode !== 'danger-full-access') throw Error('Android sh cannot enforce a restricted DSH sandbox')
  const roots = p => JSON.stringify([...(p.additionalWritableRoots ?? [])].sort())
  const checkPolicy = () => {
    const current = policy()
    if (current.mode !== initial.mode || current.workspaceRoot !== initial.workspaceRoot || roots(current) !== roots(initial)) {
      throw Error('Session sandbox settings changed. Open a new terminal.')
    }
  }
  const endpoint = channel.read()?.terminal
  if (!endpoint) throw Error('Android terminal unavailable')
  signal?.throwIfAborted()
  const socket = createConnection({ host: '127.0.0.1', port: endpoint.port })
  const abort = () => socket.destroy()
  signal?.addEventListener('abort', abort, { once: true })
  try {
    return await new Promise((resolve, reject) => {
      let header = ''
      let backend
      socket.setTimeout(90000, abort)
      socket.setEncoding('utf8')
      socket.on('error', abort)
      socket.once('close', () => {
        if (backend) backend.exited()
        else reject(Error('Android terminal not opened. Check the selected device connection.'))
      })
      socket.on('data', chunk => {
        if (backend) return backend.append(chunk)
        header += chunk
        const end = header.indexOf('\n')
        if (end < 0 && header.length <= 256) return
        if (end < 0 || end > 256 || !header.startsWith('OK ')) {
          reject(Error(end > 0 && end <= 256 ? header.slice(0, end) : 'Invalid Android terminal response'))
          return abort()
        }
        socket.setTimeout(0)
        backend = terminal(socket, header.slice(3, end), checkPolicy, endpoint.shortcutQuery)
        backend.append(header.slice(end + 1))
        header = ''
        resolve(backend)
      })
      socket.write(endpoint.authorization + '\n')
    })
  } finally {
    signal?.removeEventListener('abort', abort)
  }
}

const limit = 65536

function terminal(socket, route, checkPolicy, shortcutQuery) {
  let history = ''
  let truncated = false
  let active
  const status = () => socket.destroyed
    ? { kind: 'exited', exitCode: null, signal: null } : { kind: 'running' }
  return {
    motd: 'Android sh · ' + route + ' · cwd / · line mode, no PTY.' +
      (shortcutQuery ? `\nDeck home screen shortcut (not the app drawer): query with \`${shortcutQuery}\`. Only on explicit user request, follow the returned usage. First pin requires user confirmation, query again to verify.` : ''),
    status,
    append(text) {
      history += text
      truncated ||= history.length > limit
      history = history.slice(-limit)
      active?.append(text)
    },
    exited() { active?.finish('session_exit') },
    startSend({ text, submit, signal }) {
      signal?.throwIfAborted()
      checkPolicy()
      if (active || socket.destroyed || socket.writableNeedDrain) throw Error('Android terminal not ready')
      if (Buffer.byteLength(text) > 16384 || text.includes('\0')) throw Error('Invalid Android input')
      let delta = ''
      let dropped = false
      let idle
      let resolve
      const done = new Promise(complete => { resolve = complete })
      const timeout = setTimeout(() => finish('timeout'), 10000)
      function finish(waitReason) {
        clearTimeout(idle)
        clearTimeout(timeout)
        signal?.removeEventListener('abort', cancel)
        active = undefined
        resolve({ viewport: delta, waitReason, sessionStatus: status(), truncated: dropped })
      }
      function cancel() {
        if (active?.finish !== finish) return false
        socket.destroy()
        finish('session_exit')
        return true
      }
      active = {
        finish,
        append(chunk) {
          delta += chunk
          dropped ||= delta.length > limit
          delta = delta.slice(-limit)
          clearTimeout(idle)
          idle = setTimeout(() => finish('inferred_idle'), 600)
        },
      }
      signal?.addEventListener('abort', cancel, { once: true })
      active.append('')
      socket.write(text + (submit ? '\n' : ''))
      return {
        done, cancel,
        readOutput() {
          const result = { delta, truncated: dropped }
          delta = ''
          dropped = false
          return result
        },
      }
    },
    read({ offset = 0, count = 100 } = {}) {
      const lines = history ? history.split('\n') : []
      const totalLines = lines.length
      const lineBegin = Math.min(totalLines, offset)
      const lineEnd = Math.min(totalLines, lineBegin + Math.min(count, 500))
      const text = lines.slice(totalLines - lineEnd, totalLines - lineBegin).join('\n')
      return { text, totalLines, lineBegin, lineEnd, truncated: truncated || lineEnd < totalLines }
    },
    async signal() { throw Error('Android line mode has no foreground process group. Use terminal_close.') },
    async close() { socket.destroy() },
  }
}
