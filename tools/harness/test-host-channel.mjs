// Exercise the real host preload and the one-use channel with disposable values.
import assert from 'node:assert/strict'
import { spawnSync } from 'node:child_process'
import { randomUUID } from 'node:crypto'
import { existsSync, mkdtempSync, rmSync, writeFileSync } from 'node:fs'
import { join } from 'node:path'
import { tmpdir } from 'node:os'
import test from 'node:test'
import { fileURLToPath } from 'node:url'

const assets = fileURLToPath(new URL('../../app/src/main/assets/harness/', import.meta.url))
function preload(t, payload, script) {
  const profile = randomUUID()
  const startup = '/tmp/.deck-phone-secret-' + profile + '.json'
  const home = mkdtempSync(join(tmpdir(), 'deck-channel-'))
  t.after(() => {
    rmSync(home, { force: true, recursive: true })
    rmSync(startup, { force: true })
  })
  writeFileSync(startup, payload, { mode: 0o600, flag: 'wx' })
  const result = spawnSync(process.execPath, [
    '--require', join(assets, 'android-session-publish.cjs'), '-e', script, '--', '--profile', profile,
  ], { cwd: assets, env: { DSH_HOME: home }, timeout: 10000, encoding: 'utf8' })
  assert.equal(result.status, 0, 'The isolated DSH preload process failed')
  assert.equal(existsSync(startup), false)
  return result.stdout + result.stderr
}

test('the host consumes its startup file once and redacts both streams', t => {
  const values = { hostId: randomUUID(), control: { url: randomUUID(), authorization: randomUUID() }, phone: {
    url: 'http://127.0.0.1/' + randomUUID(), authorization: 'Bearer ' + randomUUID(),
  }, settings: { authorization: 'Bearer ' + randomUUID() } }
  const output = preload(t, JSON.stringify({ version: 1, ...values }), [
    "const channel = require('./deck-phone-channel.cjs')",
    "const input = channel.read()",
    "channel.install({version: 2})",
    "if (channel.read() !== input || !input.phone) process.exit(1)",
    "const data = JSON.stringify(input)",
    "process.stdout.write(data)",
    "process.stderr.write(Buffer.from(input.phone.authorization.slice(7)))",
    "if (JSON.stringify(process.env).includes(input.hostId)) process.exit(2)",
  ].join('\n'))
  assert.ok(output.includes('[REDACTED]'))
  for (const value of [values.control.url, values.control.authorization, values.hostId, values.phone.url,
    values.phone.authorization.slice(7), values.settings.authorization.slice(7)]) {
    assert.ok(!output.includes(value), 'Startup information appeared in host output')
  }
})

test('unknown or malformed payloads leave the channel unavailable', t => {
  for (const data of ['{', 'null', '{"version":2}']) {
    preload(t, data, "if (require('./deck-phone-channel.cjs').read() !== undefined) process.exit(1)")
  }
})
