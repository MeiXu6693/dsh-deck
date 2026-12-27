// Credentials for a QR-bound device and an account login have different
// lifetimes. An account refresh must never replace a pairing or a Web login.
export function addPair(state, host, identity, grant) {
  const old = state?.pairs?.find(pair => pair.deviceId === host.deviceId)
  const pair = {
    deviceId: host.deviceId, name: host.name, alias: old?.alias,
    account: grant.account, credentials: grant.tokens, identity,
  }
  const pairs = (state?.pairs || []).filter(row => row !== old)
  return { ...state, pairs: [...pairs, pair], pins: { ...state?.pins, [host.deviceId]: host.identityKey } }
}

export function sourceFor(state, id) {
  const pair = state?.pairs?.find(item => item.deviceId === id)
  return pair || (state?.credentials ? state : undefined)
}

// This is the complete schema allowed across the display port.
export function summaries(items) {
  return items.map(({ deviceId, name, online, root, official, paired }) =>
    official ? { deviceId, name, root, official } : { deviceId, name, online, paired })
}

export function hostsOf(state, refreshed = []) {
  const hosts = new Map()
  for (const row of state?.hosts || []) hosts.set(row.deviceId, { ...row, online: undefined })
  for (const pair of state?.pairs || []) hosts.set(pair.deviceId, {
    deviceId: pair.deviceId, name: pair.alias || pair.name, paired: true,
  })
  for (const row of refreshed) {
    const previous = hosts.get(row.deviceId)
    if (!previous?.paired || row.paired) hosts.set(row.deviceId, row)
  }
  return [...(state?.sites || []), ...hosts.values()]
}

export function forget(state, id, remove) {
  if (remove) {
    if (state.pairs) state.pairs = state.pairs.filter(row => row.deviceId !== id)
    if (state.sites) state.sites = state.sites.filter(row => row.deviceId !== id)
  }
  if (state.pins) delete state.pins[id]
  if (state.pluginHint) delete state.pluginHint[id]
  if (state.resume) delete state.resume[id]
  if (state.last?.deviceId === id) delete state.last
}

export function signOut(state) {
  const paired = new Set(state.pairs?.map(row => row.deviceId))
  const keep = new Set([...paired, ...(state.sites || []).map(row => row.deviceId)])
  for (const map of [state.resume, state.pins, state.pluginHint]) {
    if (map) for (const id of Object.keys(map)) if (!keep.has(id)) delete map[id]
  }
  if (state.last && !keep.has(state.last.deviceId)) delete state.last
  delete state.account
  delete state.identity
  delete state.credentials
  delete state.hosts
}

// A stale or unavailable directory is never an identity assertion. When a
// target was selected, only that credential is needed (unrelated hosts can be down).
export async function readHosts(state, query, target, active, notify) {
  const sources = target ? [sourceFor(state, target)].filter(Boolean)
    : [...(state.credentials ? [state] : []), ...(state.pairs || [])]
  const results = await Promise.allSettled(sources.map(async source => {
    const directory = await query(source)
    if (!active()) return []
    let rows
    if (source === state) {
      rows = directory.items
      state.hosts = summaries(rows)
    } else {
      const row = directory.items.find(item => item.deviceId === source.deviceId)
      if (!row) return []
      source.name = row.name
      rows = [{ ...row, paired: true, name: source.alias || row.name }]
    }
    notify?.(summaries(rows))
    return rows
  }))
  if (!active()) return []
  if (target && results[0]?.status === 'rejected') throw results[0].reason
  if (results.length && !state.sites?.length && results.every(row => row.status === 'rejected'))
    throw results[0].reason
  const fresh = results.flatMap(result => result.status === 'fulfilled' ? result.value : [])
  if (target && !fresh.some(row => row.deviceId === target)) return []
  return hostsOf(state, fresh)
}
