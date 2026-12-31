import { tmpdir } from 'node:os'
import assert from 'node:assert/strict'
import { execFileSync } from 'node:child_process'
import { createHash } from 'node:crypto'
import { cpSync, mkdirSync, mkdtempSync, readFileSync, rmSync, symlinkSync, writeFileSync } from 'node:fs'
import { join, resolve, dirname } from 'node:path'
import test from 'node:test'
import { createRequire } from 'node:module'
import { bundleScript } from './fixtures/bundle-script.mjs'

const runtime = resolve(process.env.DECK_HARNESS_RUNTIME ?? import.meta.dirname)
const sha = text => createHash('sha256').update(text).digest('hex')
const name = 'dsh-deck-bridge'
const provider = 'dsh-cua-android'
const touch = 'dsh-deck-touch'
const target = '@deepseek-ai/dsh-cua'
const rule = { before: sha('export default 1'), after: sha('export default 2'), edits: [['default 1', 'default 2']] }

test('preload presents both CUA copies and both client read paths together without altering originals', t => {
  const root = mkdtempSync(join(tmpdir(), 'deck-cua-'))
  t.after(() => rmSync(root, { recursive: true, force: true }))
  function write(file, value) {
    mkdirSync(dirname(file), { recursive: true })
    writeFileSync(file, typeof value === 'string' ? value : JSON.stringify(value))
  }
  const preload = join(root, 'deck-cua-compat.cjs')
  write(preload, bundleScript('deck-cua-compat.cjs'))
  const modules = join(root, 'node_modules')
  cpSync(join(runtime, 'node_modules/yaml'), join(modules, 'yaml'), { recursive: true })
  for (const name of ['@deepseek-ai/dsh', '@deepseek-ai/dsh-app-boot', '@deepseek-ai/dsh-typert-registry']) {
    write(join(modules, name, 'package.json'), { name, version: '1.0.0' })
  }
  cpSync(join(runtime, 'node_modules/semver'), join(modules, 'semver'), { recursive: true })
  const profile = join(root, 'profiles/web')
  const bridge = join(profile, 'node_modules', name)
  const seed = join(modules, '.deck-profile-seed-' + name)
  const support = { requires: ['phoneBridge', 'clientAssets'] }
  const manifest = { schema: 1, target, runtime: { dsh: { '1.0.0': support } }, versions: { a: 'fix', b: 'fix' }, patches: { fix: { index: rule, client: rule } } }
  write(join(profile, 'package.json'), { dependencies: { [name]: 'latest' }, dsh: { profile: { bundles: [name] } } })
  const bundle = { name, version: '1.0.0', dependencies: { [provider]: '1', [touch]: '1' },
    bundleDependencies: [touch, provider], dsh: { bundle: { patch: './cordis.patch.yml' } } }
  write(join(bridge, 'package.json'), bundle)
  write(join(bridge, 'cordis.patch.yml'), [
    { insert: [{ id: name, name }, { id: touch, name: touch }] },
    { id: 'ui-cua', name: target, disabled: false },
    { id: 'cua-runtime', insert: [{ id: provider, name: provider, inject: ['cuaEnabled', 'deckPhoneBridge', 'computerUse'] }] },
  ])
  write(join(bridge, 'node_modules', provider, 'package.json'), { name: provider, version: '1' })
  write(join(bridge, 'node_modules', touch, 'package.json'), { name: touch, version: '1' })
  const declaration = join('node_modules', provider, 'lib/deck-compat.json')
  write(join(bridge, declaration), manifest)
  cpSync(bridge, seed, { recursive: true })
  const copies = [join(modules, target), join(modules, '@deepseek-ai/dsh/node_modules', target)]
  for (const [index, dir] of copies.entries()) {
    write(join(dir, 'package.json'), { name: target, type: 'module', version: index ? 'b' : 'a',
      exports: { '.': { default: './lib/index.js' }, './client': { default: './lib/client.js' } } })
    for (const key of ['index', 'client']) write(join(dir, 'lib', key + '.js'), 'export default 1')
  }
  const reader = join(modules, '@deepseek-ai/dsh-client-modules')
  write(join(reader, 'package.json'), { name: '@deepseek-ai/dsh-client-modules', type: 'module' })
  const entry = join(reader, 'lib/index.js')
  write(entry, [
    'import { readFileSync, statSync } from "node:fs"',
    'import { readFile } from "node:fs/promises"',
    'for (const dir of ' + JSON.stringify(copies) + ') {',
    ' const clientPath = dir + "/lib/client.js"',
    ' statSync(clientPath)',
    ' console.log((await import(dir + "/lib/index.js")).default, readFileSync(clientPath).toString(), (await readFile(clientPath)).toString())',
    '}',
  ].join('\n'))
  function run(expected) {
    const output = execFileSync(process.execPath, ['--require', preload, entry, '--profile', 'web'], {
      env: { ...process.env, DECK_HARNESS_RUNTIME: root, DSH_HOME: root }, encoding: 'utf8', stdio: 'pipe',
    })
    assert.deepEqual(output.trim().split('\n').slice(-2), Array(2).fill([expected, 'export default', expected, 'export default', expected].join(' ')))
    for (const dir of copies) for (const file of ['index.js', 'client.js']) {
      assert.equal(readFileSync(join(dir, 'lib', file), 'utf8'), 'export default 1')
    }
  }
  run(2)
  run(2)
  function check(version, options = {}, home = root) {
    const output = execFileSync(process.execPath, ['-e', readFileSync(preload, 'utf8'), 'deck-check-runtime',
      JSON.stringify({ version, preview: true, ...options })], { cwd: root, env: { ...process.env, DSH_HOME: home }, encoding: 'utf8' })
    return JSON.parse(output.trim().replace(/^DECK_CHECK /, '')).status
  }
  assert.equal(check('1.0.0'), 'ready')
  assert.equal(check('2.0.0'), 'pending')
  for (const bundleDependencies of [[touch], [provider, provider]]) {
    write(join(bridge, 'package.json'), { ...bundle, bundleDependencies })
    assert.equal(check('1.0.0'), 'registry')
    run(1)
  }
  write(join(bridge, 'package.json'), bundle)
  const patchFile = join(bridge, 'cordis.patch.yml')
  const layers = JSON.parse(readFileSync(patchFile, 'utf8'))
  const extra = 'extra-provider'
  const extended = { ...bundle, dependencies: { ...bundle.dependencies, [extra]: '2' },
    bundleDependencies: [provider, extra, touch] }
  write(join(bridge, 'package.json'), extended)
  write(patchFile, [{ insert: [{ id: extra, name: extra, disabled: true }] }, ...layers])
  assert.equal(check('1.0.0'), 'ready')
  run(2)
  write(patchFile, [...layers, { insert: [{ id: provider, name: provider }] }])
  assert.equal(check('1.0.0'), 'layout')
  run(1)
  write(patchFile, layers)
  write(join(bridge, 'package.json'), bundle)

  // An update can remove Touch without changing the provider or the installed profile.
  const candidate = join(root, 'package')
  const archive = join(root, 'update.tgz')
  symlinkSync(join(runtime, 'node_modules/tar'), join(modules, 'tar'), 'dir')
  const tar = createRequire(join(root, 'package.json'))('tar')
  write(join(candidate, 'package.json'), { ...bundle, version: '1.1.0',
    dependencies: { [provider]: '1' }, bundleDependencies: [provider] })
  write(join(candidate, 'cordis.patch.yml'), [{ insert: [{ id: name, name }] }, ...layers.slice(1)])
  write(join(candidate, declaration), manifest)
  function update() {
    tar.c({ cwd: root, file: archive, sync: true, gzip: true }, ['package'])
    const digest = createHash('sha512').update(readFileSync(archive)).digest('base64')
    return { archive, digest, from: '1.0.0', target: '1.1.0' }
  }
  for (const version of ['1', '2']) {
    write(join(candidate, 'node_modules', provider, 'package.json'), { name: provider, version })
    const options = update()
    assert.equal(check('1.0.0', options), version === '1' ? 'ready' : 'archive')
    assert.equal(check('1.0.0', { ...options, digest: 'wrong' }), 'changed')
  }

  // Exercise the same layout as a downloaded archive, a first-install seed and a live profile.
  const top = { id: provider, name: provider, inject: ['deckPhoneBridge'] }
  const dynamic = [{ insert: [{ id: name, name }, top] }, layers[1]]
  const own = [{ insert: [top] }]
  const child = join('node_modules', provider)
  const childInfo = { name: provider, version: '1', dsh: { bundle: { patch: './cordis.patch.yml' } } }
  const staged = () => check('1.0.0', { staged: true, preview: false }, join(root, 'fresh'))
  write(join(candidate, child, 'lib/index.js'), 'throw Error("must never run during preview")')
  for (const [layout, declaration, expected] of [
    [dynamic, own, 'ready'],
    [dynamic, [{ insert: [layers[2].insert[0]] }], 'layout'],
    [dynamic, [{ insert: [top, top] }], 'layout'],
    [dynamic, [{ insert: [{ ...top, disabled: true }] }], 'layout'],
    [[dynamic[0]], own, 'layout'],
    [[...dynamic, { id: provider, remove: true }], own, 'layout'],
    [[layers[0], layers[1], { id: 'cua-runtime', insert: [top] }], own, 'layout'],
  ]) {
    for (const dir of [candidate, seed, bridge]) {
      write(join(dir, 'cordis.patch.yml'), layout)
      write(join(dir, child, 'package.json'), childInfo)
      write(join(dir, child, 'cordis.patch.yml'), declaration)
    }
    assert.equal(staged(), expected)
    assert.equal(check('1.0.0'), expected)
    run(expected === 'ready' ? 2 : 1)
    // A malformed update must fail even with a valid current profile.
    write(patchFile, layers)
    assert.equal(check('1.0.0', update()), expected)
  }
  assert.throws(() => readFileSync(join(root, 'fresh/profiles/web/package.json')), { code: 'ENOENT' })
  write(join(candidate, 'cordis.patch.yml'), dynamic)
  rmSync(join(candidate, child, 'cordis.patch.yml'))
  assert.equal(check('1.0.0', update()), 'archive')
  symlinkSync('../../cordis.patch.yml', join(candidate, child, 'cordis.patch.yml'))
  assert.equal(check('1.0.0', update()), 'archive')
  rmSync(join(candidate, 'cordis.patch.yml'))
  rmSync(join(candidate, child, 'cordis.patch.yml'))
  assert.equal(check('1.0.0', update()), 'archive')
  for (const dir of [bridge, seed]) {
    write(join(dir, 'cordis.patch.yml'), layers)
    write(join(dir, child, 'package.json'), { name: provider, version: '1' })
    rmSync(join(dir, child, 'cordis.patch.yml'))
  }
  // APK updates leave the active profile and hidden seed at their installed versions.
  const oldPatch = `- insert:
    - id: dsh-deck-bridge
      name: dsh-deck-bridge
    - id: dsh-deck-touch
      name: dsh-deck-touch
    - id: dsh-cua-android
      name: dsh-cua-android
      inject: [cuaEnabled, deckPhoneBridge, computerUse]
`
  const bundlePath = join(bridge, 'package.json')
  const patchPath = join(bridge, 'cordis.patch.yml')
  const current = JSON.parse(readFileSync(bundlePath, 'utf8'))
  const grouped = readFileSync(patchPath, 'utf8')
  for (const dir of [bridge, seed]) {
    write(join(dir, 'package.json'), { ...current, version: '0.6.16' })
    write(join(dir, 'cordis.patch.yml'), oldPatch)
  }
  assert.equal(check('1.0.0'), 'ready')
  assert.equal(check('2.0.0'), 'pending')
  run(2)
  write(patchPath, oldPatch.replace('computerUse', 'other'))
  assert.equal(check('1.0.0'), 'layout')
  write(patchPath, oldPatch)
  write(bundlePath, current)
  assert.equal(check('1.0.0'), 'layout')
  for (const dir of [bridge, seed]) {
    write(join(dir, 'package.json'), current)
    write(join(dir, 'cordis.patch.yml'), grouped)
  }

  const files = {
    'dsh-cua/lib/index.js': rule.before, 'dsh-cua/lib/client.js': rule.before,
    'dsh-client-modules/lib/index.js': sha(readFileSync(entry)),
  }
  for (const name of ['dsh-computer-use', 'dsh-plugin-manager']) {
    const key = name + '/lib/index.js'
    write(join(modules, '@deepseek-ai', name, 'package.json'), { name: '@deepseek-ai/' + name })
    write(join(modules, '@deepseek-ai', key), 'source')
    files[key] = sha('source')
  }
  support.equivalent = { range: '>=1.0.0 <1.1.0-0', files }
  for (const dir of [bridge, seed]) write(join(dir, declaration), manifest)
  assert.equal(check('1.0.1'), 'verify')
  assert.equal(check('1.1.0'), 'pending')
  const cli = join(modules, '@deepseek-ai/dsh/package.json')
  write(cli, { name: '@deepseek-ai/dsh', version: '1.0.1' })
  assert.equal(check('1.0.1'), 'ready')
  run(2)
  write(join(modules, '@deepseek-ai/dsh-plugin-manager/lib/index.js'), 'changed')
  assert.equal(check('1.0.1'), 'pending')
  run(1)
  write(cli, { name: '@deepseek-ai/dsh', version: '1.0.0' })
  delete support.equivalent
  support.requires.push('newCapability')
  for (const dir of [bridge, seed]) write(join(dir, declaration), manifest)
  assert.equal(check('1.0.0'), 'host')
  run(1)
  support.requires.pop()
  for (const dir of [bridge, seed]) write(join(dir, declaration), manifest)
  const nested = join(modules, '@deepseek-ai/dsh/node_modules/@deepseek-ai/dsh-app-boot')
  write(join(nested, 'package.json'), { name: '@deepseek-ai/dsh-app-boot', version: '1.0.0' })
  assert.equal(check('1.0.0'), 'split')
  run(1)
  rmSync(nested, { recursive: true })
  write(join(bridge, declaration), { ...manifest, schema: 2 })
  run(1)
  delete manifest.versions.b
  for (const dir of [bridge, seed]) write(join(dir, declaration), manifest)
  run(1)
  manifest.versions.b = 'fix'
  for (const dir of [bridge, seed]) write(join(dir, declaration), manifest)
  write(join(profile, 'cordis.patch.yml'), [{ id: provider, disabled: true }])
  run(1)
  write(join(profile, 'cordis.patch.yml'), [])
  manifest.patches.fix.client = { ...rule, after: sha('wrong') }
  for (const dir of [bridge, seed]) write(join(dir, declaration), manifest)
  run(1)
})
