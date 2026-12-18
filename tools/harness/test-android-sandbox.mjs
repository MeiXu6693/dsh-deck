// Run with Node >= 24 and DECK_HARNESS_RUNTIME pointing at an unpacked DSH
// distribution. Only the Android socket and approval answers are simulated.
import assert from 'node:assert/strict'
import { spawn } from 'node:child_process'
import { randomUUID } from 'node:crypto'
import { once } from 'node:events'
import { copyFile, mkdir, mkdtemp, readFile, readdir, rm, writeFile } from 'node:fs/promises'
import { createServer } from 'node:net'
import { tmpdir } from 'node:os'
import { join, resolve } from 'node:path'

const runtime = resolve(process.env.DECK_HARNESS_RUNTIME ?? 'tools/harness')
const runner = join(runtime, 'node_modules/@deepseek-ai/dsh/lib/bin.js')
const assets = resolve(import.meta.dirname, '../../app/src/main/assets/harness')
const tmp = await mkdtemp(join(tmpdir(), 'deck-check-'))
const work = join(tmp, 'work')
const config = join(tmp, 'config')
const report = join(tmp, 'result')
const socket = join(tmp, 'sandbox.sock')
const key = randomUUID()
const requests = []

function frame(type, body = '') {
  const payload = Buffer.from(body)
  const header = Buffer.alloc(5)
  header[0] = type.charCodeAt(0)
  header.writeUInt32BE(payload.length, 1)
  return Buffer.concat([header, payload])
}

const server = createServer(client => {
  let bytes = Buffer.alloc(0)
  let request
  client.on('error', () => {})
  client.on('data', chunk => {
    bytes = Buffer.concat([bytes, chunk])
    if (!request) {
      const i = bytes.indexOf(10)
      if (i < 0) return
      request = JSON.parse(bytes.subarray(0, i))
      bytes = bytes.subarray(i + 1)
      const terminal = request.argv?.at(-1) === '-i'
      requests.push(request)
      client.write(frame('R', terminal ? '999999' : ''))
      if (request.op === 'status') {
        client.write(frame('O', JSON.stringify({ root: request.root, ready: true, network: false, detail: 'partial' })))
        client.end(frame('X', Buffer.alloc(4)))
      }
      if (terminal) client.write(frame('O', '\x1b]133;D;0\x07dsh> '))
    }
    while (bytes.length >= 5 && bytes.length >= 5 + bytes.readUInt32BE(1)) {
      const type = String.fromCharCode(bytes[0])
      const end = 5 + bytes.readUInt32BE(1)
      if (type === 'I' && request.op === 'download') assert.equal(bytes.subarray(5, end).toString(), 'fixture')
      bytes = bytes.subarray(end)
      if (type === 'C' || type === 'T') {
        client.write(frame('O', request.op === 'download' ? request.approvedTarget : 'transport-ok\n'))
        client.end(frame('X', Buffer.alloc(4)))
      }
    }
  })
})

try {
  await mkdir(work)
  await mkdir(config)
  for (const name of await readdir(assets)) {
    if (/\.[cm]js$/.test(name)) await copyFile(join(assets, name), join(config, name))
  }
  const fixture = join(import.meta.dirname, 'fixtures/android-host.mjs')
  const patch = join(config, 'deck-web.yml')
  const base = (await readFile(join(assets, 'deck-web.yml'), 'utf8')).replaceAll('__DECK_CONFIG__', config)
  await writeFile(patch, base + `\n- insert:\n    - id: deck-sandbox-fixture\n      name: ${JSON.stringify(fixture)}\n`)
  server.listen(socket)
  await once(server, 'listening')
  const child = spawn(process.execPath, [runner, '--profile', 'web', '--patch', patch,
    '--host', '127.0.0.1', '--port', '0', '--no-open'], {
    cwd: work, timeout: 45_000, killSignal: 'SIGKILL',
    env: {
      PATH: process.env.PATH, HOME: work, DSH_HOME: join(tmp, 'home'), TMPDIR: tmp,
      DECK_TEST_REPORT: report, DECK_WORK_ROOT: work, DECK_SHARED_WORKSPACES: '1',
      DECK_HARNESS_RUNTIME: runtime, DECK_SESSION_CONTROLLER_SHIM: '0',
      DECK_ANDROID_SANDBOX_SOCKET: socket, DECK_ANDROID_SANDBOX_KEY: key,
      DECK_SYNTHETIC_CREDENTIAL: 'must-not-be-forwarded',
    },
  })
  child.stdout.resume()
  let error = ''
  child.stderr.on('data', bytes => { error = (error + bytes).slice(-2000) })
  const [code] = await once(child, 'exit')
  const log = await readFile(report, 'utf8').catch(() => 'Fixture did not start')
  assert.equal(code, 0, log + '\n' + error.replaceAll(key, '[redacted]').replace(/https?:\/\/\S+/g, '[URL]'))
  assert.match(log, /PASS\n$/)
  assert.ok(requests.every(req => req.key === key && req.root === join(work, 'dsh-deck/docs')))
  assert.ok(requests.every(req => !JSON.stringify(req.env ?? {}).includes('must-not-be-forwarded')))
  assert.deepEqual(requests.filter(r => r.mode === 'danger-full-access').map(r => r.approvedTarget),
    ['/sdcard/Download/fixture.txt', '/usr/bin/apt-get', '/sdcard/Download/output.txt'])
  assert.ok(requests.filter(r => r.mode !== 'danger-full-access').every(r => !r.approvedTarget))
  assert.equal(requests.filter(r => r.argv?.at(-1) === '-i').length, 2)
  console.log('Deck Android sandbox dispatch passed (%d checks)', log.split('\nok ').length - 1)
} finally {
  server.close()
  await rm(tmp, { recursive: true, force: true })
}
