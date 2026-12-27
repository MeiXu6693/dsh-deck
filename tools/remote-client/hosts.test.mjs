import { test } from 'node:test'
import assert from 'node:assert/strict'
import { addPair, forget, hostsOf, readHosts, signOut, sourceFor, summaries } from './hosts.js'

const host = id => ({ deviceId: id, identityKey: 'pin-' + id, name: 'Computer ' + id, online: true })
function setup() {
  let state = { credentials: {}, identity: { deviceId: 'login' }, hosts: [host('A')],
    pins: { A: 'pin-A' }, resume: { A: {}, B: {}, C: {}, web: {} },
    sites: [{ deviceId: 'web', name: 'Web', root: 'https://example.invalid/', official: true }] }
  for (const id of ['B', 'C']) state = addPair(state, host(id), { deviceId: 'id-' + id },
    { tokens: { accessToken: 'test-' + id }, account: 'group-' + id })
  return state
}

test('logging out preserves both independent pairings and the official browser location', () => {
  const login = setup()
  login.last = host('B')
  assert.equal(sourceFor(login, 'A'), login)
  assert.equal(sourceFor(login, 'B').identity.deviceId, 'id-B')
  assert.equal(sourceFor(login, 'C').identity.deviceId, 'id-C')
  signOut(login)
  assert.equal(login.credentials, undefined)
  assert.equal(login.identity, undefined)
  assert.equal(sourceFor(login, 'A'), undefined)
  assert.deepEqual(hostsOf(login).map(x => x.deviceId), ['web', 'B', 'C'])
  assert.deepEqual(Object.keys(login.resume), ['B', 'C', 'web'])
  assert.equal(login.last.deviceId, 'B')
  assert.equal(sourceFor(login, 'B').credentials.accessToken, 'test-B')
})

test('reset only clears trust and session, removal also drops that credential', () => {
  const login = setup()
  login.last = host('B')
  forget(login, 'B', false)
  assert.equal(login.pins.B, undefined)
  assert.equal(login.last, undefined)
  assert.ok(sourceFor(login, 'B').credentials)
  forget(login, 'B', true)
  assert.deepEqual(hostsOf(login).map(x => x.deviceId), ['web', 'A', 'C'])
  assert.equal(login.pins.C, 'pin-C')
  forget(login, 'web', false)
  assert.equal(login.sites.length, 1)
  forget(login, 'web', true)
  assert.equal(login.sites.length, 0)
  assert.equal(login.pairs.length, 1)
})

test('an unavailable account does not block a paired host, probes are independent and never expose credentials', async () => {
  const login = setup(), calls = [], detected = []
  login.pairs[0].alias = 'Office'
  const query = async source => {
    calls.push(source.identity.deviceId)
    if (source === login) throw Error('offline')
    return { items: [host('B'), host('C'), host('other')] }
  }
  const hosts = await readHosts(login, query, undefined, () => true, rows => detected.push(...rows))
  assert.deepEqual(calls, ['login','id-B','id-C'])
  assert.equal(hosts.find(row => row.deviceId === 'A').online, undefined)
  assert.equal(hosts.find(row => row.deviceId === 'B').name, 'Office')
  assert.deepEqual(detected.map(row => row.deviceId), ['B', 'C'])
  assert.doesNotMatch(JSON.stringify(summaries(hosts)), /identity|credentials|tokens|test-/i)
  calls.length = 0
  await readHosts(login, query, 'C', () => true)
  assert.deepEqual(calls, ['id-C'])
  await assert.rejects(readHosts(login, query, 'A', () => true), /offline/)
})

test('stale presence never verifies a revoked host or overwrites a later choice', async () => {
  const login = setup()
  const before = JSON.stringify(login)
  const late = await readHosts(login, async () => ({ items: [host('other')] }), undefined, () => false)
  assert.deepEqual(late, [])
  assert.equal(JSON.stringify(login), before)
  assert.deepEqual(await readHosts(login, async () => ({items:[]}), 'B', () => true), [])
  const rows = await readHosts(login, async () => ({ items: [host('B')] }), undefined, () => true)
  assert.equal(rows.filter(row => row.deviceId === 'B').length, 1)
  assert.equal(rows.find(row => row.deviceId === 'B').paired, true)
})
