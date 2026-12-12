import { dshModule } from './deck-runtime.mjs'
const { SandboxUnavailableError, classifyRunnerFailure, matchesSignature } = await dshModule('dsh-sandbox')
const { SandboxBashExecutor } = await dshModule('dsh-bash-sandbox')
const { deadline, timeoutOf } = await dshModule('dsh-timeout')
import { confinedEnvironment, openSandboxChannel } from './deck-android-subprocess.mjs'

process.stderr.write('[deck] plugin deck-android-bash evaluated\n')

export const name = 'deck-android-bash'

const requestLimit = 512 * 1024
// Use the same Android channel even for a one-shot approval. Never spawn an unconfined shell.
class DeckAndroidBashExecutor extends SandboxBashExecutor {
  // DSH 0.2.x routes foreground bash through `execute`; 0.1.x used `run` and
  // `start`. Keep all three so the refusal holds on either Android runtime.
  async execute(spec) {
    process.stderr.write('[deck] bash executor selected, mode=' + String(spec.sandboxPolicy?.mode ?? '<none>') + '\n')
    const policy = spec.sandboxPolicy
    if (policy === undefined) {
      throw new SandboxUnavailableError('read-only', 'Deck Android Bash needs a resolved sandbox policy')
    }
    const mode = policy.mode
    if (mode !== 'read-only' && mode !== 'workspace-write' && mode !== 'danger-full-access') {
      throw new SandboxUnavailableError(mode, 'Deck Android Bash refuses an unknown mode')
    }

    let spawnSignal = spec.signal
    let classify = () => ({ timedOut: false, aborted: spec.signal?.aborted === true })
    let disarm = () => {}
    if (spec.onExpiry === 'kill') {
      const armed = deadline(spec.signal, spec.timeoutMs, 'BASH_TIMEOUT')
      spawnSignal = armed.signal
      classify = () => {
        const timedOut = timeoutOf(armed.signal, 'BASH_TIMEOUT') !== undefined
        return { timedOut, aborted: armed.signal.aborted && !timedOut }
      }
      disarm = () => {
        armed[Symbol.dispose]()
      }
    }

    let confined
    try {
      spawnSignal?.throwIfAborted()
      confined = await this.confine(spec.command, { ...policy, mode }, spawnSignal)
      spawnSignal?.throwIfAborted()
    } catch (error) {
      disarm()
      if (spawnSignal?.aborted === true) {
        const outcome = classify()
        if (outcome.timedOut || outcome.aborted) return settledHandle(spec, mode, outcome)
      }
      throw error
    }

    if (confined === undefined || confined.deck === undefined) {
      disarm()
      throw new SandboxUnavailableError(mode, 'the Deck Android Bash transport is unavailable')
    }

    let request
    try {
      request = buildRequest(confined.deck.request, spec)
    } catch (error) {
      disarm()
      throw error
    }

    return startSandboxRun({
      spec,
      mode,
      confined,
      request,
      signal: spawnSignal,
      classify,
      disarm,
      maxStdoutBytes: this.config.maxOutputBytes.get(),
      maxStderrBytes: this.config.maxOutputBytes.get(),
    })
  }

  async run(spec) {
    return super.run(spec)
  }

  start(spec) {
    return super.start(spec)
  }
}


/** Extend the provider's request with the per-execution cwd and trusted env. */
function buildRequest(base, spec) {
  const cwd = spec.workdir
  if (typeof cwd !== 'string' || cwd.length === 0 || cwd.length > 4096 || /[\u0000-\u001f]/.test(cwd)) {
    throw new Error('Deck Android Bash received an invalid working directory')
  }
  const request = { ...base, cwd, env: confinedEnvironment(spec.dshEnv, spec.env) }
  if (Buffer.byteLength(JSON.stringify(request)) > requestLimit) {
    throw new Error('Deck Android Bash request is too large')
  }
  return request
}

