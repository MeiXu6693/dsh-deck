// Fast offline checks. Browser packages and DSH are only needed by the matrix.
import assert from 'node:assert/strict'
import { execFileSync } from 'node:child_process'
import { existsSync, mkdtempSync, readFileSync, rmSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import test from 'node:test'
import { fingerprint, identify, prepare, verdict } from './check.mjs'
import { fault, markdown, stages, suggestions } from './diagnose.mjs'
import { connected, loopback, placed } from './probe.mjs'

test('the isolated DSH uses the real Web host loopback policy', () => {
  const patch = new URL('../../../app/src/main/assets/harness/deck-web.yml', import.meta.url)
  assert.ok(readFileSync(patch, 'utf8').includes(loopback))
})

test('pin distinct engines and keep the newest as the native control', () => {
  const { dependencies } = JSON.parse(readFileSync(new URL('./package.json', import.meta.url), 'utf8'))
  const engines = Object.keys(dependencies).filter(key => /^chrome\d+$/.test(key))
  const majors = engines.map(key => Number(key.slice(6)))
  assert.ok(new Set(majors).size >= 3)
  assert.equal(majors.at(-1), Math.max(...majors))
  for (const [i, key] of engines.entries()) {
    const version = /^npm:@sparticuz\/chromium@(\d+)\.\d+\.\d+$/.exec(dependencies[key])
    assert.equal(Number(version?.[1]), majors[i])
  }
})

test('the locked run retains only the upstream DSH root, without installing packages', t => {
  const dir = mkdtempSync(join(tmpdir(), 'deck-lock-'))
  t.after(() => rmSync(dir, { recursive: true, force: true }))
  const result = prepare(dir, 'locked')
  const { packages } = JSON.parse(readFileSync(join(dir, 'package-lock.json')))
  assert.deepEqual(packages[''].dependencies, { '@deepseek-ai/dsh': result.dsh })
  assert.ok(!Object.keys(packages).some(key => key.includes('/dsh-deck-')))
  assert.ok(!existsSync(join(dir, 'node_modules')))
})

test('a candidate must match the resolved DSH tarball and identify the Web build', () => {
  const lock = readFileSync(new URL('../../harness/package-lock.json', import.meta.url), 'utf8')
  const { packages } = JSON.parse(lock)
  const cli = packages['node_modules/@deepseek-ai/dsh']
  const web = packages['node_modules/@deepseek-ai/dsh-web-frontend']
  const result = identify(lock, cli.version, cli.integrity)
  assert.equal(result.web, web.version)
  assert.equal(result.webIntegrity, web.integrity)
  assert.throws(() => identify(lock, 'invalid'))
  assert.throws(() => identify(lock, cli.version, 'sha512-stale'))
  assert.throws(() => identify(lock.replace(web.resolved, 'file:other'), cli.version))
  assert.throws(() => identify(lock.replace(web.integrity, ''), cli.version))
  assert.notEqual(identify(lock + '\n', cli.version).lock, result.lock)
})

test('reject non-version npm inputs before launching npm', () => {
  const checker = import.meta.dirname + '/check.mjs'
  for (const value of ['next', 'https://example.invalid', '--help', '1.0.0;id', '1.0.0/path']) {
    assert.throws(() => execFileSync(process.execPath, [checker, value], { stdio: 'pipe' }),
      error => error.status === 2 && /exact DSH version/.test(error.stderr))
  }
})

test('daily results are specific to a channel and full dependency graph', () => {
  const key = fingerprint('alpha', 'first')
  assert.match(key, /^[0-9a-f]{64}$/)
  assert.equal(fingerprint('alpha', 'first'), key)
  assert.notEqual(fingerprint('latest', 'first'), key)
  assert.notEqual(fingerprint('alpha', 'changed'), key)
})

test('a handshake or a session response alone is insufficient, including after reload', () => {
  const api = { 'session/list': 200 }
  const first = { sent: 2, received: 1 }
  const row = { api, sockets: [first] }
  assert.ok(connected(row, 0))
  assert.ok(!connected(row, 1))
  for (const problem of [{ sent: 0 }, { received: 0 }, { failed: true }]) {
    row.sockets = [first, { ...first, ...problem }]
    assert.ok(!connected(row, 0))
    assert.ok(!connected(row, 1))
  }
  row.sockets = [first, first]
  assert.ok(connected(row, 1))
  api['session/list'] = 401
  assert.ok(!connected(row, 1))
})

test('check geometry and fallback independently on a partial anchor implementation', () => {
  const features = { fallback: ['picker'] }
  const menu = { gap: 4, dx: 0, inView: true, fallback: false }
  const picker = { ...menu, gap: 8, fallback: true }
  assert.ok(placed(menu, false, features))
  assert.ok(placed(picker, true, features))
  assert.ok(!placed({ ...menu, fallback: true }, false, features))
  for (const problem of [{ inView: false }, { gap: -25 }, { dx: 40 }, { fallback: false }]) {
    assert.ok(!placed({ ...picker, ...problem }, true, features))
  }
})

test('an unknown method, page text, or bootstrap URL cannot become a patch or a log field', () => {
  const input = 'secretName is not a function https://host.invalid/?token=DO_NOT_LOG'
  const errors = [fault('TypeError', input), fault('Error', 'DO_NOT_LOG'), fault(null, 'list.toSorted is not a function')]
  assert.deepEqual(errors, ['unknown-call', 'pageerror', 'Array.prototype.toSorted'])
  const row = { version: '103', steps: { models: 'FAIL' }, errors, features: { missing: [] } }
  row.hints = suggestions(row)
  const summary = markdown({ source: 'locked', status: 'FAIL', rows: [row] })
  assert.match(summary, /listProviders/)
  assert.doesNotMatch(summary, /secretName|token=|host.invalid|DO_NOT_LOG|provide\(/)
})

test('suggest a missing API guard only when the call failed and the API is absent', () => {
  const api = fault(null, 'TypeError: Object.groupBy is not a function')
  assert.equal(api, 'Object.groupBy')
  const row = { errors: [], steps: {}, features: { missing: [api] } }
  assert.deepEqual(suggestions(row), [])
  row.errors.push(api)
  assert.match(suggestions(row).join(''), /provide\(Object, 'groupBy'.*undefined/)
  assert.match(suggestions(row).join(''), /符号键/)
  assert.doesNotMatch(suggestions(row, row).join(''), /provide\(/)
  row.features.missing = []
  assert.doesNotMatch(suggestions(row).join(''), /provide\(/)
})

test('prefer a specific missing method to cascading layout symptoms', () => {
  const api = fault('TypeError', 'models.toSorted is not a function')
  const row = { errors: [api], steps: { models: 'FAIL', picker: 'FAIL' }, features: { missing: [api] } }
  assert.equal(suggestions(row).length, 1)
  assert.match(suggestions(row)[0], /provide\(Array.prototype, 'toSorted'/)
})

test('separate unsupported syntax, shared failures, and old URL parsing', () => {
  const row = { steps: { preview: 'FAIL' }, errors: [] }
  assert.match(suggestions(row).join(''), /resourceUrl/)
  assert.match(suggestions(row, row).join(''), /原生对照/)
  row.errors.push(fault('SyntaxError', "Unexpected token '{'"))
  assert.match(suggestions(row).join(''), /无法用运行时补丁/)
  assert.doesNotMatch(suggestions(row).join(''), /provide|resourceUrl/)
})

test('a blocked drawer on reload is distinguished from missing history content', () => {
  const row = { version: '103', steps: { history: 'FAIL' }, errors: [], waitingFor: '侧边栏可操作' }
  row.hints = suggestions(row)
  const report = markdown({ source: 'alpha', status: 'FAIL', rows: [row] })
  assert.match(report, /侧边栏可操作/)
  assert.match(report, /模态遮挡/)
  assert.doesNotMatch(report, /findLast|provide\(/)
})

test('no empty, partial, wrong-engine, or failed run can be cached as passing', () => {
  const row = { version: '103.0.1.0', steps: Object.fromEntries(Object.keys(stages).map(k => [k, 'PASS'])), errors: [] }
  assert.equal(verdict([row], ['103']), 'PASS')
  assert.equal(verdict([], []), 'BLOCKED')
  assert.equal(verdict([row], ['103', '115']), 'BLOCKED')
  assert.equal(verdict([row], ['115']), 'BLOCKED')
  assert.equal(verdict([{ ...row, blocked: 'DSH' }], ['103']), 'BLOCKED')
  assert.equal(verdict([{ ...row, errors: ['TypeError'] }], ['103']), 'FAIL')
  for (const stage of Object.keys(stages)) {
    assert.equal(verdict([{ ...row, steps: { ...row.steps, [stage]: 'FAIL' } }], ['103']), 'FAIL')
    assert.equal(verdict([{ ...row, steps: { ...row.steps, [stage]: undefined } }], ['103']), 'FAIL')
  }
})
