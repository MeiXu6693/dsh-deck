#!/usr/bin/env node
import { connect } from 'node:net'
import { resolve as resolvePath } from 'node:path'
import { fileURLToPath } from 'node:url'

// Android speaks a JSON header followed by framed input, resize and output.
const socketPath = process.env.DECK_ANDROID_SANDBOX_SOCKET ?? ''
const requestLimit = 512 * 1024
const frameLimit = 1024 * 1024
const INPUT_CHUNK = 64 * 1024

export const interactive = Object.freeze(['/bin/bash', '--noprofile', '--norc', '-i'])
export const isInteractive = argv => Array.isArray(argv) && argv.length === interactive.length &&
  interactive.every((arg, index) => arg === argv[index])
export const isBashCommand = argv => Array.isArray(argv) && argv.length === 3 && argv[0] === 'bash' &&
  argv[1] === '-c' && typeof argv[2] === 'string' && argv[2].length > 0 && !argv[2].includes('\0')

const facts = new Set(['DSH_SESSION_ID', 'DSH_PTY_SESSION_ID', 'DSH_SHELL', 'DSH_PROFILE'])
const credentials = new Set(['GH_TOKEN', 'GITHUB_TOKEN', 'GLAB_TOKEN', 'GITLAB_TOKEN'])

// Credentials must be explicitly supplied for this execution. Never copy the host environment.
export function confinedEnvironment(context, explicit) {
  const env = {}
  for (const source of [context, explicit]) {
    for (const [key, value] of Object.entries(source ?? {})) {
      if (!facts.has(key) && !(source === explicit && credentials.has(key))) continue
      if (typeof value === 'string' && !value.includes('\0') && Buffer.byteLength(value) <= 4096) env[key] = value
    }
  }
  return env
}

export function decodeRequest(text, cwd, env) {
  if (typeof text !== 'string' || text.length === 0) throw new Error('missing request')
  const raw = Buffer.from(text, 'base64url')
  if (raw.length > requestLimit) throw new Error('request is too large')
  const request = JSON.parse(raw.toString('utf8'))
  if (request === null || typeof request !== 'object' || request.v !== 1) throw new Error('unsupported request')
  if (typeof request.sessionId !== 'string' || !/^[a-zA-Z0-9_-]{1,128}$/.test(request.sessionId)) throw new Error('invalid session')
  if (request.mode !== 'read-only' && request.mode !== 'workspace-write') throw new Error('invalid mode')
  const pty = isInteractive(request.argv)
  if (!pty && !isBashCommand(request.argv)) throw new Error('invalid command')
  if (typeof cwd !== 'string' || cwd.length === 0 || cwd.length > 4096 || /[\u0000-\u001f]/.test(cwd)) {
    throw new Error('invalid working directory')
  }
  request.cwd = cwd
  request.env = confinedEnvironment(env)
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
    const header = JSON.stringify({ ...request, key: process.env.DECK_ANDROID_SANDBOX_KEY })
    if (Buffer.byteLength(header) > requestLimit) throw new Error('sandbox request is too large')
    socket.write(header + '\n')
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

  resize(cols, rows) {
    if (!Number.isInteger(cols) || !Number.isInteger(rows) || cols < 1 || rows < 1 || cols > 1000 || rows > 1000) {
      throw new Error('invalid terminal dimensions')
    }
    const payload = Buffer.alloc(8)
    payload.writeUInt32BE(cols)
    payload.writeUInt32BE(rows, 4)
    this.send('W', payload)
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
        this.onReady?.(payload)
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

// Standalone connector for older spawn-based callers.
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

  if (isInteractive(request.argv)) {
    request.cols = process.stdout.columns || 80
    request.rows = process.stdout.rows || 24
    if (process.stdin.isTTY) process.stdin.setRawMode(true)
    process.on('SIGWINCH', () => channel.resize(process.stdout.columns || 80, process.stdout.rows || 24))
  }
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
