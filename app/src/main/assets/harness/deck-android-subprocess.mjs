#!/usr/bin/env node
import { connect } from 'node:net'
import { resolve as resolvePath } from 'node:path'
import { fileURLToPath } from 'node:url'

// Standalone connector runs pass a request as argv[2]; keep its stderr clean.
if (process.argv[2] === undefined) process.stderr.write('[deck] plugin deck-android-subprocess evaluated\n')

// The Android sandbox socket speaks one JSON header line followed by binary
// frames: I/C from this side, and R/O/D/X/F from Android. The same channel is
// used two ways:
//
//  * In-process by `deck-android-bash.mjs`. DSH's host runs inside PRoot on the
//    phone, and PRoot kills the tracee as soon as it installs a nested
//    spawn/exec path, so the confined bash may not create any child process.
//    The executor therefore connects to Android itself and bridges stdin,
//    stdout, stderr and the exit status without spawning anything.
//  * As the standalone connector `/opt/deck-config/deck-android-subprocess.mjs`
//    for callers that can safely spawn it (host-side probes and the 0.1.x
//    execution shape). It is the only path that uses `process.argv[2]`.
const socketPath = process.env.DECK_ANDROID_SANDBOX_SOCKET ?? ''
const requestLimit = 512 * 1024
const frameLimit = 1024 * 1024
const INPUT_CHUNK = 64 * 1024

function decodeRequest(text, cwd, env) {
  if (typeof text !== 'string' || text.length === 0) throw new Error('missing request')
  const raw = Buffer.from(text, 'base64url')
  if (raw.length > requestLimit) throw new Error('request is too large')
  const request = JSON.parse(raw.toString('utf8'))
  if (request === null || typeof request !== 'object' || request.v !== 1) throw new Error('unsupported request')
  if (typeof request.sessionId !== 'string' || !/^[a-zA-Z0-9_-]{1,128}$/.test(request.sessionId)) throw new Error('invalid session')
  if (request.mode !== 'read-only' && request.mode !== 'workspace-write') throw new Error('invalid mode')
  if (!Array.isArray(request.argv) || request.argv.length !== 3 || request.argv[0] !== 'bash' || request.argv[1] !== '-c') {
    throw new Error('invalid command')
  }
  if (typeof request.argv[2] !== 'string' || request.argv[2].length === 0) throw new Error('invalid command')
  if (typeof cwd !== 'string' || cwd.length === 0 || cwd.length > 4096 || /[\u0000-\u001f]/.test(cwd)) {
    throw new Error('invalid working directory')
  }
  if (!cwd.startsWith('/workspace')) throw new Error('working directory is outside the workspace')
  request.cwd = cwd
  // DSH's trusted per-execution facts are the only environment entries the
  // confined command receives. Credential-shaped or ambient names never pass.
  const filtered = {}
  for (const [key, value] of Object.entries(env)) {
    if (!/^DSH_[A-Z0-9_]{1,80}$/.test(key) || typeof value !== 'string' || value.length > 4096 || value.includes('\u0000')) continue
    filtered[key] = value
  }
  request.env = filtered
  return request
}

/**
 * One live client for the Android confined-Bash socket.
 *
 * `settled` resolves exactly once, and never rejects: `{ code }` after a real
 * exit frame, or `{ failure }` when the backend rejected the request, the
 * socket failed, or the command was cancelled by this side.
 */
export class DeckSandboxChannel {
  constructor({ path, request, onReady, onOutput, trace }) {
    this.path = path
    this.trace = typeof trace === 'function' ? trace : () => {}
    this.sentHeader = false
    this.socket = null
    this.ready = false
    this.finished = false
    this.stdinEnded = false
    this.queue = []
    this.buffer = Buffer.alloc(0)
    this.onReady = onReady
    this.onOutput = onOutput
    this.resolveSettled = null
    this.settled = new Promise((resolve) => { this.resolveSettled = resolve })
    let socket
    try {
      socket = connect({ path })
    } catch (error) {
      this.trace('channel connect threw path=' + path + ' code=' + String(error?.code ?? error))
      this.finish({ failure: 'cannot reach the Android Bash backend' })
      return
    }
    this.socket = socket
    socket.setNoDelay(true)
    socket.on('connect', () => {
      this.trace('channel connected path=' + path)
      try {
        this.sendHeader(request)
      } catch {
        this.finish({ failure: 'cannot reach the Android Bash backend' })
      }
    })
    socket.on('data', (chunk) => this.ingest(chunk))
    socket.on('error', (error) => {
      this.trace('channel error path=' + path + ' phase=' + this.phase() + ' code=' + String(error?.code ?? error?.errno ?? error) + ' syscall=' + String(error?.syscall ?? '-'))
      this.finish({ failure: 'cannot reach the Android Bash backend' })
    })
    socket.on('close', () => {
      this.trace('channel closed path=' + path + ' phase=' + this.phase())
      this.finish({ failure: 'the Android Bash backend disconnected' })
    })
  }

  phase() {
    if (this.ready) return 'streaming'
    return this.sentHeader ? 'awaiting-ready' : 'connecting'
  }

  sendHeader(request) {
    const socket = this.socket
    if (this.finished || socket === null || socket.destroyed) return
    this.sentHeader = true
    socket.write(JSON.stringify(request) + '\n')
  }

  send(type, payload = Buffer.alloc(0)) {
    const socket = this.socket
    if (this.finished || socket === null || socket.destroyed) return false
    const frame = Buffer.allocUnsafe(5 + payload.length)
    frame[0] = type.charCodeAt(0)
    frame.writeUInt32BE(payload.length, 1)
    payload.copy(frame, 5)
    if (!socket.write(frame)) socket.once('drain', () => {})
    return true
  }

