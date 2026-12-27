// Uses a throwaway home and the installed upstream CLI, never the active DSH server.
import assert from 'node:assert/strict'
import { execFileSync, spawn } from 'node:child_process'
import { once } from 'node:events'
import { cpSync, mkdirSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join, resolve } from 'node:path'
import test from 'node:test'
import { fileURLToPath } from 'node:url'

const runtime = resolve(process.env.DECK_HARNESS_RUNTIME ?? import.meta.dirname)
const bin = join(runtime, 'node_modules/@deepseek-ai/dsh/lib/bin.js')
const assets = fileURLToPath(new URL('../../app/src/main/assets/harness', import.meta.url))

test('Broken Web patch and bundle cannot leak into the rescue profile', async t => {
  const temp = mkdtempSync(join(tmpdir(), 'deck-rescue-'))
  t.after(() => rmSync(temp, { recursive: true, force: true }))
  const config = join(temp, 'config')
  const home = join(temp, 'dsh')
  cpSync(join(assets, 'rescue'), join(config, 'rescue'), { recursive: true })
  cpSync(join(assets, 'rescue/manifest.json'), join(config, 'rescue/package.json'))
  const patch = join(config, 'deck-rescue.yml')
  writeFileSync(patch, readFileSync(join(assets, 'deck-rescue.yml'), 'utf8').replaceAll('__DECK_CONFIG__', config))
  const env = { PATH: process.env.PATH, HOME: temp, DSH_HOME: home, DECK_WORK_ROOT: temp, DECK_HARNESS_RUNTIME: runtime }
  const args = [bin, '--profile', 'deck-rescue-test', '--from-default-profile', 'web', '--patch', patch]
  const dump = (...flags) => execFileSync(process.execPath, [...flags, '--dump-config'], {
    cwd: temp, env, encoding: 'utf8', timeout: 45000, stdio: ['ignore', 'pipe', 'pipe'],
  })
  const normal = [bin, '--profile', 'web']
  dump(...normal)
  const original = join(home, 'profiles/web')
  const overrides = join(original, 'cordis.patch.yml')
  const manifest = join(original, 'package.json')
  const pkg = readFileSync(manifest, 'utf8')
  writeFileSync(overrides, '- [\n')
  assert.throws(() => dump(...normal))
  assert.match(dump(...args), /deck-recovery/)
  assert.equal(readFileSync(overrides, 'utf8'), '- [\n')
  writeFileSync(overrides, '[]\n')
  const broken = JSON.parse(pkg)
  const plugin = 'deck-synthetic-broken'
  const dir = join(original, 'node_modules', plugin)
  mkdirSync(dir, { recursive: true })
  writeFileSync(join(dir, 'package.json'), JSON.stringify({
    name: plugin, version: '1.0.0', dsh: { bundle: { patch: './cordis.patch.yml' } },
  }))
  // DSH correctly skips missing or malformed bundles. Simulate a *loaded*
  // plugin that terminates its own fixture process during initialization.
  writeFileSync(join(dir, 'cordis.patch.yml'),
    '- insert:\n    - id: deck-synthetic-broken\n      name: ' + join(dir, 'broken.mjs') + '\n')
  writeFileSync(join(dir, 'broken.mjs'), 'export function apply() { process.exit(47) }\n')
  broken.dependencies = { [plugin]: '1.0.0' }
  broken.dsh.profile.bundles.push(plugin)
  writeFileSync(manifest, JSON.stringify(broken))
  assert.match(dump(...normal), /deck-synthetic-broken/)
  const host = ['--host', '127.0.0.1', '--port', '0', '--no-open']
  assert.throws(() => execFileSync(process.execPath, [...normal, ...host], {
    cwd: temp, env, timeout: 30000, stdio: 'pipe',
  }), error => error.status === 47)
  const fresh = dump(...args)
  assert.match(fresh, /deck-recovery/)
  assert.doesNotMatch(fresh, /deck-synthetic-broken/)
  assert.deepEqual(JSON.parse(readFileSync(manifest, 'utf8')), broken)
  const child = spawn(process.execPath, [...args, ...host], { cwd: temp, env })
  const exit = once(child, 'exit')
  let diagnostic = ''
  child.stderr.on('data', chunk => { diagnostic = (diagnostic + chunk).slice(-1200) })
  try {
    const origin = await new Promise((resolve, reject) => {
      const timer = setTimeout(() => { reject(new Error('Web never became ready')) }, 60000)
      child.stdout.on('data', chunk => {
        const match = String(chunk).match(/dsh web:\s*(http:\/\/127\.0\.0\.1:\d+\/\?token=\S+)/)
        if (match) { clearTimeout(timer); resolve(match[1]) }
      })
      exit.then(() => { clearTimeout(timer); reject(new Error('DSH exited before readiness')) })
    })
    const initial = await fetch(origin, { redirect: 'manual' })
    const cookie = initial.headers.get('set-cookie')?.split(';')[0]
    const html = cookie ? await (await fetch(new URL('/', origin), { headers: { cookie } })).text() : await initial.text()
    assert.ok(html.includes('deck-recovery'), 'Recovery module missing from DSH bootstrap')
  } catch (error) {
    console.error(diagnostic.replace(/token=[^\s&]+/g, 'token=***'))
    throw error
  } finally {
    child.kill('SIGTERM')
    const force = setTimeout(() => child.kill('SIGKILL'), 5000)
    await exit
    clearTimeout(force)
  }
  writeFileSync(manifest, pkg)
  assert.doesNotMatch(dump(...normal), /deck-recovery/)
})
