import { strict as assert } from 'node:assert'
import { execFileSync } from 'node:child_process'
import fs from 'node:fs'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { fileURLToPath } from 'node:url'

const script = fileURLToPath(new URL('../../app/src/main/assets/harness/deck-register-bundle.cjs', import.meta.url))
const name = 'dsh-deck-bridge'
const roots = []

function writeBundle(dir, version) {
  fs.mkdirSync(join(dir, 'lib'), { recursive: true })
  fs.writeFileSync(join(dir, 'package.json'), JSON.stringify({
    name, version, dsh: { bundle: { patch: './cordis.patch.yml' } },
  }))
  fs.writeFileSync(join(dir, 'cordis.patch.yml'), '[]')
  fs.writeFileSync(join(dir, 'lib/index.js'), 'export {}\n')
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
  const run = () => execFileSync(process.execPath, [script], {
    cwd: root, env: { DSH_HOME: join(root, 'home') },
  })
  return { root, source, seed, profile, target, manifest, marker, run }
}

function readJson(file) {
  return JSON.parse(fs.readFileSync(file, 'utf8'))
}

function markerHas(f, line) {
  return fs.readFileSync(f.marker, 'utf8').split(/\r?\n/).includes(line)
}

try {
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

  // 旧版本写下的 file: 本地依赖迁移成 npm registry 来源，保留其它依赖和选择；profile 副本不被覆盖。
  {
    const f = fixture()
    writeBundle(f.source, '0.5.2')
    writeBundle(f.target, '0.5.2')
    fs.mkdirSync(join(f.profile, '.deck-default-plugins'), { recursive: true })
    fs.writeFileSync(f.marker, '0.5.2\nprofile-bundle\n')
    fs.writeFileSync(f.manifest, JSON.stringify({
      dependencies: { [name]: 'file:node_modules/' + name, another: '1.0.0' },
      dsh: { profile: { bundles: ['another', name] } },
    }, null, 2) + '\n')
    f.run()
    const migrated = readJson(f.manifest)
    assert.equal(migrated.dependencies[name], 'latest')
    assert.equal(migrated.dependencies.another, '1.0.0')
    assert.deepEqual(migrated.dsh.profile.bundles, ['another', name])
    assert.equal(readJson(join(f.target, 'package.json')).version, '0.5.2')
    assert.equal(fs.existsSync(f.source), false)
    assert.ok(fs.existsSync(f.seed))
    assert.equal(fs.readFileSync(f.marker, 'utf8').split('\n')[0], '0.5.2')
    assert.ok(markerHas(f, 'registry'))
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
  }

  console.log('PASS registration, repeated startup, removal, legacy migration, custom source')
} finally {
  for (const root of roots) fs.rmSync(root, { recursive: true, force: true })
}
