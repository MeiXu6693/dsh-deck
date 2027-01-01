// The upgrade check installs into a scratch directory only. Keep downloads
// outside the browser / DSH process, which runs without networking in CI.
import { execFileSync } from 'node:child_process'
import { createHash } from 'node:crypto'
import { copyFileSync, existsSync, mkdirSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join, resolve } from 'node:path'
import { markdown, stages, suggestions } from './diagnose.mjs'

const root = resolve(import.meta.dirname, '../../..')
const harness = join(root, 'tools/harness')
const shell = join(root, 'app/src/main/assets/webshell')
const output = join(root, 'build/webview')
const driverFiles = ['package.json', 'package-lock.json', 'probe.mjs', 'diagnose.mjs']
const assets = ['dsh-compat.js', 'safe-area.js']
const dsh = '@deepseek-ai/dsh'
const version = /^\d+\.\d+\.\d+(?:-[a-z0-9]+(?:\.[a-z0-9]+)*)?$/i
const read = file => readFileSync(file, 'utf8')
const sha = value => createHash('sha256').update(value).digest('hex')

function npm(cwd, ...args) {
  const env = { PATH: process.env.PATH, HOME: cwd, NPM_CONFIG_UPDATE_NOTIFIER: 'false' }
  if (process.env.NPM_CONFIG_CACHE) env.NPM_CONFIG_CACHE = process.env.NPM_CONFIG_CACHE
  if (process.env.NPM_CONFIG_OFFLINE === 'true') env.NPM_CONFIG_OFFLINE = 'true'
  // Give the whole dependency graph time to resolve, but do not let one
  // stalled registry lookup consume the retry budget. Tarballs can be large.
  const timeout = args.includes('--package-lock-only') ? 420000 : 240000
  const fetchTimeout = args[0] === 'ci' ? 120000 : 30000
  return execFileSync('npm', [...args, '--ignore-scripts', '--no-audit', '--no-fund',
    '--registry=https://registry.npmjs.org', '--fetch-retries=2', '--fetch-retry-mintimeout=1500',
    '--fetch-retry-maxtimeout=6000', '--fetch-timeout=' + fetchTimeout], {
    cwd, env, encoding: 'utf8', stdio: 'pipe', timeout, killSignal: 'SIGKILL',
  })
}

export function identify(lock, expected, integrity) {
  const packages = JSON.parse(lock).packages
  const cli = packages['node_modules/' + dsh]
  const web = packages['node_modules/' + dsh + '-web-frontend']
  if (cli.version !== expected || (integrity && cli.integrity !== integrity) || !version.test(web.version) ||
      cli.inBundle || web.inBundle) {
    throw new Error('DSH package mismatch')
  }
  // The Deck lock has already gone through runtime_contract.inputs(). Ensure
  // freshly resolved dependencies are registry tarballs with integrity too.
  for (const [path, entry] of Object.entries(packages)) {
    if (!path || (entry.inBundle && !entry.resolved)) continue
    if (!/^https:\/\/registry\.npmjs\.org\/[\w@./+-]+\.tgz$/.test(entry.resolved) ||
        !/^sha512-[A-Za-z0-9+/]{86}==$/.test(entry.integrity)) throw new Error('Unverified package')
  }
  return { dsh: cli.version, integrity: cli.integrity, web: web.version, webIntegrity: web.integrity, lock: sha(lock) }
}

export function prepare(runtime, source) {
  const manifest = join(runtime, 'package.json')
  const lock = join(runtime, 'package-lock.json')
  if (source === 'locked') {
    // Retain the exact DSH graph, including Deck's overrides. Let npm prune
    // unrelated APK roots offline, before downloading or executing anything.
    const pkg = JSON.parse(read(join(harness, 'package.json')))
    const expected = pkg.dependencies[dsh]
    writeFileSync(manifest, JSON.stringify({ ...pkg, dependencies: { [dsh]: expected } }))
    copyFileSync(join(harness, 'package-lock.json'), lock)
    const pinned = JSON.parse(read(lock)).packages
    npm(runtime, 'install', '--package-lock-only', '--offline')
    for (const [path, item] of Object.entries(JSON.parse(read(lock)).packages)) {
      if (path && (pinned[path]?.integrity !== item.integrity || pinned[path]?.version !== item.version)) {
        throw new Error('Unexpected change to locked dependency')
      }
    }
    return identify(read(lock), expected, pinned['node_modules/' + dsh].integrity)
  }
  const metadata = JSON.parse(npm(runtime, 'view', dsh + '@' + source, 'version', 'dist.integrity', '--json', '--prefer-online'))
  if (!version.test(metadata.version) || !metadata['dist.integrity'] ||
      (version.test(source) && source !== metadata.version)) throw new Error('Invalid registry response')
  writeFileSync(manifest, JSON.stringify({
    name: 'deck-webview-dsh', private: true, dependencies: { [dsh]: metadata.version },
  }))
  npm(runtime, 'install', '--package-lock-only', '--prefer-online')
  return identify(read(lock), metadata.version, metadata['dist.integrity'])
}

