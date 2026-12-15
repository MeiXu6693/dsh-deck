// deck-fs-search 的宿主侧单测：不连设备，直接用 node 跑。
//   node tools/harness/test-fs-search.mjs              # 只测搜索核心
//   DECK_DSH_TOOLS_MODULE=/app/node_modules/@deepseek-ai/dsh-tools/lib/index.js \
//     node tools/harness/test-fs-search.mjs --plugin  # 额外做插件注册/渲染冒烟
//
// 断言只覆盖文档约定的行为：workspace 边界、跳过项可见、限额显式、错误显式、零 spawn。

import assert from 'node:assert/strict'
import { promises as fs } from 'node:fs'
import os from 'node:os'
import path from 'node:path'

const core = await import('../../app/src/main/assets/harness/deck-fs-search-core.mjs')
const { DEFAULTS, FsSearchError, globSearch, grepSearch } = core

const results = []
async function test(name, fn) {
  try { await fn(); results.push({ ok: true, name }) }
  catch (error) { results.push({ ok: false, name, reason: error instanceof Error ? error.message : String(error) }) }
}
function codeOf(error) { return error instanceof FsSearchError ? error.code : 'NOT_FS_SEARCH_ERROR' }
async function rejects(promise, code) {
  try { await promise } catch (error) { assert.equal(codeOf(error), code, 'expected ' + code + ', got ' + codeOf(error)); return }
  assert.fail('expected rejection ' + code)
}

const root = await fs.mkdtemp(path.join(os.tmpdir(), 'deck-fs-search-'))
const settings = { ...DEFAULTS, workspaceRoot: root }
async function put(rel, text) {
  const abs = path.join(root, rel)
  await fs.mkdir(path.dirname(abs), { recursive: true })
  await fs.writeFile(abs, text)
}
await put('a.kt', 'fun a()\n// TODO: alpha\n')
await put('dir/b.kt', 'fun b() { TODO beta }\n')
await put('dir/deep/c.md', '# doc\nTODO gamma\n')
await put('.git/config', 'TODO ignored\n')
await put('node_modules/x/y.kt', 'TODO ignored\n')
await put('.deck-legacy/z.kt', 'TODO ignored\n')
await put('bin.dat', 'abc\u0000def')
await fs.writeFile(path.join(root, 'big.kt'), 'x'.repeat(1200 * 1024))
try { await fs.symlink('/etc', path.join(root, 'escape')) } catch {}

await test('glob 递归匹配并稳定排序', async () => {
  const value = await globSearch({ pattern: '**/*.kt' }, settings)
  assert.deepEqual(value.paths, ['a.kt', 'big.kt', 'dir/b.kt'])
  assert.equal(value.truncated, false)
  assert.ok(value.scanned.files >= 3)
})

await test('glob 无斜杠时匹配 basename', async () => {
  const value = await globSearch({ pattern: '*.md' }, settings)
  assert.deepEqual(value.paths, ['dir/deep/c.md'])
})

await test('glob 跳过 .git/node_modules/.deck-* 且把跳过项报出来', async () => {
  const value = await globSearch({ pattern: '**/*' }, settings)
  const joined = value.paths.join(',')
  assert.ok(!joined.includes('.git/'))
  assert.ok(!joined.includes('node_modules/'))
  assert.ok(!joined.includes('.deck-legacy/'))
  const reasons = value.skipped.map((s) => s.reason)
  assert.ok(reasons.includes('excluded-directory'))
  assert.ok(reasons.includes('deck-internal'))
})

await test('不跟随符号链接跳出 workspace', async () => {
  const value = await globSearch({ pattern: '**/*' }, settings)
  assert.ok(!value.paths.some((p) => p.startsWith('escape/')))
  assert.ok(value.skipped.some((s) => s.reason === 'symlink'))
})

await test('grep 行号与排序', async () => {
  const value = await grepSearch({ pattern: 'TODO' }, settings)
  assert.deepEqual(value.matches.map((m) => m.path + ':' + m.lineNumber), ['a.kt:2', 'dir/b.kt:1', 'dir/deep/c.md:2'])
})

await test('grep include 过滤', async () => {
  const value = await grepSearch({ pattern: 'TODO', include: '*.md' }, settings)
  assert.deepEqual(value.matches.map((m) => m.path), ['dir/deep/c.md'])
})

await test('grep 跳过二进制与超大文件并报原因', async () => {
  const value = await grepSearch({ pattern: 'x' }, settings)
  const reasons = value.skipped.map((s) => s.reason)
  assert.ok(reasons.includes('binary'))
  assert.ok(reasons.includes('file-too-large'))
})

await test('maxMatches 截断必须显式', async () => {
  const value = await grepSearch({ pattern: 'TODO' }, { ...settings, maxMatches: 1 })
  assert.equal(value.matches.length, 1)
  assert.equal(value.truncated, true)
  assert.equal(value.truncatedReason, 'maxMatches')
})

await test('非法正则显式报错', async () => {
  await rejects(grepSearch({ pattern: '(' }, settings), 'FS_INVALID_REGEX')
})

await test('非法 glob 显式报错', async () => {
  await rejects(globSearch({ pattern: '{a' }, settings), 'FS_INVALID_GLOB')
})

await test('越界路径显式报错', async () => {
  await rejects(globSearch({ pattern: '*', path: '../..' }, settings), 'FS_ROOT_OUTSIDE_WORKSPACE')
})

await test('超时显式报错', async () => {
  await rejects(grepSearch({ pattern: 'TODO' }, { ...settings, timeoutMs: -1 }), 'FS_TIMEOUT')
})

await test('核心模块零 spawn', async () => {
  const source = await fs.readFile(new URL('../../app/src/main/assets/harness/deck-fs-search-core.mjs', import.meta.url), 'utf8')
  assert.ok(!/from\s+'node:child_process'/.test(source), 'core imports node:child_process')
  assert.ok(!/require\(['"]child_process/.test(source), 'core requires child_process')
  assert.ok(!/\bspawn\s*\(/.test(source), 'core calls spawn(')
  assert.ok(!/\bexecFile\b/.test(source), 'core calls execFile')
})

const wantPlugin = process.argv.includes('--plugin')
if (wantPlugin) {
  await test('插件注册 glob/grep 并能执行', async () => {
    const plugin = await import('../../app/src/main/assets/harness/deck-fs-search.mjs')
    const registered = []
    plugin.apply({ tools: { register: (tool) => registered.push(tool) } }, { workspaceRoot: root })
    assert.deepEqual(registered.map((t) => t.name), ['glob', 'grep'])
    const value = await registered[0].execute({ pattern: '**/*.kt' })
    assert.deepEqual(value.paths, ['a.kt', 'big.kt', 'dir/b.kt'])
    const text = registered[1].output.render({}, await registered[1].execute({ pattern: 'TODO' })).map((c) => c.text).join('\n')
    assert.ok(text.includes('a.kt:2:'))
    assert.ok(text.includes('root: .'))
  })
} else {
  results.push({ ok: true, name: '插件冒烟（未启用，传 --plugin 且设置 DECK_DSH_TOOLS_MODULE 才跑）' })
}

await fs.rm(root, { recursive: true, force: true })
for (const item of results) console.log((item.ok ? 'PASS ' : 'FAIL ') + item.name + (item.ok ? '' : ' :: ' + item.reason))
const failed = results.filter((item) => !item.ok)
console.log('\n' + (results.length - failed.length) + '/' + results.length + ' passed')
if (failed.length > 0) process.exitCode = 1
