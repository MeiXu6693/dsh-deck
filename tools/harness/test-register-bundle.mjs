import { strict as assert } from 'node:assert'
import { execFileSync } from 'node:child_process'
import fs from 'node:fs'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { bundleScript } from './fixtures/bundle-script.mjs'

const script = bundleScript('deck-register-bundle.cjs')
const name = 'dsh-deck-bridge'
const roots = []

function writeBundle(dir, version, bundleDependencies = ['dsh-cua-android', 'dsh-deck-touch']) {
  const dependencies = Object.fromEntries(bundleDependencies.map(child => [child, '1.0.0']))
  fs.mkdirSync(join(dir, 'lib'), { recursive: true })
  fs.writeFileSync(join(dir, 'package.json'), JSON.stringify({
    name, version, dependencies, bundleDependencies, dsh: { bundle: { patch: './cordis.patch.yml' } },
  }))
  fs.writeFileSync(join(dir, 'cordis.patch.yml'), [
    '- insert:',
    '    - id: dsh-deck-bridge',
    '      name: dsh-deck-bridge',
    ...bundleDependencies.filter(id => id !== 'dsh-cua-android').flatMap(id =>
      ['    - id: ' + id, '      name: ' + id]),
    '- id: ui-cua',
    "  name: '@deepseek-ai/dsh-cua'",
    '  disabled: false',
    '- id: cua-runtime',
    '  insert:',
    '    - id: dsh-cua-android',
    '      name: dsh-cua-android',
    '      inject: [cuaEnabled, deckPhoneBridge, computerUse]',
    '',
  ].join('\n'))
  fs.writeFileSync(join(dir, 'lib/index.js'), 'export {}\n')
  for (const child of bundleDependencies) {
    const childDir = join(dir, 'node_modules', child)
    fs.mkdirSync(join(childDir, 'lib'), { recursive: true })
    fs.writeFileSync(join(childDir, 'package.json'), JSON.stringify({ name: child, version: '1.0.0' }))
    fs.writeFileSync(join(childDir, 'lib/index.js'), 'export {}\n')
  }
}

function fixture() {
  const root = fs.mkdtempSync(join(tmpdir(), 'deck-plugin-test-'))
  roots.push(root)
  const source = join(root, 'node_modules', name)
  const seed = join(root, 'node_modules', '.deck-profile-seed-' + name)
  const profile = join(root, 'home', 'profiles', 'web')
  const target = join(profile, 'node_modules', name)
  const manifest = join(profile, 'package.json')
  const marker = join(profile, '.deck-default-plugins', name)
  const pending = marker + '.pending'
  const run = (...args) => execFileSync(process.execPath, ['-e', script, ...args], {
    cwd: root, stdio: 'pipe',
    env: { DSH_HOME: join(root, 'home'), NODE_PATH: join(process.env.DECK_HARNESS_RUNTIME ?? import.meta.dirname, 'node_modules') },
  })
  return { root, source, seed, profile, target, manifest, marker, pending, run }
}

function readJson(file) {
  return JSON.parse(fs.readFileSync(file, 'utf8'))
}

function markerHas(f, line) {
  return fs.readFileSync(f.marker, 'utf8').split(/\r?\n/).includes(line)
}

