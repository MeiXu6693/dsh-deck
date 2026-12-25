import { createConnection } from 'node:net'
import channel from './deck-phone-channel.cjs'

export const name = 'deck-android-terminal'
export const inject = ['terminals', 'systemPrompt']

export function apply(ctx) {
  ctx.terminals.registerBackend({ type: 'android', spawn })
  ctx.systemPrompt.section({
    name: 'tool:deck-android',
    order: ctx.systemPrompt.getSectionOrder('TOOL_PTY'),
    text: 'Only for explicit Android command requests, terminal_open({type:"android"}) asks the foreground phone user to choose ADB, Shizuku or Root and authenticate. Report the actual route and uid from motd. This is Android sh at / outside Appine, line input only, no PTY, signals or panel takeover. Close promptly. Never use it for UI automation, to bypass a denial or to request higher privileges. If unavailable or denied, stop.',
    retirement: 'The Android terminal is no longer available.',
  })
}

async function spawn({ owner, signal }) {
  const session = owner?.session
  if (!session?.header || session.header.origin != null || !/^[\w-]{1,128}$/.test(session.id ?? '')) {
    throw Error('Android terminals require a primary conversation')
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
        else reject(Error('Android terminal not opened. Check connection, approval and foreground chat.'))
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
        backend = terminal(socket, header.slice(3, end))
        backend.append(header.slice(end + 1))
        header = ''
        resolve(backend)
      })
      socket.write(endpoint.authorization + '\n' + session.id + '\n')
    })
  } finally {
    signal?.removeEventListener('abort', abort)
  }
}

const limit = 65536

function terminal(socket, route) {
  let history = ''
  let truncated = false
  let active
  const status = () => socket.destroyed
    ? { kind: 'exited', exitCode: null, signal: null } : { kind: 'running' }
  return {
    motd: 'Android sh · ' + route + ' · cwd / · line mode, no PTY. Keep this chat foreground. Max 5 min, 2 min input idle.',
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
