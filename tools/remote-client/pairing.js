// Mobile side of upstream docs/device-pairing-v1.md. No browser navigation, Web
// login, host confirmation API or alternative session transport is involved.
import { pairingCreatedSchema, pairingStatusSchema } from '@source/plugin/src/pairing-contract.ts'
import { uuidV7 } from '@source/plugin/src/ids.ts'
import { generateKeyPair } from '@ds-harness-remote/crypto'
import { fromBase64Url, toBase64Url } from '@ds-harness-remote/protocol/base64url'
import { x25519 } from '@noble/curves/ed25519'
import { hkdf } from '@noble/hashes/hkdf'
import { hmac } from '@noble/hashes/hmac'
import { sha256 } from '@noble/hashes/sha256'
import { bytesToHex } from '@noble/hashes/utils'
import { native, server } from './network.js'

const prefix = '/api/v1/device-pairing/'
const sleep = ms => new Promise(resolve => setTimeout(resolve, ms))
const utf8 = new TextEncoder()
const fail = reason => { throw new Error(reason) }
function bytes(value) {
  if (typeof value !== 'string' || !/^[\w-]{43}$/.test(value)) fail('invalid')
  const data = fromBase64Url(value)
  if (data.length !== 32 || toBase64Url(data) !== value) fail('invalid')
  return data
}

// Upstream pairingProof(..., 'mobile') from plugin/src/host-pairing.ts,
// using its browser dependencies in place of Node crypto. Sign the exact POST body.
function proof(identity, session, path, body) {
  const secret = bytes(identity.privateKey)
  let shared, key
  try {
    shared = x25519.getSharedSecret(secret, bytes(session.serverPublicKey))
    key = hkdf(sha256, shared, utf8.encode(session.sessionId), utf8.encode('dsh-pairing-v1/mobile'), 32)
    const digest = bytesToHex(sha256(utf8.encode(body)))
    return toBase64Url(hmac(sha256, key, utf8.encode('POST\n' + path + '\n' + digest)))
  } finally {
    secret.fill(0)
    shared?.fill(0)
    key?.fill(0)
  }
}

function parseCode(text) {
  if (typeof text !== 'string' || utf8.encode(text).length > 2048) fail('invalid')
  const ticket = server + '/pair#v1.'
  if (text.startsWith(ticket)) {
    const value = text.slice(ticket.length)
    bytes(value)
    return { ticket: value }
  }
  let parsed
  try { parsed = JSON.parse(text) } catch { fail('invalid') }
  if (parsed?.type !== 'dsh.remote.pairing' || parsed.serverUrl !== server) fail('invalid')
  const { type, serverUrl, ...offer } = parsed
  return { offer }
}

function validate(offer) {
  const result = pairingCreatedSchema.safeParse(offer)
  if (!result.success || result.data.host.role !== 'host') fail('invalid')
  const session = result.data
  bytes(session.serverPublicKey)
  bytes(session.scanSecret)
  bytes(session.host.identityKey)
  return session
}

function same(actual, expected) {
  return actual?.role === expected.role && actual.deviceId === expected.deviceId &&
    actual.identityKey === expected.identityKey
}

async function post(path, body, signature) {
  const { status, text } = await native('api', { method: 'POST', url: server + path, body, proof: signature })
    .catch(() => fail('retry'))
  if (status === 429 || status >= 500) fail('retry')
  const data = JSON.parse(text)
  if (status === 200 || status === 201) return data
  const code = data?.error?.code ?? data?.code
  if (code === 'PAIRING_REQUIRED') fail('required')
  if (status === 409 || code === 'PAIRING_ACCOUNT_CONFLICT') fail('conflict')
  if (status === 404 || status === 410) fail('used')
  fail('pair')
}

