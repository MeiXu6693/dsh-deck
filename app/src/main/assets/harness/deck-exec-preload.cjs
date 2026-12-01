// deck-exec-preload.cjs — 把 child_process.spawn 收口到 Android sandbox socket。
// 只在有 DECK_ANDROID_SANDBOX_SOCKET 时生效;没有 socket 就完全不动原行为。
'use strict'
const net = require('node:net')
const { PassThrough } = require('node:stream')
const { EventEmitter } = require('node:events')
const cp = require('node:child_process')

const SOCKET = process.env.DECK_ANDROID_SANDBOX_SOCKET || ''
const FRAME_LIMIT = 1024 * 1024
const INPUT_CHUNK = 64 * 1024

class Channel {
  constructor(path, request, onFrame) {
    this.path = path; this.request = request; this.onFrame = onFrame
    this.buffer = Buffer.alloc(0); this.ready = false; this.finished = false
    this.queue = []; this.stdinEnded = false; this.sent = false
    this.socket = net.connect(path)
    this.socket.on('connect', () => { this.sent = true; this.socket.write(JSON.stringify(this.request) + '\n') })
    this.socket.on('data', (chunk) => this.ingest(chunk))
    this.socket.on('error', (error) => this.finish({ failure: String(error?.code || error) }))
    this.socket.on('close', () => this.finish({ failure: 'sandbox channel closed' }))
  }
  send(type, payload = Buffer.alloc(0)) {
    if (this.finished || !this.sent) return
    const frame = Buffer.allocUnsafe(5 + payload.length)
    frame[0] = type.charCodeAt(0); frame.writeUInt32BE(payload.length, 1); payload.copy(frame, 5)
    this.socket.write(frame)
  }
  writeInput(chunk) {
    const data = Buffer.isBuffer(chunk) ? chunk : Buffer.from(chunk)
    if (!data.length || this.finished) return
    if (!this.ready) { this.queue.push(data); return }
    for (let i = 0; i < data.length; i += INPUT_CHUNK) this.send('I', data.subarray(i, Math.min(data.length, i + INPUT_CHUNK)))
  }
  endInput() { this.stdinEnded = true; if (this.ready) this.send('C') }
  cancel() { this.finish({ aborted: true }) }
  ingest(chunk) {
    this.buffer = this.buffer.length ? Buffer.concat([this.buffer, chunk]) : chunk
    while (this.buffer.length >= 5) {
      const type = String.fromCharCode(this.buffer[0]); const length = this.buffer.readUInt32BE(1)
      if (length > FRAME_LIMIT) return this.finish({ failure: 'frame too large' })
      if (this.buffer.length < 5 + length) return
      const payload = this.buffer.subarray(5, 5 + length); this.buffer = this.buffer.subarray(5 + length)
      if (type === 'R') { this.ready = true; for (const q of this.queue.splice(0)) this.writeInput(q); if (this.stdinEnded) this.send('C') }
      else if (type === 'F') this.finish({ failure: payload.toString('utf8').slice(0, 512) })
      else if (type === 'O' || type === 'D') this.onFrame(type, payload)
      else if (type === 'X' && payload.length === 4) this.finish({ code: payload.readInt32BE(0) })
      else this.finish({ failure: 'unexpected frame' })
      if (this.finished) return
    }
  }
  finish(outcome) {
    if (this.finished) return
    this.finished = true
    try { this.socket.end() } catch {}
    this.onEnd(outcome)
  }
}

function socketSpawn(command, args, options) {
  try { process.stderr.write('[deck] exec via socket: ' + command + '\n') } catch {}
  const child = new EventEmitter()
  const stdout = new PassThrough(); const stderr = new PassThrough(); const stdin = new PassThrough()
  child.stdout = stdout; child.stderr = stderr; child.stdin = stdin
  child.pid = -1; child.killed = false; child.spawnfile = command; child.spawnargs = [command, ...args]
  let channel
  child.kill = () => { child.killed = true; try { channel.cancel() } catch {}; return true }
  stdin.on('data', (chunk) => channel && channel.writeInput(chunk))
  stdin.on('end', () => channel && channel.endInput())
  const request = {
    v: 1, sessionId: options.sessionId || process.env.DECK_SESSION_ID || 'preload',
    mode: options.mode || 'workspace-write',
    argv: [command, ...args],
    env: {}, cwd: options.cwd || process.cwd(),
  }
  channel = new Channel(SOCKET, request, (type, payload) => {
    if (type === 'O') stdout.write(payload); else stderr.write(payload)
  })
  channel.onEnd = (outcome) => {
    stdout.end(); stderr.end()
    if (outcome && outcome.failure !== undefined && outcome.failure !== 'sandbox channel closed') {
      child.emit('error', new Error('sandbox: ' + outcome.failure))
      child.emit('close', null, null)
      return
    }
    const code = outcome && outcome.code !== undefined ? outcome.code : 125
    child.emit('exit', code, null); child.emit('close', code, null)
  }
  process.nextTick(() => child.emit('spawn'))
  return child
}

function socketExecFile(file, args, options, callback) {
  if (typeof args === 'function') { callback = args; args = []; options = {} }
  else if (typeof options === 'function') { callback = options; options = {} }
  const child = socketSpawn(file, Array.isArray(args) ? args : [], options || {})
  let out = ''; let err = ''; let settled = false
  const finish = (error, code) => {
    if (settled) return
    settled = true
    if (error) return callback?.(error, out, err)
    if (code !== 0) {
      const failure = new Error('Command failed: ' + file)
      failure.code = code
      return callback?.(failure, out, err)
    }
    callback?.(null, out, err)
  }
  child.stdout.on('data', (chunk) => { out += chunk.toString() })
  child.stderr.on('data', (chunk) => { err += chunk.toString() })
  child.on('error', (error) => finish(error, null))
  child.on('close', (code) => finish(null, code))
  return child
}

const originalSpawn = cp.spawn
const originalExecFile = cp.execFile
const originalExec = cp.exec

// 只接管运行时/配置目录下的绝对路径：host 自己的其它 spawn（node 子进程、探针）仍走原生，
// 避免把不认识的世界塞进 Android socket。裸命令（git 等）留给后续 provider 解析。
function deckRoute(command) {
  return typeof command === 'string' && command.startsWith('/opt/')
}

if (SOCKET) {
  cp.spawn = function patchedSpawn(command, args, options) {
    if (!deckRoute(command)) return originalSpawn.call(cp, command, args, options)
    return socketSpawn(command, Array.isArray(args) ? args : [], options || {})
  }
  cp.execFile = function patchedExecFile(file, args, options, callback) {
    if (!deckRoute(file)) return originalExecFile.call(cp, file, args, options, callback)
    return socketExecFile(file, args, options, callback)
  }
  cp.exec = function patchedExec(command, options, callback) {
    if (typeof options === 'function') { callback = options; options = {} }
    // host 自己的 shell 调用保持原样；只有明确在运行时目录下的命令才改道。
    const isDeck = typeof command === 'string' && command.includes('/opt/')
    if (!isDeck) return originalExec.call(cp, command, options, callback)
    return socketExecFile('/system/bin/sh', ['-c', command], options || {}, callback)
  }
  try { require('node:module').syncBuiltinESMExports() } catch {}
}
