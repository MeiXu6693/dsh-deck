import { test } from 'node:test'
import assert from 'node:assert/strict'
import { nextVersion, phoneChannelAvailable, phoneIssue, pluginProblem, readInventory, resumeAllowed, retrySeconds, terminalProblem } from './policy.js'

test('terminal recovery may bind without offering phone UI tools', () => {
  const info = { schemaVersion: 1, tools: [] }
  for (const state of ['available', 'recoverable']) {
    assert.equal(phoneChannelAvailable({ ...info, androidTerminal: { state } }), true)
  }
  for (const state of [undefined, 'off', 'unavailable', 'unknown', 'invalid']) {
    assert.equal(phoneChannelAvailable({ ...info, androidTerminal: { state } }), false)
  }
  assert.equal(phoneChannelAvailable({ ...info, tools: ['phone_list_apps'] }), true)
  assert.equal(phoneChannelAvailable({ ...info, tools: ['phone_tap'] }), false)
  assert.equal(phoneChannelAvailable({ schemaVersion: 2, tools: ['phone_list_apps'] }), false)
  assert.equal(phoneChannelAvailable({ schemaVersion: 1, androidTerminal: { state: 'available' } }), false)
})

test('select only newer compatible bundles without opting stable users into dev', () => {
  const rows = ['0.6.13','0.6.14-dev.9','0.6.14-dev.11','0.6.14-dev.2','0.6.14','0.6.15-dev.1'].map(version => ({ version, bundle: true }))
  rows.push({ version: '1.0.0', bundle: true, incompatible: true }, { version: '1.2.0', bundle: true, deprecated: true })
  assert.equal(nextVersion('0.6.13', rows), '0.6.14')
  assert.equal(nextVersion('0.6.14', rows), undefined)
  assert.equal(nextVersion('0.6.14-dev.8', rows.slice(0, 4)), '0.6.14-dev.11')
  assert.equal(nextVersion('0.6.14-dev.8', rows), '0.6.15-dev.1')
  assert.equal(nextVersion('0.6.14-dev.12', rows.slice(0, 4)), undefined)
})
test('upstream capability and bridge availability are separate from Web', () => {
  const row = { installed: true, enabled: true, version: '0.6.14-dev.9' }
  assert.equal(phoneIssue(null, true), 'missing')
  assert.equal(phoneIssue({ ...row, availability: 'missing' }, true), 'missing')
  assert.equal(phoneIssue({ ...row, enabled: false }, true), 'disabled')
  assert.equal(phoneIssue(row, false), 'noStream')
  assert.equal(phoneIssue(row, true), undefined)
  assert.equal(phoneIssue({ ...row, version: '0.6.14-dev.8' }, true), 'upgrade')
  assert.equal(phoneIssue({ ...row, version: '0.6.14' }, true), undefined)
})
test('update errors name the failed step without echoing host diagnostics', () => {
  const timeout = { problem: 'network', reason: 'pnpm view timed out after 20000ms at https://host.invalid/private' }
  assert.equal(pluginProblem('versions', timeout), 'versionTimeout')
  assert.equal(pluginProblem('versions', { problem: 'not-updatable' }), 'readonly')
  assert.equal(pluginProblem('versions', { problem: 'not-found' }), 'notFound')
  assert.equal(pluginProblem('versions', { problem: 'network' }), 'versions')
  assert.equal(pluginProblem('versions', { code: 'RPC_TIMEOUT' }), 'versionTimeout')
  assert.equal(pluginProblem('install', { code: 'RPC_TIMEOUT' }), 'installTimeout')
  assert.equal(pluginProblem('inventory', { status: 403 }), 'denied')
  assert.equal(pluginProblem('versions', { code: 'HOST_OFFLINE' }), 'connection')
  assert.equal(pluginProblem('unverified', { message: 'unknown /private/fixture' }), 'unverified')
})
test('only the previously verified device and membership may resume', () => {
  const host = { deviceId: 'a', membershipId: '1', identityKey: 'old' }
  const saved = { last: host, pins: { a: 'old' } }
  assert.equal(resumeAllowed(saved, host), true)
  for (const key of Object.keys(host)) assert.equal(resumeAllowed(saved, { ...host, [key]: 'other' }), false)
  assert.equal(resumeAllowed({ ...saved, last: undefined }, host), false)
})
test('retry only transient reads, never retry a write, rejected grant, or stale connection', async () => {
  const controller = new AbortController()
  const { signal } = controller
  let calls = 0
  const wait = async () => {}
  const read = async () => { if (++calls % 2) throw Error('RPC_TIMEOUT'); return 'listed' }
  assert.equal(await readInventory(read, 'listVersions', {}, signal, wait), 'listed')
  assert.equal(calls, 2)
  await assert.rejects(readInventory(read, 'updateBundle', {}, signal, wait))
  assert.equal(calls, 2)
  const denied = async () => { calls++; throw Error('PERMISSION_DENIED') }
  await assert.rejects(readInventory(denied, 'listBundles', {}, signal, wait))
  assert.equal(calls, 3)
  await assert.rejects(readInventory(denied, 'listVersions', {}, signal, wait))
  await assert.rejects(readInventory(read, 'listBundles', {}, signal, async () => controller.abort()))
  assert.equal(calls, 5)
})

test('ordinary outages retry indefinitely while explicit refusals stop', () => {
  for (const n of [0, 1, 2, 3, 8, 10000]) {
    assert.ok(retrySeconds(n) >= 1 && retrySeconds(n) <= 30)
  }
  assert.equal(retrySeconds(100, () => 1), 30)
  for (const code of ['HOST_OFFLINE', 'CONNECTION_FAILED', 'RPC_TIMEOUT', 'TOKEN_EXPIRED']) {
    assert.equal(terminalProblem({ code }), undefined)
  }
  assert.equal(terminalProblem({ code: 'TRANSPORT_CLOSED', retryable: false, message: 'WebSocket closed with code 1002' }), undefined)
  assert.equal(terminalProblem({ code: 'TRANSPORT_CLOSED', retryable: false, message: 'rejected' }), 'denied')
  assert.equal(terminalProblem({ code: 'PEER_IDENTITY_MISMATCH' }), 'identity')
  for (const code of ['DEVICE_REVOKED', 'MEMBERSHIP_REQUIRED', 'CONNECTION_REPLACED', 'AUTH_INVALID']) {
    assert.ok(terminalProblem({ code }))
  }
})
