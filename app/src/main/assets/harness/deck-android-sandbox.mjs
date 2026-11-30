import { SandboxProvider, SandboxUnavailableError } from '/opt/deck-harness/node_modules/@deepseek-ai/dsh-sandbox/lib/index.js'
import LocalSandboxProvider from '/opt/deck-harness/node_modules/@deepseek-ai/dsh-sandbox-local/lib/index.js'
import { existsSync, statSync } from 'node:fs'

// The host's stderr is teed to no_backup/dsh-host/host-stderr.log, so these lines
// are the on-device proof of whether the loader resolved this row at all.
process.stderr.write('[deck] plugin deck-android-sandbox evaluated\n')

export const name = 'deck-android-sandbox'

const socketPath = process.env.DECK_ANDROID_SANDBOX_SOCKET ?? ''
const connector = '/opt/deck-config/deck-android-subprocess.mjs'
const requestLimit = 512 * 1024

// DSH's bash executor hands us `bash -c <command>`. The Android side runs the
// command through /system/bin/sh outside PRoot, so arbitrary argv is refused
// rather than translated: the tool has no way to name another executable.
function validate(argv) {
  if (!Array.isArray(argv) || argv.length !== 3 || argv[0] !== 'bash' || argv[1] !== '-c') {
    throw new Error('Deck Android Bash only confines the native bash -c command')
  }
  const command = argv[2]
  if (typeof command !== 'string' || command.length === 0 || command.includes('\u0000')) {
    throw new Error('Deck Android Bash received an invalid command')
  }
  if (Buffer.byteLength(JSON.stringify({ argv })) > requestLimit) {
    throw new Error('Deck Android Bash command is too large')
  }
}

class DeckAndroidSandboxProvider extends SandboxProvider {
  confine(argv, policy, signal) {
    process.stderr.write('[deck] sandbox confine selected, mode=' + String(policy.mode) + '\n')
    if (socketPath.length === 0) {
      throw new SandboxUnavailableError(policy.mode, 'the Deck Android Bash backend socket is not configured')
    }
    if (policy.mode !== 'read-only' && policy.mode !== 'workspace-write' && policy.mode !== 'danger-full-access') {
      throw new SandboxUnavailableError(policy.mode, 'Deck Android Bash refuses an unknown mode')
    }
    validate(argv)
    signal?.throwIfAborted()

    // The session id is the only trusted selector. Android resolves its
    // persisted cwd from DSH and validates the executor's cwd against that
    // directory before starting abwrap. `deck` carries the same request to the
    // in-process executor: DSH's host runs inside PRoot on the phone and PRoot
    // terminates the tracee when it installs a nested spawn, so the confined
    // bash must not create a connector process. `argv` stays populated for the
    // spawn-shaped sandbox seam contract and for the standalone connector.
    const request = {
      v: 1,
      sessionId: policy.sessionId ?? null,
      root: typeof policy.workspaceRoot === 'string' ? policy.workspaceRoot : null,
      mode: policy.mode,
      argv: [...argv],
    }

    // Decide whether PRoot shows this process the socket at all: stat goes through
    // the guest path translation, connect may not. Both outcomes are diagnostics.
    let view = 'unknown'
    try {
      view = existsSync(socketPath) ? (statSync(socketPath).isSocket() ? 'socket' : 'not-a-socket') : 'missing'
    } catch (error) {
      view = 'stat-error:' + String(error?.code ?? error)
    }
    process.stderr.write('[deck] sandbox confine mode=' + String(policy.mode) + ' path=' + socketPath + ' view=' + view + '\n')

    return {
      argv: [process.execPath, connector, Buffer.from(JSON.stringify(request), 'utf8').toString('base64url')],
      enforcement: 'full',
      // abwrap turns a denied mutation into EROFS; the shell surfaces the
      // kernel's text. Keep this to the dialect abwrap actually produces.
      denialSignatures: ['read-only file system'],
      runnerFailureRules: [{ fatalSignatures: ['deckrun: ', 'abwrap: '] }],
      deck: { socketPath, request },
    }
  }
}

export function apply(ctx) {
  // The Android host always sets the socket. Any other configuration fails
  // closed through `confine` instead of silently selecting the stock local
  // backend, which would run commands outside abwrap. Host-side development
  // must opt in explicitly.
  if (socketPath.length === 0 && process.env.DECK_ANDROID_SANDBOX_ALLOW_LOCAL === '1') {
    ctx.plugin(LocalSandboxProvider)
    process.stderr.write('[deck] sandbox provider registered: local (explicit opt-in)\n')
    return
  }
  ctx.plugin(DeckAndroidSandboxProvider)
  process.stderr.write('[deck] sandbox provider registered: android socket=' + (socketPath.length === 0 ? '<empty>' : socketPath) + '\n')
}
