// Only offer upgrades on the installation's channel. Inventory order is not a
// version guarantee (the registry may put a dist-tag before a newer version).
function parse(value) {
  if (typeof value !== 'string' || value.length > 64) return
  const parts = /^(0|[1-9]\d*)\.(0|[1-9]\d*)\.(0|[1-9]\d*)(?:-dev\.(0|[1-9]\d*))?$/.exec(value)
  if (!parts) return
  const numbers = parts.slice(1).filter(v => v !== undefined).map(Number)
  if (numbers.every(Number.isSafeInteger)) return numbers
}

function newer(a, b) {
  for (let i = 0; i < 4; i++) {
    const x = a[i] ?? Infinity, y = b[i] ?? Infinity
    if (x !== y) return x > y
  }
  return false
}

export function nextVersion(installed, versions) {
  let best = parse(installed), target
  const stable = best?.length === 3
  if (!best) return
  for (const row of versions) {
    const candidate = parse(row?.version)
    if (!candidate || !row.bundle || row.deprecated || row.incompatible ||
        (stable && (candidate.length !== 3 || row.prerelease)) || !newer(candidate, best)) continue
    best = candidate
    target = row.version
  }
  return target
}

// This admits a transport only. Android checks the selected session, terminal
// policy and current tool set again for each request.
export function phoneChannelAvailable(info) {
  return info?.schemaVersion === 1 && Array.isArray(info.tools) &&
    (info.tools.includes('phone_list_apps') || ['available', 'recoverable'].includes(info.androidTerminal?.state))
}

export function phoneIssue(row, stream) {
  if (!row?.installed || row.availability === 'missing') return 'missing'
  if (!row.enabled || row.error) return 'disabled'
  if (!stream) return 'noStream'
  const version = parse(row.version)
  if (version && !newer(version, [0, 6, 14, 8])) return 'upgrade'
}

// Return fixed states only. Gateway diagnostics may contain host paths or registry URLs.
export function pluginProblem(step, error) {
  const detail = [error?.code, error?.message, error?.reason, error?.diagnostic].join(' ')
  if (error?.status === 401 || error?.status === 403 || /PERMISSION_DENIED|FORBIDDEN|UNAUTHORIZED/i.test(detail)) return 'denied'
  if (/CONNECTION_(?:CLOSED|FAILED)|HOST_OFFLINE|TRANSPORT_CLOSED|DISCONNECTED/i.test(detail)) return 'connection'
  if (step === 'versions') {
    if (error?.problem === 'not-updatable') return 'readonly'
    if (error?.problem === 'not-found') return 'notFound'
    if (/TIMED?[ _]?OUT|超时/i.test(detail)) return 'versionTimeout'
  }
  if (step === 'install' && /TIMED?[ _]?OUT|超时/i.test(detail)) return 'installTimeout'
  return step
}

export function resumeAllowed(login, host) {
  return Boolean(host && host.deviceId === login.last?.deviceId &&
    host.membershipId && host.membershipId === login.last.membershipId &&
    host.identityKey && login.pins[host.deviceId] === host.identityKey)
}


// Only the two inventory reads are idempotent. Do not retry an authorization
// error or pass a mutating request through this path.
export async function readInventory(call, method, args, signal, wait) {
  if (method !== 'listBundles' && method !== 'listVersions') throw Error('unexpected method')
  const read = () => call(method, args, method === 'listVersions' ? 30000 : 15000)
  signal.throwIfAborted()
  try { return await read() } catch (error) {
    signal.throwIfAborted()
    if (error.status === 401 || error.status === 403 ||
        !/TIMEOUT|TIMED_OUT|UNAVAILABLE|CONNECTION_FAILED|timed out/i.test(error.code || error.message)) throw error
    await wait()
    signal.throwIfAborted()
    return read()
  }
}

// One user-selected host survives any number of temporary transport failures.
// Only the delay is capped. Space out clients when a shared relay comes back.
export function retrySeconds(attempt, random = Math.random) {
  const ceiling = Math.min(30, 2 ** Math.min(attempt, 5))
  return Math.max(1, Math.ceil(ceiling * (0.6 + 0.4 * random())))
}

export function terminalProblem(error) {
  const code = error?.code
  if (code === 'TOKEN_EXPIRED') return
  if (error?.status === 401 || ['AUTH_INVALID', 'ACCOUNT_AUTH_REQUIRED', 'DEVICE_REVOKED'].includes(code)) return 'expired'
  if (error?.status === 403 || ['MEMBERSHIP_REQUIRED', 'CONNECTION_REJECTED', 'HOST_NOT_TRUSTED',
    'DEVICE_NOT_FOUND', 'CONNECTION_REPLACED'].includes(code)) return 'denied'
  if (['PEER_IDENTITY_MISMATCH', 'INVALID_MESSAGE'].includes(code) || error?.message === 'identity') return 'identity'
  if (code === 'SECURE_CHANNEL_FAILED' && /rejected a frame/.test(error?.message)) return 'identity'
  if (['FEATURE_NOT_SUPPORTED', 'HARNESS_VERSION_INCOMPATIBLE'].includes(code) || error?.message === 'unsupported') return 'unsupported'
  if (error?.message === 'profile') return 'profile'
  if (error?.retryable === false && code !== 'TRANSPORT_CLOSED') return 'denied'
  // The upstream control transport classifies a bare 1002 as terminal. The
  // client socket also uses it for an interrupted network with no reason.
  if (code === 'TRANSPORT_CLOSED' && error.retryable === false &&
      !/closed with code 1002$/.test(error.message)) return 'denied'
}