try {
  // A runtime replacement can inherit a verified 0.6.16 seed after the APK changes.
  const originalPatch = `- insert:
    - id: dsh-deck-bridge
      name: dsh-deck-bridge
    - id: dsh-deck-touch
      name: dsh-deck-touch
    - id: dsh-cua-android
      name: dsh-cua-android
      inject: [cuaEnabled, deckPhoneBridge, computerUse]
`
  for (const version of ['0.6.16', '0.6.17']) {
    const f = fixture()
    writeBundle(f.source, version)
    const patch = join(f.source, 'cordis.patch.yml')
    fs.writeFileSync(patch, originalPatch.replace('computerUse', 'other'))
    assert.throws(f.run)
    fs.writeFileSync(patch, originalPatch)
    if (version === '0.6.16') {
      f.run()
      assert.equal(fs.readFileSync(join(f.target, 'cordis.patch.yml'), 'utf8'), originalPatch)
      assert.ok(markerHas(f, 'registry'))
    } else assert.throws(f.run)
  }

  // New providers mount with the host switch and only inject the bridge up front.
  // An old provider at the root must not be accepted by changing the bundle alone.
  {
    const f = fixture()
    const provider = 'dsh-cua-android'
    const version = '1.0.0-dev.1'
    writeBundle(f.source, version, [provider, 'other'])
    fs.writeFileSync(join(f.root, 'package.json'), JSON.stringify({ dependencies: { [name]: version } }))
    const row = { name: provider, id: provider, inject: ['deckPhoneBridge'] }
    const child = join(f.source, 'node_modules', provider)
    fs.writeFileSync(join(f.source, 'cordis.patch.yml'), JSON.stringify([
      { insert: [{ id: name, name }, row, { id: 'other', name: 'other' }] },
      { id: 'ui-cua', name: '@deepseek-ai/dsh-cua', disabled: false },
    ]))
    assert.throws(f.run)
    fs.writeFileSync(join(child, 'package.json'), JSON.stringify({
      name: provider, version: '1.0.0', dsh: { bundle: { patch: './cordis.patch.yml' } },
    }))
    const patch = join(child, 'cordis.patch.yml')
    fs.writeFileSync(patch, JSON.stringify([{ insert: [{ ...row, inject: ['computerUse', 'cuaEnabled', 'deckPhoneBridge'] }] }]))
    assert.throws(f.run)
    assert.ok(fs.existsSync(f.source) && !fs.existsSync(f.profile))
    fs.writeFileSync(patch, JSON.stringify([{ insert: [row] }]))
    f.run()
    assert.equal(readJson(f.manifest).dependencies[name], 'dev')
    const pins = { dependencies: { [name]: version }, children: { [provider]: '1.0.0' } }
    const audit = () => f.run('audit-profile', JSON.stringify(pins)).toString().trim()
    assert.equal(audit(), 'DECK_BUNDLE_OK ' + version)
    fs.unlinkSync(join(f.target, 'node_modules', provider, 'cordis.patch.yml'))
    assert.throws(audit)
    assert.ok(markerHas(f, 'registry'))
  }

  // Audit the freshly installed profile with the same node -e entry as the device test.
  {
    const f = fixture()
    writeBundle(f.source, '0.5.0')
    const pins = { dependencies: { [name]: '0.5.0' }, children: {
      'dsh-cua-android': '1.0.0',
    } }
    const audit = () => f.run('audit-profile', JSON.stringify(pins)).toString().trim()
    assert.throws(audit)
    assert.ok(fs.existsSync(f.source) && !fs.existsSync(f.profile))
    f.run()
    assert.equal(audit(), 'DECK_BUNDLE_OK 0.5.0')
    pins.children['dsh-cua-android'] = '1.1.0'
    assert.throws(audit)
    pins.children['dsh-cua-android'] = '1.0.0'
    fs.writeFileSync(f.pending, 'pending')
    assert.throws(audit)
    assert.ok(fs.existsSync(f.pending))
    fs.unlinkSync(f.pending)
    fs.writeFileSync(f.marker, '0.6.0\nprofile-bundle\nregistry\n')
    assert.throws(audit)
    assert.ok(markerHas(f, '0.6.0'))
  }

  {
    const f = fixture()
    const version = '0.9.0-dev.2'
    fs.writeFileSync(join(f.root, 'package.json'), JSON.stringify({ dependencies: { [name]: version } }))
    writeBundle(f.source, version)
    f.run()
    assert.equal(readJson(f.manifest).dependencies[name], 'dev')
    assert.equal(readJson(join(f.target, 'package.json')).version, version)
  }

  // 首次登记：profile 是 npm registry 来源，运行时的种子移走避免遮蔽 profile 更新。
  {
    const f = fixture()
    writeBundle(f.source, '0.5.0')
    f.run()
    const installed = readJson(f.manifest)
    assert.equal(installed.dependencies[name], 'latest')
    assert.equal(installed.dsh.profile.bundles.filter(n => n === name).length, 1)
    assert.ok(fs.existsSync(join(f.target, 'cordis.patch.yml')))
    assert.equal(fs.existsSync(f.source), false)
    assert.equal(readJson(join(f.seed, 'package.json')).version, '0.5.0')
    assert.equal(fs.readFileSync(f.marker, 'utf8').split('\n')[0], '0.5.0')
    assert.ok(markerHas(f, 'profile-bundle'))
    assert.ok(markerHas(f, 'registry'))

    f.run()
    assert.deepEqual(readJson(f.manifest), installed)
  }

  // 用户在 DSH 插件页移除组合包后，下次启动不把它加回来。
  {
    const f = fixture()
    writeBundle(f.source, '0.5.0')
    f.run()
    fs.rmSync(f.target, { recursive: true, force: true })
    fs.writeFileSync(f.manifest, '{"dependencies":{}}')
    f.run()
    assert.equal(fs.existsSync(f.target), false)
    assert.deepEqual(readJson(f.manifest), { dependencies: {} })
  }

  // The host only needs Bridge and the provider, regardless of other rows or their entry points.
  for (const children of [['dsh-cua-android'], ['extra-provider', 'dsh-cua-android', 'dsh-deck-touch']]) {
    const f = fixture()
    writeBundle(f.source, '1.0.0', children)
    const patch = join(f.source, 'cordis.patch.yml')
    fs.writeFileSync(patch, '- id: unrelated\n  disabled: true\n' +
      fs.readFileSync(patch, 'utf8').replace('name: extra-provider', 'name: extra-provider\n      disabled: true'))
    if (children.includes('extra-provider')) {
      fs.renameSync(join(f.source, 'node_modules/extra-provider/lib/index.js'), join(f.source, 'node_modules/extra-provider/main.js'))
    }
    f.run()
    assert.deepEqual(readJson(join(f.target, 'package.json')).bundleDependencies, children)
    assert.ok(markerHas(f, 'registry'))
  }
  for (const children of [['dsh-deck-touch'], ['dsh-cua-android', 'dsh-cua-android']]) {
    const f = fixture()
    writeBundle(f.source, '1.0.0', children)
    assert.throws(f.run, error => error.stderr.toString().includes('Error: Invalid Deck bundle'))
    assert.ok(fs.existsSync(f.source) && !fs.existsSync(f.profile))
  }
  for (const [before, after] of [
    ['name: dsh-cua-android', 'name: dsh-cua-android\n      disabled: true'],
    ['name: dsh-deck-bridge', 'name: dsh-deck-bridge\n      disabled: true'],
    ['id: cua-runtime', 'id: cua-runtime\n  remove: true'],
    ['name: dsh-cua-android', 'name: dsh-cua-android\n      config: { enabled: false }'],
    ['inject: [cuaEnabled, deckPhoneBridge, computerUse]', 'inject: [deckPhoneBridge]'],
    ['id: cua-runtime', 'id: other'],
    ['disabled: false', 'disabled: true'],
    ['id: dsh-deck-touch', 'id: dsh-cua-android'],
    ['name: dsh-cua-android', 'name: other'],
  ]) {
    const f = fixture()
    writeBundle(f.source, '1.0.0')
    const patch = join(f.source, 'cordis.patch.yml')
    fs.writeFileSync(patch, fs.readFileSync(patch, 'utf8').replace(before, after))
    assert.throws(f.run)
    assert.ok(!fs.existsSync(f.marker) && !fs.existsSync(f.manifest))
  }

  // 用户在 DSH 插件页更新到精确版本后，不修改来源，也不被运行时的旧种子盖回去。
  {
    const f = fixture()
    writeBundle(f.source, '0.5.2')
    writeBundle(f.target, '0.5.3')
    fs.mkdirSync(f.profile, { recursive: true })
    fs.writeFileSync(f.manifest, JSON.stringify({
      dependencies: { [name]: '0.5.3' }, dsh: { profile: { bundles: [name] } },
    }, null, 2) + '\n')
    f.run()
    assert.deepEqual(readJson(f.manifest), {
      dependencies: { [name]: '0.5.3' }, dsh: { profile: { bundles: [name] } },
    })
    assert.equal(readJson(join(f.target, 'package.json')).version, '0.5.3')
    assert.equal(fs.existsSync(f.source), false)
    assert.ok(fs.existsSync(f.seed))
    assert.ok(markerHas(f, 'registry'))
    assert.equal(fs.readFileSync(f.marker, 'utf8').split('\n')[0], '0.5.3')
  }

  // 用户自己指定的来源原样保留。
  {
    const f = fixture()
    writeBundle(f.source, '0.5.0')
    const custom = {
      dependencies: { [name]: 'github:someone/bridge#v1' },
      dsh: { profile: { bundles: [] } },
    }
    fs.mkdirSync(f.profile, { recursive: true })
    fs.writeFileSync(f.manifest, JSON.stringify(custom, null, 2) + '\n')
    f.run()
    assert.deepEqual(readJson(f.manifest), custom)
    assert.equal(fs.existsSync(f.target), false)
    assert.equal(fs.existsSync(f.source), false)
    custom.dependencies[name] = 'file:node_modules/' + name
    fs.writeFileSync(f.manifest, JSON.stringify(custom))
    f.run()
    assert.deepEqual(readJson(f.manifest), custom)
  }

  // 复制中断（包已落位、清单还没写）后重新执行可恢复并完成登记。
  {
    const f = fixture()
    writeBundle(f.source, '0.6.0')
    fs.mkdirSync(join(f.profile, 'node_modules'), { recursive: true })
    fs.cpSync(f.source, f.target, { recursive: true })
    fs.mkdirSync(join(f.profile, '.deck-default-plugins'), { recursive: true })
    fs.writeFileSync(f.pending, 'pending\n')
    f.run()
    const installed = readJson(f.manifest)
    assert.equal(installed.dependencies[name], 'latest')
    assert.equal(installed.dsh.profile.bundles.filter(n => n === name).length, 1)
    assert.equal(fs.existsSync(f.pending), false)
    assert.ok(markerHas(f, 'registry'))
  }

  for (const afterManifest of [true, false]) {
    const f = fixture()
    writeBundle(f.source, '1.0.0')
    writeBundle(f.target, '1.0.0')
    fs.rmSync(join(f.target, 'node_modules', 'dsh-cua-android', 'lib/index.js'))
    fs.mkdirSync(join(f.profile, '.deck-default-plugins'), { recursive: true })
    fs.writeFileSync(f.pending, 'pending\n')
    if (afterManifest) fs.writeFileSync(f.manifest, JSON.stringify({
      dependencies: { [name]: 'latest' }, dsh: { profile: { bundles: [name] } },
    }))
    assert.throws(f.run)
    assert.ok(fs.existsSync(f.pending) && !fs.existsSync(f.marker))
  }

  // 损坏或缺少打包组件的运行时不会被登记，也不能留下成功标记。
  {
    const f = fixture()
    writeBundle(f.source, '0.6.0')
    fs.rmSync(join(f.source, 'node_modules', 'dsh-cua-android'), { recursive: true, force: true })
    assert.throws(() => f.run())
    assert.equal(fs.existsSync(f.manifest), false)
    assert.equal(fs.existsSync(f.marker), false)
  }

  // 已有的 profile 副本（没有我们的 pending 标记）不属于我们管理，保持不动。
  {
    const f = fixture()
    writeBundle(f.source, '0.6.0')
    writeBundle(f.target, '0.6.0')
    fs.mkdirSync(f.profile, { recursive: true })
    fs.writeFileSync(f.manifest, '{"dependencies":{}}')
    f.run()
    assert.deepEqual(readJson(f.manifest), { dependencies: {} })
    assert.equal(fs.existsSync(f.marker), false)
  }

  console.log('PASS registration, repeated startup, removal, provider isolation, custom source, recovery, invalid bundle, pre-existing copy')
} finally {
  for (const root of roots) fs.rmSync(root, { recursive: true, force: true })
}
