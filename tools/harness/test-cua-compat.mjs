// Exercise the preload patch against the installed official @deepseek-ai/dsh-cua package.
import assert from 'node:assert/strict'
import { execFileSync } from 'node:child_process'
import { cpSync, mkdtempSync, readFileSync, rmSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join, resolve } from 'node:path'
import { fileURLToPath } from 'node:url'
import test from 'node:test'

const runtime = resolve(process.env.DECK_HARNESS_RUNTIME ?? import.meta.dirname)
const asset = fileURLToPath(new URL('../../app/src/main/assets/harness/deck-cua-compat.cjs', import.meta.url))
const source = join(runtime, 'node_modules/@deepseek-ai/dsh-cua')

test('startup preload patches official dsh-cua once and is idempotent', () => {
  const root = mkdtempSync(join(tmpdir(), 'deck-cua-compat-'))
  try {
    const target = join(root, 'node_modules/@deepseek-ai/dsh-cua')
    cpSync(source, target, { recursive: true })
    const run = () => execFileSync(process.execPath, ['--require', asset, '-e', '0'], {
      env: { ...process.env, DECK_HARNESS_RUNTIME: root }, stdio: 'pipe',
    })
    run()
    const host = readFileSync(join(target, 'lib/index.js'), 'utf8')
    const client = readFileSync(join(target, 'lib/client.js'), 'utf8')
    assert.ok(host.startsWith('/* deck-cua-external-compat */'))
    assert.ok(client.startsWith('/* deck-cua-external-compat */'))
    assert.match(host, /externalSystemPermissions/)
    assert.match(client, /systemReady\(system\)/)
    assert.match(client, /platform===\`external\`/)
    run()
    assert.equal(readFileSync(join(target, 'lib/index.js'), 'utf8'), host)
    assert.equal(readFileSync(join(target, 'lib/client.js'), 'utf8'), client)
  } finally {
    rmSync(root, { recursive: true, force: true })
  }
})
