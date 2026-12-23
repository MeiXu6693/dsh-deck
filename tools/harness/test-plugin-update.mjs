import { strict as assert } from 'node:assert'
import test from 'node:test'
import { bridgePluginStatus, updateBridgePlugin, BRIDGE_PLUGIN } from '../../app/src/main/assets/harness/deck-plugin-update.mjs'

function bundle(overrides = {}) {
  return {
    name: BRIDGE_PLUGIN,
    version: '0.6.10-dev.2',
    installed: true,
    enabled: true,
    update: 'registry',
    ...overrides,
  }
}

function versions(list) {
  return {
    status: 'listed',
    installed: '0.6.10-dev.2',
    versions: list.map((version, index) => ({
      version,
      tags: [],
      prerelease: version.includes('-'),
      bundle: true,
      ...(index === 0 && version === '0.6.10-dev.5' ? { deprecated: 'broken' } : {}),
    })),
  }
}

test('选择已安装预发布通道里的最新可安装 Android Use 插件', async () => {
  const manager = {
    async listBundles() { return [bundle()] },
    async listVersions() { return versions(['0.6.10-dev.5', '0.6.10-dev.4', '0.6.10-dev.3']) },
  }
  assert.deepEqual(await bridgePluginStatus(manager), {
    name: BRIDGE_PLUGIN,
    installed: '0.6.10-dev.2',
    target: '0.6.10-dev.4',
    available: true,
  })
})

test('稳定版不自动升到预发布，已停用或不可从 registry 更新的插件没有更新行', async () => {
  const stable = {
    async listBundles() { return [bundle({ version: '0.6.9' })] },
    async listVersions() {
      return {
        status: 'listed',
        installed: '0.6.9',
        versions: [
          { version: '0.6.10-dev.4', tags: [], prerelease: true, bundle: true },
          { version: '0.6.10', tags: [], prerelease: false, bundle: true },
        ],
      }
    },
  }
  assert.equal((await bridgePluginStatus(stable)).target, '0.6.10')
  for (const managed of [{ enabled: false }, { update: undefined }, { installed: false }]) {
    const manager = { async listBundles() { return [bundle(managed)] }, async listVersions() { throw Error('must not ask') } }
    assert.equal((await bridgePluginStatus(manager)).available, false)
  }
})

test('更新通过 DSH 插件管理器，失败透出原因而不是回退版本', async () => {
  const calls = []
  const manager = {
    async updateBundle(name, version) {
      calls.push([name, version])
      return { from: '0.6.10-dev.2', to: '0.6.10-dev.4', result: {
        changed: true, application: 'restart-required', version: '0.6.10-dev.4',
      } }
    },
  }
  assert.deepEqual(await updateBridgePlugin(manager, { version: '0.6.10-dev.4' }), {
    name: BRIDGE_PLUGIN, from: '0.6.10-dev.2', to: '0.6.10-dev.4',
    version: '0.6.10-dev.4', application: 'restart-required', changed: true,
  })
  assert.deepEqual(calls, [[BRIDGE_PLUGIN, '0.6.10-dev.4']])

  const failed = {
    async updateBundle() {
      return { from: '0.6.10-dev.2', to: '0.6.10-dev.4', result: {
        changed: false, application: 'failed', error: { code: 'ENOTFOUND', message: 'network down' },
      } }
    },
  }
  await assert.rejects(() => updateBridgePlugin(failed, { version: '0.6.10-dev.4' }), /network down/)
  await assert.rejects(() => updateBridgePlugin(manager, { version: 'bad' }), /Invalid plugin version/)
})
