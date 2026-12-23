import assert from 'node:assert/strict'
import { execFileSync } from 'node:child_process'
import { createHash } from 'node:crypto'
import { cpSync, mkdirSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs'
import { join, resolve, dirname } from 'node:path'
import test from 'node:test'

const runtime = resolve(process.env.DECK_HARNESS_RUNTIME ?? import.meta.dirname)
const preload = resolve(import.meta.dirname, '../../app/src/main/assets/harness/deck-cua-compat.cjs')
const sha = text => createHash('sha256').update(text).digest('hex')
const name = 'dsh-deck-bridge'
const provider = 'dsh-cua-android'
const target = '@deepseek-ai/dsh-cua'
const rule = { before: sha('export default 1'), after: sha('export default 2'), edits: [['default 1', 'default 2']] }

test('preload presents both CUA copies and both client read paths together without altering originals', t => {
  const root = mkdtempSync(join(tmpdir(), 'deck-cua-'))
  t.after(() => rmSync(root, { recursive: true, force: true }))
  function write(file, value) {
    mkdirSync(dirname(file), { recursive: true })
    writeFileSync(file, typeof value === 'string' ? value : JSON.stringify(value))
  }
  const modules = join(root, 'node_modules')
  cpSync(join(runtime, 'node_modules/yaml'), join(modules, 'yaml'), { recursive: true })
  const profile = join(root, 'profiles/web')
  const bridge = join(profile, 'node_modules', name)
  const seed = join(modules, '.deck-profile-seed-' + name)
  const manifest = { schema: 1, target, versions: { a: 'fix', b: 'fix' }, patches: { fix: { index: rule, client: rule } } }
  write(join(profile, 'package.json'), { dependencies: { [name]: 'latest' }, dsh: { profile: { bundles: [name] } } })
  write(join(bridge, 'package.json'), { name, version: '1.0.0', dependencies: { [provider]: '1' },
    bundleDependencies: [provider], dsh: { bundle: { patch: './cordis.patch.yml' } } })
  write(join(bridge, 'cordis.patch.yml'), [{ insert: [name, provider].map(id => ({ id, name: id })) }])
  write(join(bridge, 'node_modules', provider, 'package.json'), { name: provider, version: '1' })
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
