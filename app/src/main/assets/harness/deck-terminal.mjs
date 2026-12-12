import { PassThrough } from 'node:stream'
import { readFile } from 'node:fs/promises'
import { dshModule } from './deck-runtime.mjs'
import { connector, shellArgv } from './deck-android-sandbox.mjs'
import { confinedEnvironment, decodeRequest, interactive, isInteractive, openSandboxChannel } from './deck-android-subprocess.mjs'

const { LocalSubprocessRuntime } = await dshModule('dsh-subprocess-local')
const socket = process.env.DECK_ANDROID_SANDBOX_SOCKET

// The PTY belongs to libdeckrun. There is no second, cooked terminal around
// the connector and an interactive credential prompt never enters an argv.
export function openTerminal(spec, request) {
  spec.signal?.throwIfAborted()
  if (!isInteractive(request.argv) || !['workspace-write', 'read-only'].includes(request.mode)) {
    throw new Error('Deck sandbox [PTY] a persistent terminal requires a confined session')
  }
  const output = new PassThrough()
  let revision = 0
  let ended = false
  let closing
  let shell
  let resolveOpen, rejectOpen
  const opened = new Promise((resolve, reject) => { resolveOpen = resolve; rejectOpen = reject })
  const startup = setTimeout(() => {
    rejectOpen(new Error('Deck sandbox [PTY] startup timeout'))
    channel.cancel()
  }, 30_000)
  startup.unref()
  const abort = () => channel.cancel()
  const channel = openSandboxChannel({
    path: socket,
    request: { ...request, cols: spec.cols, rows: spec.rows, term: spec.terminalType },
    onReady(bytes) {
      shell = Number(bytes.toString())
      if (!Number.isSafeInteger(shell) || shell <= 1) {
        rejectOpen(new Error('Deck sandbox [PTY] missing shell PID'))
        channel.cancel()
        return
      }
      clearTimeout(startup)
      spec.signal?.removeEventListener('abort', abort)
      resolveOpen(handle)
    },
    onOutput(_type, data) {
      revision++
      if (!output.write(data)) channel.socket?.pause()
    },
  })
  output.on('drain', () => channel.socket?.resume())
  spec.signal?.addEventListener('abort', abort, { once: true })
  const done = channel.settled.then(result => {
    ended = true
    clearTimeout(startup)
    spec.signal?.removeEventListener('abort', abort)
    output.end()
    if (result.failure) throw new Error(result.failure)
    if (!shell) throw spec.signal?.reason ?? new Error('Deck sandbox [PTY] closed during startup')
    return { exitCode: result.code ?? null, signal: result.aborted ? 'SIGTERM' : null }
  })
  done.catch(rejectOpen)

  function assertLive() {
    if (ended || closing) throw new Error('Deck terminal is closed')
  }
  async function stat(pid) {
    const text = await readFile(`/proc/${pid}/stat`, 'utf8')
    const [, , group, session, tty, foreground] = text.slice(text.lastIndexOf(')') + 2).split(' ')
    return { group: Number(group), session: Number(session), tty: Number(tty), foreground: Number(foreground) }
  }
  async function inspectForeground() {
    if (ended || !shell) return
    try {
      const leader = await stat(shell)
      const pid = leader.foreground
      if (pid <= 1 || !leader.tty) return
      const fg = await stat(pid)
      if (fg.session !== leader.session || fg.group !== pid || fg.tty !== leader.tty) return
      const wait = await readFile(`/proc/${pid}/wchan`, 'utf8').catch(() => '')
      if (!ended) return { processGroupId: pid, inputWaiting: /^(?:n_tty_read|tty_read)$/.test(wait.trim()) }
    } catch {
      // Android may hide procfs. DSH can still use the controlled Bash prompt.
    }
  }
  const handle = {
    get pid() { return shell },
    output, done, inspectForeground,
    async write(data) { assertLive(); revision++; channel.writeInput(data) },
    async resize(cols, rows) { assertLive(); channel.resize(cols, rows) },
    async inspectActivity() {
      const fg = await inspectForeground()
      return { state: fg && fg.processGroupId !== shell ? 'busy' : 'unknown', revision }
    },
    async signalForeground(signal) {
      const fg = await inspectForeground()
      assertLive()
      if (!fg || !['SIGINT', 'SIGTSTP', 'SIGTERM', 'SIGKILL', 'SIGHUP'].includes(signal)) {
        throw new Error('Deck terminal cannot verify the foreground process group')
      }
      if (signal === 'SIGINT' || signal === 'SIGTSTP') channel.writeInput(signal === 'SIGINT' ? '\x03' : '\x1a')
      else process.kill(-fg.processGroupId, signal)
      return fg.processGroupId
    },
    terminateForHostExit() { channel.cancel() },
    terminate() {
      if (closing) return closing
      if (!ended) channel.send('T')
      const timer = setTimeout(abort, 15_000)
      timer.unref()
      closing = done.catch(() => {}).finally(() => clearTimeout(timer))
      return closing
    },
  }
  return opened
}

export default class DeckSubprocess extends LocalSubprocessRuntime {
  async terminalEnvironment(signal) {
    signal?.throwIfAborted()
    return { platform: 'posix', defaultShell: '/bin/bash' }
  }

  async resolveExecutable(command, env, signal) {
    if (command === '/bin/bash') {
      signal?.throwIfAborted()
      return command
    }
    return super.resolveExecutable(command, env, signal)
  }

  async spawnTerminal(spec) {
    let request
    if (spec.argv[0] === process.execPath && spec.argv[1] === connector) {
      request = decodeRequest(spec.argv[2], spec.cwd, spec.env)
    } else {
      // DSH's user-opened Web sidebar does not call sandbox.confine itself.
      const argv = shellArgv(spec.argv)
      const session = this.ctx.get('sessions')?.get(spec.env?.DSH_SESSION_ID)
      if (!session || !isInteractive(argv)) throw new Error('Deck sandbox [PTY] reopen this terminal in a live workspace')
      const policy = this.ctx.get('sandboxPolicy').resolve({ session })
      request = {
        v: 1, sessionId: session.id, root: policy.workspaceRoot, mode: policy.mode, cwd: spec.cwd,
        argv: [...interactive], env: confinedEnvironment(spec.env),
      }
    }
    const handle = await openTerminal(spec, request)
    this.terminals.add(handle)
    const release = () => this.terminals.delete(handle)
    handle.done.then(release, release)
    return handle
  }
}
