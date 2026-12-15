import { strict as assert } from 'node:assert'
import { execFileSync } from 'node:child_process'
import fs from 'node:fs'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { fileURLToPath } from 'node:url'

const root = fs.mkdtempSync(join(tmpdir(), 'deck-plugin-test-'))
try {
  const name = 'dsh-deck-bridge'
  const src = join(root, 'node_modules', name)
  const profile = join(root, 'home/profiles/web')
  const plugin = join(profile, 'node_modules', name)
  const manifest = join(profile, 'package.json')
  const install = () => execFileSync(process.execPath, [
    fileURLToPath(new URL('../../app/src/main/assets/harness/deck-register-bundle.cjs', import.meta.url))
  ], { cwd: root, env: { DSH_HOME: join(root, 'home') } })
  fs.mkdirSync(src, {recursive:true})
  fs.writeFileSync(join(src, 'package.json'), JSON.stringify({name, version:'0.5.0', dsh:{bundle:{patch:'./cordis.patch.yml'}}}))
  fs.writeFileSync(join(src, 'cordis.patch.yml'), '[]')
  install()
  const installed = JSON.parse(fs.readFileSync(manifest))
  assert.equal(installed.dependencies[name], 'file:node_modules/' + name)
  assert.equal(installed.dsh.profile.bundles.filter(n => n === name).length, 1)
  assert.ok(fs.existsSync(join(plugin, 'cordis.patch.yml')))
  install()
  assert.deepEqual(JSON.parse(fs.readFileSync(manifest)), installed)
  fs.rmSync(plugin, {recursive:true})
  fs.writeFileSync(manifest, '{"dependencies":{}}')
  install()
  assert.equal(fs.existsSync(plugin), false)
  assert.deepEqual(JSON.parse(fs.readFileSync(manifest)), {dependencies:{}})
  fs.rmSync(join(profile,'.deck-default-plugins'), {recursive:true})
  const custom = {dependencies:{[name]:'file:custom'}}
  fs.writeFileSync(manifest,JSON.stringify(custom))
  install()
  assert.deepEqual(JSON.parse(fs.readFileSync(manifest)), custom)
  assert.equal(fs.existsSync(plugin), false)
  console.log('PASS registration, repeated startup, removal, custom source')
} finally {
  fs.rmSync(root, { recursive:true, force:true })
}