  sendInput(data) {
    for (let offset = 0; offset < data.length; offset += INPUT_CHUNK) {
      if (!this.send('I', data.subarray(offset, Math.min(data.length, offset + INPUT_CHUNK)))) return
    }
  }

  writeInput(chunk) {
    if (this.finished) return
    const data = Buffer.isBuffer(chunk) ? chunk : Buffer.from(chunk)
    if (data.length === 0) return
    if (!this.ready) {
      this.queue.push(Buffer.from(data))
      return
    }
    this.sendInput(data)
  }

  endInput() {
    if (this.finished) return
    this.stdinEnded = true
    if (this.ready) this.send('C')
  }

  /** Stop the command on this side. Closing the socket is Android's cancel. */
  cancel() {
    this.finish({ aborted: true })
  }

  ingest(chunk) {
    this.buffer = this.buffer.length === 0 ? chunk : Buffer.concat([this.buffer, chunk])
    while (this.buffer.length >= 5) {
      const type = String.fromCharCode(this.buffer[0])
      const length = this.buffer.readUInt32BE(1)
      if (length > frameLimit) {
        this.finish({ failure: 'sandbox frame is too large', code: 125 })
        return
      }
      if (this.buffer.length < 5 + length) return
      const payload = this.buffer.subarray(5, 5 + length)
      this.buffer = this.buffer.subarray(5 + length)
      this.handle(type, payload)
      if (this.finished) return
    }
  }

  handle(type, payload) {
    switch (type) {
      case 'R':
        if (this.ready) return this.finish({ failure: 'duplicate sandbox ready frame', code: 125 })
        this.ready = true
        this.onReady?.()
        for (const chunk of this.queue.splice(0)) this.sendInput(chunk)
        if (this.stdinEnded) this.send('C')
        return
      case 'F':
        return this.finish({
          failure: payload.toString('utf8').slice(0, 1024).replaceAll('\n', ' '),
          code: 125,
        })
      case 'O':
      case 'D':
        this.onOutput?.(type, payload)
        return
      case 'X':
        if (payload.length !== 4) return this.finish({ failure: 'invalid sandbox exit frame', code: 125 })
        return this.finish({ code: payload.readInt32BE(0) })
      default:
        return this.finish({ failure: 'unexpected sandbox frame', code: 125 })
    }
  }

  finish(outcome) {
    if (this.finished) return
    this.finished = true
    if (outcome?.failure !== undefined || outcome?.code !== undefined) {
      this.trace('channel finish phase=' + this.phase() + ' failure=' + String(outcome.failure ?? '-') + ' code=' + String(outcome.code ?? '-'))
    }
    const resolve = this.resolveSettled
    this.resolveSettled = null
    try { this.socket?.end() } catch {}
    const timer = setTimeout(() => {
      try { this.socket?.destroy() } catch {}
    }, 250)
    if (typeof timer.unref === 'function') timer.unref()
    resolve?.(outcome)
  }
}

export function openSandboxChannel(options) {
  return new DeckSandboxChannel(options)
}

// Standalone connector mode. The in-process executor never spawns this file,
// so this path exists for host-side probes and for an executor that can
// safely spawn `process.execPath` on a non-PRoot platform.
function fail(message) {
  process.stderr.write(`abwrap: ${message}\n`)
  process.exit(125)
}

function main() {
  let request
  try {
    request = decodeRequest(process.argv[2], process.cwd(), process.env)
  } catch (error) {
    fail(error instanceof Error ? error.message : 'invalid request')
  }
  if (socketPath.length === 0) fail('the Android Bash backend socket is not configured')

  let exitCode = null
  let pending = 0
  const channel = new DeckSandboxChannel({
    path: socketPath,
    request,
    onReady: () => process.stdin.resume(),
    onOutput: (type, payload) => {
      const stream = type === 'O' ? process.stdout : process.stderr
      pending += 1
      stream.write(payload, () => {
        pending -= 1
        maybeExit()
      })
    },
  })

  function maybeExit() {
    if (exitCode === null || pending !== 0) return
    process.exitCode = exitCode
    process.exit(exitCode)
  }

  process.stdin.pause()
  channel.settled.then((outcome) => {
    if (outcome.failure !== undefined) process.stderr.write(`abwrap: ${outcome.failure}\n`)
    exitCode = outcome.code ?? (outcome.aborted === true ? 143 : outcome.failure !== undefined ? 125 : 0)
    // Flush already-queued stdout/stderr before exiting; a pipe write may
    // still be buffered when the exit frame arrives.
    const timer = setTimeout(maybeExit, 2_000)
    if (typeof timer.unref === 'function') timer.unref()
    maybeExit()
  })

  process.stdin.on('data', (chunk) => channel.writeInput(chunk))
  process.stdin.on('end', () => channel.endInput())
  process.stdin.on('error', () => channel.endInput())

  for (const signal of ['SIGTERM', 'SIGINT', 'SIGHUP']) {
    process.on(signal, () => {
      channel.cancel()
      process.exit(signal === 'SIGINT' ? 130 : 143)
    })
  }
}

function invokedDirectly() {
  const entry = process.argv[1]
  if (typeof entry !== 'string' || entry.length === 0) return false
  try {
    return resolvePath(entry) === fileURLToPath(import.meta.url)
  } catch {
    return false
  }
}

if (invokedDirectly()) main()