/**
 * Bounded in-memory tail with whole-stream byte offsets. It mirrors the
 * subprocess service's collector, so the bash tool's consuming and
 * non-consuming readers keep their exact `readFrom(byte)` semantics.
 */
class OutputTail {
  constructor(maxBytes) {
    this.maxBytes = Math.max(1, maxBytes)
    this.chunks = []
    this.bytes = 0
    this.total = 0
    this.dropped = false
  }

  push(chunk) {
    this.total += chunk.length
    this.chunks.push(chunk)
    this.bytes += chunk.length
    while (this.bytes > this.maxBytes) {
      const head = this.chunks[0]
      const excess = this.bytes - this.maxBytes
      if (head.length <= excess) {
        this.chunks.shift()
        this.bytes -= head.length
      } else {
        this.chunks[0] = head.subarray(excess)
        this.bytes -= excess
      }
      this.dropped = true
    }
  }

  readFrom(fromByte) {
    const windowStart = this.total - this.bytes
    const buffer = this.chunks.length === 1 ? this.chunks[0] : Buffer.concat(this.chunks)
    const lossy = fromByte < windowStart
    const start = lossy ? 0 : Math.min(buffer.length, Math.max(0, fromByte - windowStart))
    return {
      text: buffer.subarray(start).toString('utf8'),
      nextOffset: this.total,
      lossy,
    }
  }

  finalize() {
    return {
      text: this.readFrom(0).text,
      truncated: this.dropped,
    }
  }
}

/** The settled handle a preparation-time timeout/cancel returns without a process. */
function settledHandle(spec, mode, outcome) {
  const empty = { readFrom: () => ({ text: '', nextOffset: 0, lossy: false }) }
  return {
    status: 'killed',
    exitCode: null,
    signal: null,
    observed: { stdout: empty, stderr: empty },
    done: Promise.resolve(),
    readOutput: () => ({ delta: '', lossy: false }),
    kill: () => false,
    result: () => Promise.resolve({
      exitCode: null,
      signal: null,
      timedOut: outcome.timedOut === true,
      aborted: outcome.aborted === true,
      timeoutMs: spec.timeoutMs,
      stdout: { text: '', truncated: false },
      stderr: { text: '', truncated: false },
      sandbox: { mode, denied: false },
    }),
  }
}

/**
 * Start one already-confined command over the Android socket and return the
 * `ShellProcess` the bash tool and the job registry consume.
 */
