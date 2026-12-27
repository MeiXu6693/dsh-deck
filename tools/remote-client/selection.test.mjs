import { test } from 'node:test'
import { registerHooks } from 'node:module'
import { setImmediate as flush } from 'node:timers/promises'
import assert from 'node:assert/strict'

// Run the actual screen transitions with a one-shot reply per Compose screen.
// Only the platform and upstream APIs are replaced. No network or device is used.
const items = ['A', 'B'].map(name => ({
  deviceId: name, name, identityKey: 'key-' + name, membershipId: 'member-' + name, online: true,
}))
const prompts = []
let screen, answer = false, supported = true, directories = 0
export class RemoteServerApi {
  async deviceDirectory() { directories++; return { items } }
}
export const identityFingerprint = key => key
export async function native(op, data) {
  if (op === 'load') return { state: JSON.stringify({
    phoneSetupDone: true, credentials: { accessTokenExpiresAt: Date.now() + 60000 },
    last: items[0], pins: { A: items[0].identityKey },
  }) }
  if (op === 'setup' && data.kind === 'hosts') {
    screen = Promise.withResolvers()
    return screen.promise
  }
  if (op === 'web.supported') return supported
  if (op === 'connect') {
    prompts.push([data.host, data.automatic])
    return answer
  }
  if (op === 'locations') return { action: 'host', id: 'B' }
  return true
}

// No transport should be created until the user accepts the risk prompt.
const unused = () => { throw Error('unexpected transport or login') }
export {
  unused as default, unused as request, unused as server, unused as Phone, unused as pairComputer,
  unused as AccountTwoFactorRequired, unused as orderedQrProviders, unused as uuidV7,
  unused as ClientSecureTransport, unused as generateKeyPair, unused as AdaptiveTransport,
  unused as DEFAULT_ADAPTIVE_CAPABILITIES, unused as RemoteClientCore, unused as RemoteTypertGateway,
  unused as dshWebGrantSchema, unused as DSH_WEB_CAPABILITY,
}

test('a fresh host choice is accepted after cancelling, backgrounding or failing before selection', async t => {
  const client = new URL('./client.js', import.meta.url).href
  const hooks = registerHooks({
    resolve(id, context, next) {
      if (context.parentURL !== client || id === './policy.js') return next(id, context)
      return { url: import.meta.url, shortCircuit: true }
    },
  })
  t.after(() => hooks.deregister())
  globalThis.window = { addEventListener() {} }
  t.after(() => { delete globalThis.window })
  await import(client)
  await flush()
  assert.deepEqual(prompts, [['A', true]])
  async function choose(action, index) {
    const old = screen
    old.resolve({ action, index })
    await flush()
    assert.notEqual(screen, old, 'the host list must accept a new tap')
  }
  await choose('host', 1)
  await choose('host', 0)
  assert.equal(directories, 1, 'cancel does not require a network round trip')
  answer = 'background'
  await choose('host', 1)
  answer = false
  await choose('manage')
  supported = false
  await choose('host', 0)
  supported = true
  await choose('host', 0)
  assert.deepEqual(prompts.slice(1), [['B', false], ['A', false], ['B', false], ['B', false], ['A', false]])
})
