// Debug-only host guard: loaded via NODE_OPTIONS=--require inside the DSH host.
// Logs child_process calls, uncaught errors and exit reason to stderr (logcat tag WebVerify).
const fs = require('node:fs')
const log = (...args) => {
  try { fs.writeSync(2, '[guard] ' + args.map(a => typeof a === 'string' ? a : String(a)).join(' ') + '\n') } catch {}
}
log("installed pid=" + process.pid + " block=" + String(process.env.DECK_DEBUG_GUARD === "block"))

const cp = require('node:child_process')
const names = ['spawn', 'spawnSync', 'exec', 'execSync', 'execFile', 'execFileSync', 'fork']
for (const name of names) {
  const original = cp[name]
  if (typeof original !== "function") continue
  cp[name] = function patched (...args) {
    const stack = String(new Error().stack || "").split("\n").slice(2, 8).map(s => s.trim()).join(" | ")
    log("child_process." + name, JSON.stringify(args[0] === undefined ? null : args[0]).slice(0, 240), "at", stack.slice(0, 400))
    if (process.env.DECK_DEBUG_GUARD === "block") {
      const error = new Error("[guard] blocked child_process." + name)
      if (name.endsWith("Sync")) throw error
      const target = args[args.length - 1]
      if (typeof target === "function") queueMicrotask(() => target(error))
      return { on() {}, once() {}, kill() {}, stdout: null, stderr: null, stdin: null, pid: -1, exitCode: null, unref() {} }
    }
    return original.apply(this, args)
  }
}

process.on('uncaughtException', error => log('uncaughtException', String(error && error.stack || error)))
process.on('unhandledRejection', error => log('unhandledRejection', String(error && error.stack || error)))
process.on('exit', code => log('exit code=' + String(code)))
for (const signal of ['SIGTERM', 'SIGINT', 'SIGHUP', 'SIGABRT']) process.on(signal, () => log('signal ' + signal))