function startSandboxRun({ spec, mode, confined, request, signal, classify, disarm, maxStdoutBytes, maxStderrBytes }) {
  const stdout = new OutputTail(spec.stdoutMaxBytes ?? maxStdoutBytes ?? 64 * 1024)
  const stderr = new OutputTail(maxStderrBytes)
  let status = 'running'
  let exitCode = null
  let settled = false
  let rejected = false
  let timedOut = false
  let aborted = false
  let stdoutOffset = 0
  let stderrOffset = 0
  let resultPromise
  let resolveDone
  const done = new Promise((resolve) => {
    resolveDone = resolve
  })

  const proc = {
    status,
    exitCode: null,
    signal: null,
    observed: {
      stdout: { readFrom: (fromByte) => stdout.readFrom(fromByte) },
      stderr: { readFrom: (fromByte) => stderr.readFrom(fromByte) },
    },
    done,
    readOutput: () => {
      const out = stdout.readFrom(stdoutOffset)
      stdoutOffset = out.nextOffset
      const err = stderr.readFrom(stderrOffset)
      stderrOffset = err.nextOffset
      const separator = out.text.length > 0 && !out.text.endsWith('\n') ? '\n' : ''
      return {
        delta: out.text + (err.text.length > 0 ? `${separator}[stderr]\n${err.text}` : ''),
        lossy: out.lossy || err.lossy,
      }
    },
    kill: () => {
      if (settled) return false
      channel.cancel()
      settle({ killed: true })
      return true
    },
    result: () => {
      resultPromise ??= done.then(() => {
        const stderrText = stderr.readFrom(0).text
        if (rejected) {
          const failure = classifyRunnerFailure(exitCode, stderrText, confined.runnerFailureRules ?? [])
          throw new SandboxUnavailableError(mode, failure !== undefined ? failure.detail : 'the Android Bash backend rejected the command')
        }
        if (!timedOut && !aborted) {
          const failure = classifyRunnerFailure(exitCode, stderrText, confined.runnerFailureRules ?? [])
          if (failure !== undefined) throw new SandboxUnavailableError(mode, failure.detail)
        }
        return {
          exitCode,
          signal: null,
          timedOut,
          aborted,
          timeoutMs: spec.timeoutMs,
          stdout: stdout.finalize(),
          stderr: stderr.finalize(),
          sandbox: {
            mode,
            denied: proc.sandbox.denied,
            enforcement: confined.enforcement ?? 'partial',
          },
        }
      })
      return resultPromise
    },
  }

  const settle = (outcome) => {
    if (settled) return
    settled = true
    signal?.removeEventListener('abort', onAbort)
    if (outcome.failed === true) {
      status = 'killed'
      rejected = true
      exitCode = 125
    } else if (outcome.timedOut === true) {
      status = 'killed'
      timedOut = true
      exitCode = null
    } else if (outcome.aborted === true) {
      status = 'killed'
      aborted = true
      exitCode = null
    } else if (outcome.killed === true) {
      status = 'killed'
      exitCode = null
    } else {
      status = 'completed'
      exitCode = outcome.code ?? null
    }
    proc.status = status
    proc.exitCode = exitCode
    const stderrText = stderr.readFrom(0).text
    proc.sandbox = {
      mode,
      denied: !rejected && !timedOut && !aborted && matchesSignature(exitCode, stderrText, confined.denialSignatures ?? []),
      enforcement: confined.enforcement ?? 'partial',
    }
    disarm()
    resolveDone()
  }

  const onAbort = () => {
    if (settled) return
    const outcome = classify()
    channel.cancel()
    settle({ timedOut: outcome.timedOut, aborted: outcome.aborted === true })
  }

  const channel = openSandboxChannel({
    path: confined.deck.socketPath,
    request,
    onOutput: (type, payload) => {
      if (type === 'O') stdout.push(payload)
      else stderr.push(payload)
    },
  })

  channel.settled.then((outcome) => {
    if (settled) return
    if (outcome.failure !== undefined) {
      stderr.push(Buffer.from(`abwrap: ${outcome.failure}\n`))
      settle({ failed: true })
    } else if (outcome.aborted === true) {
      settle({ aborted: true })
    } else {
      settle({ code: outcome.code })
    }
  })

  if (spec.stdin !== undefined) {
    const data = typeof spec.stdin === 'string' ? Buffer.from(spec.stdin, 'utf8') : Buffer.from(spec.stdin)
    if (data.length > 0) channel.writeInput(data)
  }
  channel.endInput()

  if (signal?.aborted === true) {
    onAbort()
  } else {
    signal?.addEventListener('abort', onAbort, { once: true })
  }

  return proc
}

export function apply(ctx, config) {
  ctx.plugin(DeckAndroidBashExecutor, config)
  const limit = entry => (typeof entry?.get === 'function' ? entry.get() : entry) ?? null
  const limits = {
    timeoutMs: limit(config?.timeoutMs),
    maxOutputBytes: limit(config?.maxOutputBytes),
  }
  // The control plugin is a sibling; keep a process-wide fallback in case the
  // service registry does not expose it across plugin scopes during a reload.
  globalThis.__deckBashLimits = limits
  try {
    ctx.provide('deckBashLimits', limits)
  } catch {
    // A previous instance still owns the service; the global carries the value.
  }
  process.stderr.write('[deck] bash executor registered\n')
}
