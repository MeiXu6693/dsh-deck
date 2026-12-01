// DSH invokes pnpm by name. Use the packaged JS CLI with the same Node as the host.
'use strict'
const cp = require('node:child_process')
const { syncBuiltinESMExports } = require('node:module')

const cli = process.env.DECK_PNPM_CLI
if (cli) {
  for (const method of ['spawn', 'spawnSync']) {
    const original = cp[method]
    cp[method] = function (file, args, options) {
      if (file !== 'pnpm') return original.call(this, file, args, options)
      const pnpmArgs = Array.isArray(args) ? [cli, ...args] : [cli]
      return original.call(this, process.execPath, pnpmArgs, Array.isArray(args) ? options : args ?? options)
    }
  }
  syncBuiltinESMExports()
}
