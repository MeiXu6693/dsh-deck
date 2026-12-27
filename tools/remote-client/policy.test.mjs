import { test } from 'node:test'
import assert from 'node:assert/strict'
import { nextVersion, phoneIssue, resumeAllowed } from './policy.js'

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
  assert.equal(phoneIssue({ ...row, enabled: false }, true), 'disabled')
  assert.equal(phoneIssue(row, false), 'noStream')
  assert.equal(phoneIssue(row, true), undefined)
  assert.equal(phoneIssue({ ...row, version: '0.6.14-dev.8' }, true), 'upgrade')
  assert.equal(phoneIssue({ ...row, version: '0.6.14' }, true), undefined)
})
test('only the previously verified device and membership may resume', () => {
  const host = { deviceId: 'a', membershipId: '1', identityKey: 'old' }
  const saved = { last: host, pins: { a: 'old' } }
  assert.equal(resumeAllowed(saved, host), true)
  for (const key of Object.keys(host)) assert.equal(resumeAllowed(saved, { ...host, [key]: 'other' }), false)
  assert.equal(resumeAllowed({ ...saved, last: undefined }, host), false)
})