function run(dir, report) {
  const options = { cwd: dir, encoding: 'utf8', stdio: 'pipe', timeout: 420000, killSignal: 'SIGKILL' }
  if (process.env.DECK_WEBVIEW_DOCKERFILE) {
    report.error = '构建隔离环境失败，检查 Docker 和系统依赖下载。'
    execFileSync('docker', ['build', '-t', 'deck-webview', '-'], {
      ...options, input: process.env.DECK_WEBVIEW_DOCKERFILE, timeout: 150000, stdio: ['pipe', 'inherit', 'inherit'],
    })
    report.error = '容器内浏览器矩阵未完成，检查容器和超时。'
    return execFileSync('docker', [
      'run', '--rm', '--init', '--network=none', '--read-only', '--cap-drop=ALL', '--security-opt=no-new-privileges',
      '--user', process.getuid() + ':' + process.getgid(), '--tmpfs', '/tmp:rw,exec,nosuid,size=1g,mode=1777',
      '--env', 'HOME=/tmp',
      '-v', dir + ':/check:ro', '-w', '/check', 'deck-webview', 'node', 'probe.mjs',
    ], options)
  }
  const { PATH, LD_LIBRARY_PATH, FONTCONFIG_FILE } = process.env
  return execFileSync(process.execPath, ['probe.mjs'], {
    ...options, env: { PATH, LD_LIBRARY_PATH, FONTCONFIG_FILE, HOME: dir, TMPDIR: dir },
  })
}

// Ignore unrelated main commits. A channel can retain the same version while
// its freshly resolved graph or Deck's document-start scripts have changed.
export function fingerprint(source, lock) {
  const inputs = [
    ...driverFiles.concat('check.mjs', 'seed.mjs', '../upstreams.py', '../verify.sh').map(file => join(import.meta.dirname, file)),
    ...assets.map(file => join(shell, file)),
    join(root, '.github/workflows/webview.yml'),
  ]
  return sha([source, lock, process.version, ...inputs.map(file => sha(read(file)))].join('\n'))
}

export function verdict(rows, majors) {
  if (!majors.length || rows.length !== majors.length || rows.some((row, i) =>
    row.blocked || row.version.split('.')[0] !== majors[i])) return 'BLOCKED'
  return rows.every(row => !row.errors.length && Object.keys(stages).every(k => row.steps[k] === 'PASS')) ? 'PASS' : 'FAIL'
}

function check(dir, report) {
  const runtime = join(dir, 'runtime')
  mkdirSync(runtime)
  report.error = '请使用 Linux x64 和 Node 26。'
  if (process.platform !== 'linux' || process.arch !== 'x64' || !process.version.startsWith('v26.')) return
  report.error = '无法解析 DSH 通道、精确版本或安装锁，检查 npm 元数据与 SHA-512。'
  Object.assign(report, prepare(runtime, report.source))
  const stamp = join(output, 'verified')
  const watch = process.env.DECK_WEBVIEW_WATCH === '1'
  report.inputs = fingerprint(report.source, report.lock)
  if (watch && existsSync(stamp) && read(stamp) === report.inputs) {
    report.status = 'UNCHANGED'
    delete report.error
    return
  }
  for (const file of driverFiles) copyFileSync(join(import.meta.dirname, file), join(dir, file))
  copyFileSync(join(import.meta.dirname, 'seed.mjs'), join(runtime, 'seed.mjs'))
  for (const file of assets) copyFileSync(join(shell, file), join(dir, file))
  report.error = '安装固定的 Chromium 工具失败，检查 npm 缓存、网络和锁完整性。'
  npm(dir, 'ci')
  report.error = '安装 DSH 失败，检查依赖锁、可选依赖和 npm 网络。'
  npm(runtime, 'ci', '--include=optional')
  const { dependencies } = JSON.parse(read(join(dir, 'package.json')))
  const majors = Object.keys(dependencies).filter(k => /^chrome\d+$/.test(k)).map(k => k.slice(6))
  report.error = '无法完成浏览器矩阵，检查运行环境、容器和超时。'
  report.rows = JSON.parse(run(dir, report))
  report.status = verdict(report.rows, majors)
  const control = report.rows.at(-1)
  for (const row of report.rows) row.hints = suggestions(row, control)
  if (report.status !== 'BLOCKED') delete report.error
  if (watch && report.status === 'PASS') writeFileSync(stamp, report.inputs)
}

if (import.meta.main) {
  const source = process.argv[2]
  if (!['locked', 'latest', 'alpha'].includes(source) && !version.test(source)) {
    console.error('Expected locked, latest, alpha or an exact DSH version')
    process.exit(2)
  }
  mkdirSync(output, { recursive: true })
  const report = { source, status: 'BLOCKED', rows: [] }
  const dir = mkdtempSync(join(tmpdir(), 'deck-check-'))
  try {
    check(dir, report)
  } catch (error) {
    // npm, the CLI and browser diagnostics can contain bootstrap credentials.
    const npmCode = error.stderr?.toString().match(/^npm error code (ENOTCACHED|EINTEGRITY|E404|ETARGET|EUSAGE|EAI_AGAIN|EIDLETIMEOUT|ECONNRESET)$/m)
    if (npmCode) report.error += ' ' + npmCode[1]
    else if (['ENOENT', 'ETIMEDOUT', 'ENOSPC'].includes(error.code)) report.error += ' ' + error.code
    report.status = 'BLOCKED'
  } finally {
    rmSync(dir, { recursive: true, force: true })
  }
  const summary = markdown(report)
  writeFileSync(join(output, 'report.json'), JSON.stringify(report, null, 2) + '\n')
  writeFileSync(join(output, 'report.md'), summary)
  console.log(summary)
  process.exitCode = { PASS: 0, UNCHANGED: 0, FAIL: 1, BLOCKED: 2 }[report.status]
}
