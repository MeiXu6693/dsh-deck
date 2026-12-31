// Run the installed DSH Web profile on loopback with a disposable home and no model.
import assert from 'node:assert/strict'
import { execFileSync, spawn } from 'node:child_process'
import { randomBytes } from 'node:crypto'
import { createServer } from 'node:http'
import { once } from 'node:events'
import { copyFile, cp, mkdir, mkdtemp, readFile, readdir, rm, writeFile } from 'node:fs/promises'
import { join, resolve } from 'node:path'
import { bundleScript } from './fixtures/bundle-script.mjs'

const runtime = resolve(process.env.DECK_HARNESS_RUNTIME ?? import.meta.dirname)
const runner = join(runtime, 'node_modules/@deepseek-ai/dsh/lib/bin.js')
const assets = resolve(import.meta.dirname, '../../app/src/main/assets/harness')
// DSH grants writes under platform temp roots. Keep the test workspace outside /tmp.
const tmp = await mkdtemp(join(process.cwd(), '.deck-check-'))
const work = join(tmp, 'work')
const config = join(tmp, 'config')
const report = join(tmp, 'result')
const home = join(tmp, 'home')
const bundle = process.env.DECK_TEST_BUNDLE
const preloads = []
const rpc = []
let claimed
const authorization = randomBytes(32).toString('hex')
const server = createServer(async (req, res) => {
  if (req.headers.authorization !== authorization) return res.writeHead(403).end()
  let body = ''
  for await (const chunk of req) body += chunk
  const { method, id, params } = JSON.parse(body)
  rpc.push(method)
  const tools = [{ name: 'hand_to_user', description: 'Pause for the user', inputSchema: { type: 'object' } }]
  let result
  if (method === 'deck/claimTurn' && !claimed && typeof params?.token === 'string' && params.token) {
    claimed = params.token
    result = {}
  } else if (method === 'phone/capabilities' && claimed) {
    result = { schemaVersion: 1, tools: ['phone_list_apps', 'hand_to_user'] }
  } else if (method === 'tools/list' && claimed) {
    result = { tools }
  } else if (method === 'deck/releaseTurn' && claimed && params?.token === claimed) {
    claimed = undefined
    result = {}
  } else return res.writeHead(400).end()
  res.writeHead(200, { 'Content-Type': 'application/json' }).end(JSON.stringify({ jsonrpc: '2.0', id, result }))
})
try {
  await mkdir(work, { recursive: true })
  await mkdir(config)
  await mkdir(join(tmp, 'scratch'))
  for (const name of await readdir(assets)) {
    if (name === 'deck-cua-compat.cjs') await writeFile(join(config, name), bundleScript(name))
    else if (/\.[cm]js$/.test(name)) await copyFile(join(assets, name), join(config, name))
  }
  const fixture = join(import.meta.dirname, 'fixtures/android-host.mjs')
  const patch = join(config, 'deck-web.yml')
  const base = (await readFile(join(assets, 'deck-web.yml'), 'utf8')).replaceAll('__DECK_CONFIG__', config)
  // Use the provider's native method surface in this loopback fixture.
  // The capability check must also run when the OS cannot launch PTC.
  const nativeCua = bundle ? '\n- id: dsh-cua-android\n  config:\n    cua:\n      agentPreset: false\n' : ''
  await writeFile(patch, base + nativeCua + `\n- insert:\n    - id: deck-sandbox-fixture\n      name: ${JSON.stringify(fixture)}\n`)
  if (bundle) {
    const release = join(tmp, 'release')
    await cp(bundle, join(release, 'node_modules', 'dsh-deck-bridge'), { recursive: true })
    execFileSync(process.execPath, ['-e', bundleScript('deck-register-bundle.cjs')], {
      cwd: release, env: { DSH_HOME: home, NODE_PATH: join(runtime, 'node_modules') },
    })
    server.listen(0, '127.0.0.1')
    await once(server, 'listening')
    await writeFile(join(home, 'fixture.json'), JSON.stringify({
      phone: { url: 'http://127.0.0.1:' + server.address().port + '/mcp', authorization },
      hostId: randomBytes(16).toString('hex'),
      control: { url: '@deck-control-' + randomBytes(16).toString('hex'), authorization: randomBytes(32).toString('hex') },
    }), { mode: 0o600 })
    preloads.push('--require', join(import.meta.dirname, 'fixtures/phone-host.cjs'))
  }
  const child = spawn(process.execPath, [...preloads, runner, '--profile', 'web', '--patch', patch,
    '--host', '127.0.0.1', '--port', '0', '--no-open'], {
    cwd: work, timeout: 45_000, killSignal: 'SIGKILL',
    env: {
      PATH: process.env.PATH, HOME: work, DSH_HOME: home, DECK_TEST_PROVIDER: bundle ? '1' : '0', TMPDIR: join(tmp, 'scratch'),
      DECK_TEST_CONFIG: config, DECK_TEST_REPORT: report, DECK_WORK_ROOT: work, DECK_SHARED_WORKSPACES: '1',
      DECK_HARNESS_RUNTIME: runtime, DECK_SESSION_CONTROLLER_SHIM: '0',
    },
  })
  child.stdout.resume()
  let error = ''
  child.stderr.on('data', bytes => { error = (error + bytes).slice(-2000) })
  const [code] = await once(child, 'exit')
  const log = await readFile(report, 'utf8').catch(() => 'Fixture did not start')
  assert.equal(code, 0, log + '\n' + error.replace(/https?:\/\/\S+/g, '[URL]'))
  assert.match(log, /PASS\n$/)
  if (bundle) {
    assert.deepEqual(rpc, ['deck/claimTurn', 'phone/capabilities', 'tools/list', 'deck/releaseTurn'])
    assert.equal(claimed, undefined, 'phone turn must be released with its original token')
    console.log('PASS profile registration, CUA provider, handoff discovery, authenticated host control')
  }
  console.log(log.trim().split('\n').filter(line => line.startsWith('bash ') || line === 'PASS').join('\n'))
} finally {
  server.close()
  await rm(tmp, { recursive: true, force: true })
}
