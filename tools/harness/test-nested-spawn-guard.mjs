#!/usr/bin/env node
// 验证 DSH 宿主的 PRoot 内嵌 spawn 守卫（app/src/main/assets/harness/android-session-publish.cjs）：
//   observe（默认）只记录、放行；block 抛 DECK_NESTED_SPAWN_BLOCKED，ESM 具名导入同样被拦；allow 整体放行。
// 只在主机上跑：它自己用 child_process 起子进程，守卫只在子进程里生效。
import { spawnSync } from 'node:child_process'
import fs from 'node:fs'
import os from 'node:os'
import path from 'node:path'
import { fileURLToPath } from 'node:url'

const here = path.dirname(fileURLToPath(import.meta.url))
const preload = path.resolve(here, '../../app/src/main/assets/harness/android-session-publish.cjs')
const tmp = fs.mkdtempSync(path.join(os.tmpdir(), 'deck-spawn-guard-'))
let failed = 0

function check(name, ok, detail) {
    if (ok) {
        console.log('PASS ' + name)
    } else {
        failed += 1
        console.log('FAIL ' + name + (detail ? ': ' + detail : ''))
    }
}

function run(script, env) {
    return spawnSync(process.execPath, ['--require', preload, '-e', script], {
        env: { ...process.env, ...env },
        encoding: 'utf8',
    })
}

try {
    const observeLog = path.join(tmp, 'observe.log')
    const observe = run(
        "const cp = require('node:child_process');" +
        "const r = cp.spawnSync(process.execPath, ['-e', 'process.exit(0)']);" +
        "process.stdout.write(String(r.status));",
        { DECK_NESTED_SPAWN: 'observe', DECK_SPAWN_LOG: observeLog },
    )
    check('observe 放行 spawnSync', observe.status === 0 && observe.stdout.trim() === '0', observe.stderr || '')
    check('observe 写入拦截日志', fs.existsSync(observeLog) && fs.readFileSync(observeLog, 'utf8').includes('spawnSync'), 'log missing')

    const blockLog = path.join(tmp, 'block.log')
    const block = run(
        "const cp = require('node:child_process');" +
        "try { cp.spawnSync(process.execPath, ['-e', '0']); process.stdout.write('ALLOWED') }" +
        "catch (error) { process.stdout.write(String(error.code)) }",
        { DECK_NESTED_SPAWN: 'block', DECK_SPAWN_LOG: blockLog },
    )
    check('block 抛 DECK_NESTED_SPAWN_BLOCKED', block.stdout.trim() === 'DECK_NESTED_SPAWN_BLOCKED', block.stdout + (block.stderr || ''))

    const esm = run(
        "import('node:child_process').then((cp) => {" +
        "  try { cp.spawnSync(process.execPath, ['-e', '0']); process.stdout.write('ALLOWED') }" +
        "  catch (error) { process.stdout.write(String(error.code)) }" +
        "})",
        { DECK_NESTED_SPAWN: 'block', DECK_SPAWN_LOG: path.join(tmp, 'esm.log') },
    )
    check('ESM 具名导入同样被拦', esm.stdout.trim() === 'DECK_NESTED_SPAWN_BLOCKED', esm.stdout + (esm.stderr || ''))

    const allow = run(
        "const cp = require('node:child_process');" +
        "const r = cp.spawnSync(process.execPath, ['-e', 'process.exit(7)']);" +
        "process.stdout.write(String(r.status));",
        { DECK_NESTED_SPAWN: 'allow', DECK_SPAWN_LOG: path.join(tmp, 'allow.log') },
    )
    check('allow 整体放行', allow.stdout.trim() === '7', allow.stderr || '')
} finally {
    fs.rmSync(tmp, { recursive: true, force: true })
}

if (failed === 0) {
    console.log('spawn guard: 全部通过')
    process.exit(0)
} else {
    console.log('spawn guard: ' + failed + ' 项失败')
    process.exit(1)
}
