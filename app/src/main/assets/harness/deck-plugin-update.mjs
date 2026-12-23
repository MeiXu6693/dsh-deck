// Android Use's Android host bridge is updated through DSH's plugin manager.
// Keep the discovery and target selection separate from the control socket so
// the host can reuse the same version rules the plugin page sees.
export const BRIDGE_PLUGIN = 'dsh-deck-bridge'
const PLUGIN_VERSION = /^\d+\.\d+\.\d+(?:-[0-9A-Za-z.-]+)?$/

export async function bridgePluginStatus(manager, refuse) {
  const fail = refuse ?? ((code, message) => { throw new Error(message) })
  const [bundles, versions] = await Promise.all([
    manager.listBundles({ names: [BRIDGE_PLUGIN] }),
    manager.listVersions(BRIDGE_PLUGIN).catch(error => ({
      status: 'refused',
      problem: 'unknown',
      reason: error instanceof Error ? error.message : String(error),
      attempts: [],
    })),
  ])
  const bundle = bundles.find(item => item.name === BRIDGE_PLUGIN)
  const installed = typeof bundle?.version === 'string' ? bundle.version : ''
  if (!bundle?.installed || !bundle.enabled || bundle.update !== 'registry') {
    return { name: BRIDGE_PLUGIN, installed, target: installed, available: false }
  }
  if (versions.status !== 'listed') {
    fail(
      'plugin_registry_unavailable',
      `无法检查 ${BRIDGE_PLUGIN} 的更新：${versions.reason ?? versions.problem ?? 'registry unavailable'}`,
    )
  }
  // The Android Use bundle is released as a dev prerelease. Keep prerelease
  // updates on that channel, but do not offer a prerelease to a stable install.
  const allowPrerelease = installed.includes('-')
  const target = versions.versions.find(item => item.bundle && !item.incompatible && !item.deprecated &&
    (allowPrerelease || !item.prerelease))
  return {
    name: BRIDGE_PLUGIN,
    installed,
    target: target?.version ?? installed,
    available: target !== undefined,
  }
}

export async function updateBridgePlugin(manager, request, refuse) {
  const fail = refuse ?? ((code, message) => { throw new Error(message) })
  const version = request.version
  if (typeof version !== 'string' || !PLUGIN_VERSION.test(version)) {
    fail('invalid_request', 'Invalid plugin version', 'version')
  }
  const result = await manager.updateBundle(BRIDGE_PLUGIN, version)
  const outcome = result?.result
  if (!outcome) fail('plugin_update_failed', '插件更新没有返回结果')
  if (outcome.error || outcome.application === 'failed' || outcome.application === 'cancelled') {
    const diagnostic = outcome.error?.diagnostic ?? outcome.error?.message ?? outcome.error?.code ??
      outcome.packageResult?.output ?? '插件更新失败'
    fail('plugin_update_failed', String(diagnostic).slice(0, 2000))
  }
  return {
    name: BRIDGE_PLUGIN,
    from: result.from,
    to: result.to,
    version: outcome.version ?? result.to,
    application: outcome.application,
    changed: outcome.changed === true,
  }
}
