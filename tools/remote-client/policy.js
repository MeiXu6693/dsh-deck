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

export function phoneIssue(row, stream) {
  if (!row?.installed) return 'missing'
  if (!row.enabled || row.error) return 'disabled'
  if (!stream) return 'noStream'
  const version = parse(row.version)
  if (version && !newer(version, [0, 6, 14, 8])) return 'upgrade'
}

export function resumeAllowed(login, host) {
  return Boolean(host && host.deviceId === login.last?.deviceId &&
    host.membershipId && host.membershipId === login.last.membershipId &&
    host.identityKey && login.pins[host.deviceId] === host.identityKey)
}

export const retries = [1, 4, 12]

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
