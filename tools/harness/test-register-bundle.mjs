import { strict as assert } from 'node:assert'
import { execFileSync } from 'node:child_process'
import fs from 'node:fs'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { fileURLToPath } from 'node:url'

const script = fileURLToPath(new URL('../../app/src/main/assets/harness/deck-register-bundle.cjs', import.meta.url))
const name = 'dsh-deck-bridge'
const provider = 'dsh-cua-android'
const roots = []

function writeBundle(dir, version, bundleDependencies = [provider, 'dsh-deck-touch']) {
  const dependencies = Object.fromEntries(bundleDependencies.map(child => [child, '1.0.0']))
  fs.mkdirSync(dir, { recursive: true })
  fs.writeFileSync(join(dir, 'package.json'), JSON.stringify({
    name, version, main: 'main.cjs', dependencies, bundleDependencies, dsh: { bundle: { patch: './cordis.patch.yml' } },
  }))
  fs.writeFileSync(join(dir, 'cordis.patch.yml'), JSON.stringify([
    { insert: [{ id: name, name }] },
    { id: 'cua-runtime', insert: [{ id: provider, name: provider }] },
  ]))
  fs.writeFileSync(join(dir, 'main.cjs'), 'throw Error("do not execute when registering")')
  for (const child of bundleDependencies) {
    const childDir = join(dir, 'node_modules', child)
    fs.mkdirSync(childDir, { recursive: true })
    fs.writeFileSync(join(childDir, 'package.json'), JSON.stringify({ name: child, version: '1.0.0', main: 'start.js' }))
    fs.writeFileSync(join(childDir, 'start.js'), 'throw Error("do not execute when registering")')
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
  const run = (...args) => execFileSync(process.execPath, ['-e', fs.readFileSync(script, 'utf8'), ...args], {
    cwd: root, stdio: 'pipe',
    env: { DSH_HOME: join(root, 'home') },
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
  // A change in the package's registration or entry points is transparent to Deck.
  for (const version of ['0.6.16', '0.6.20-dev.9', '0.6.20-dev.10', '1.0.0']) {
    const f = fixture()
    writeBundle(f.source, version)
    fs.writeFileSync(join(f.root, 'package.json'), JSON.stringify({ dependencies: { [name]: version } }))
    const file = version === '1.0.0' ? 'plugin.yml' : 'cordis.patch.yml'
    const pkg = readJson(join(f.source, 'package.json'))
    pkg.dsh.bundle.patch = './' + file
    fs.writeFileSync(join(f.source, 'package.json'), JSON.stringify(pkg))
    fs.unlinkSync(join(f.source, 'cordis.patch.yml'))
    const patch = JSON.stringify([{ insert: [{ id: name, name },
      { id: provider, name: provider, inject: ['deckPhoneBridge'] }] }])
    fs.writeFileSync(join(f.source, file), patch)
    f.run()
    assert.equal(readJson(f.manifest).dependencies[name], version.includes('-dev.') ? 'dev' : 'latest')
    assert.equal(fs.readFileSync(join(f.target, file), 'utf8'), patch)
    const pins = { dependencies: { [name]: version }, children: { [provider]: '1.0.0' } }
    assert.equal(f.run('audit-profile', JSON.stringify(pins)).toString().trim(), 'DECK_BUNDLE_OK ' + version)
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

  // Profile registration is independent of package composition. Only an
  // installer/auditor given explicit pins checks the pinned package identities.
  for (const children of [[], ['replacement'], [provider], ['extra-provider', provider, 'dsh-deck-touch']]) {
    const f = fixture()
    writeBundle(f.source, '1.0.0', children)
    f.run()
    assert.deepEqual(readJson(join(f.target, 'package.json')).bundleDependencies, children)
    const pins = { dependencies: { [name]: '1.0.0' }, children: Object.fromEntries(children.map(id => [id, '1.0.0'])) }
    assert.equal(f.run('audit-profile', JSON.stringify(pins)).toString().trim(), 'DECK_BUNDLE_OK 1.0.0')
    assert.ok(markerHas(f, 'registry'))
  }

  for (const children of [['dsh-deck-touch'], [provider, provider]]) {
    const f = fixture()
    writeBundle(f.source, '1.0.0', children)
    f.run()
    const pins = { dependencies: { [name]: '1.0.0' }, children: { [provider]: '1.0.0' } }
    assert.throws(() => f.run('audit-profile', JSON.stringify(pins)), error =>
      error.stderr.toString().includes('Install mismatch for ' + provider))
  }

  for (const broken of [{ name: 'unexpected', version: '1.0.0' }, { name: provider, version: '1.1.0' }]) {
    const f = fixture()
    writeBundle(f.source, '1.0.0')
    f.run()
    fs.writeFileSync(join(f.target, 'node_modules', provider, 'package.json'), JSON.stringify(broken))
    const pins = { dependencies: { [name]: '1.0.0' }, children: { [provider]: '1.0.0' } }
    assert.throws(() => f.run('audit-profile', JSON.stringify(pins)), error =>
      error.stderr.toString().includes('Unexpected package ' + provider))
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
    fs.rmSync(join(f.target, 'package.json'))
    fs.mkdirSync(join(f.profile, '.deck-default-plugins'), { recursive: true })
    fs.writeFileSync(f.pending, 'pending\n')
    if (afterManifest) fs.writeFileSync(f.manifest, JSON.stringify({
      dependencies: { [name]: 'latest' }, dsh: { profile: { bundles: [name] } },
    }))
    assert.throws(f.run)
    assert.ok(fs.existsSync(f.pending) && !fs.existsSync(f.marker))
  }

  // A wrong identity, an unsafe manifest or a missing package cannot leave a success marker.
  for (const broken of [{ name: 'other', version: '1.0.0' }, { name, version: '1.0.0\nfake' }, null, 'link']) {
    const f = fixture()
    writeBundle(f.source, '1.0.0')
    const manifest = join(f.source, 'package.json')
    if (broken === 'link') {
      fs.renameSync(manifest, join(f.source, 'redirect.json'))
      fs.symlinkSync('redirect.json', manifest)
    } else if (broken) fs.writeFileSync(manifest, JSON.stringify(broken))
    else fs.unlinkSync(manifest)
    assert.throws(f.run)
    assert.ok(fs.existsSync(f.source) && !fs.existsSync(f.profile))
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