// Persist only after the user approves the host. A resumed claim reuses the
// same mobile identity and identical request bytes, never the displayed digits.
export async function pairComputer({ text, resume, login, show, save, active }) {
  let claimed = false, finished = false, cancelled = false, cancel
  const stop = new Promise(resolve => { cancel = () => { cancelled = true; resolve() } })
  async function wait(operation) {
    const result = await Promise.race([operation, stop])
    if (!active() || cancelled) fail('cancel')
    return result
  }
  function pending(kind, data) {
    void show(kind, data).then(action => { if (action?.action === 'cancel') cancel() }, cancel)
  }
  let session, identity, mobile, raw
  function send(action, body = '{}') {
    const path = prefix + 'sessions/' + session.sessionId + '/' + action
    return post(path, body, proof(identity, session, path, body))
  }
  async function request(operation, deadline) {
    while (Date.now() < deadline) {
      if (!await wait(native('foreground'))) { await wait(sleep(1200)); continue }
      try { return await wait(operation()) }
      catch (e) { if (e.message !== 'retry') throw e }
      await wait(sleep(3500))
    }
    fail('used')
  }
  try {
    if (resume) {
      session = validate(resume.session)
      identity = resume.identity
      raw = resume.raw
    } else {
      const { ticket, offer } = parseCode(text)
      if (ticket) {
        if ((await wait(show('origin')))?.action !== 'accept') fail('cancel')
        pending('pairWait')
        session = validate(await request(() => post(prefix + 'resolve', JSON.stringify({ ticket })), Date.now() + 45000))
        if (session.scanSecret !== ticket) fail('invalid')
      } else session = validate(offer)
      if (session.expiresAt <= Date.now()) fail('used')
      identity = login?.identity || { deviceId: uuidV7(), name: 'Deck', platform: 'android', ...generateKeyPair() }
    }
    const host = session.host
    const pin = login?.pins?.[host.deviceId]
    if (host.deviceId === identity.deviceId || host.identityKey === identity.publicKey ||
        (pin && pin !== host.identityKey)) fail('conflict')
    mobile = { deviceId: identity.deviceId, name: identity.name, role: 'client',
      platform: 'android', identityKey: identity.publicKey }
    const recoverUntil = session.expiresAt + 300000
    if (Date.now() >= recoverUntil) fail('used')
    if (!resume) {
      const choice = await wait(show('verifyHost', {
        name: host.name.replace(/[\p{Cc}\p{Cf}]/gu, '').slice(0, 80), deviceId: host.deviceId,
        fingerprint: bytesToHex(sha256(bytes(host.identityKey))),
      }))
      if (choice?.action !== 'accept') fail('cancel')
      if (Date.now() >= session.expiresAt) fail('used')
      raw = JSON.stringify({ scanSecret: session.scanSecret, device: mobile })
      await save({ ...login, pendingPair: { session, identity, raw } })
    }
    pending('pairWait')
    claimed = true
    let first = true
    let approved = false
    if (Date.now() < session.expiresAt) {
      const result = await request(() => send('claim', raw), session.expiresAt).catch(e => {
        if (resume && e.message === 'conflict') return null
        throw e
      })
      if (result) {
        if (result.state !== 'claimed' || result.expiresAt !== session.expiresAt ||
            typeof result.verificationCode !== 'string' || !/^[0-9]{8}$/.test(result.verificationCode)) fail('pair')
        pending('pairCode', { digits: result.verificationCode })
        first = false
      }
    }
    for (;;) {
      if (!first) await wait(sleep(2300))
      first = false
      const result = pairingStatusSchema.parse(await request(() => send('mobile/status'), recoverUntil))
      if (result.sessionId !== session.sessionId || result.expiresAt !== session.expiresAt ||
          !same(result.host, host) || !same(result.mobile, mobile)) fail('conflict')
      if (result.state === 'claimed') continue
      if (result.state === 'approved') {
        if (!approved) pending('pairWait', { approved: true })
        approved = true
        continue
      }
      if (result.state !== 'completed') fail(result.state === 'expired' ? 'used' : 'pair')
      finished = true
      const c = result.credentials
      if (!c || !same(c.device, mobile) || c.inboundOnly || (login && c.account !== login.account)) fail('conflict')
      if (c.tokens.refreshTokenExpiresAt <= Date.now()) fail('used')
      const value = { ...login, account: c.account, identity, credentials: c.tokens,
        pins: { ...login?.pins, [host.deviceId]: host.identityKey } }
      delete value.last
      await show('auth')
      if (!active() || cancelled) fail('cancel')
      await save(value)
      return { value, target: host.deviceId }
    }
  } catch (e) {
    if (claimed && !finished && cancelled) void send('mobile/cancel').catch(() => {})
    if ((claimed || resume) && active() && !finished) await save(login || {})
    throw e
  }
}
