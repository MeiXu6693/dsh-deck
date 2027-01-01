// The only inputs are a disposable npm installation, the two real APK scripts
// and synthetic content. Never print the bootstrap URL, CLI output or page text.
import { spawn } from 'node:child_process'
import { once } from 'node:events'
import { createReadStream, createWriteStream, existsSync, readFileSync } from 'node:fs'
import { mkdir, mkdtemp, rm, writeFile } from 'node:fs/promises'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { pipeline } from 'node:stream/promises'
import { setTimeout as pause } from 'node:timers/promises'
import { createBrotliDecompress } from 'node:zlib'
import { fault, methods } from './diagnose.mjs'

// Mirror the host's loopback setting. A networkless CI container reports
// navigator.onLine=false even though its authenticated localhost is reachable.
export const loopback = `- id: connection
  config:
    recovery:
      followBrowserNetwork: false
`

// Keep automatic sign-in from stealing a tap during session restoration.
// This public DSH setting also makes opening Models load its own provider list.
const profile = loopback + `- id: ui-settings-models
  config:
    credentialOnboarding: false
`

export async function withHost(runtime, run) {
  const root = await mkdtemp(join(tmpdir(), 'deck-webview-'))
  const work = join(root, 'work')
  const home = join(root, 'home')
  const patch = join(root, 'fixture.yml')
  let child
  try {
    await mkdir(work)
    await mkdir(home)
    await writeFile(join(work, 'sample.md'), '# Deck preview\n\nLocal fixture content.\n')
    await writeFile(patch, profile + '- insert:\n    - id: deck-webview-fixture\n      name: ' +
      JSON.stringify(join(runtime, 'seed.mjs')) + '\n')
    child = spawn(process.execPath, [
      join(runtime, 'node_modules/@deepseek-ai/dsh/lib/bin.js'),
      '--profile', 'web', '--patch', patch, '--host', '127.0.0.1', '--port', '0', '--no-open',
    ], {
      cwd: work, stdio: ['ignore', 'pipe', 'pipe'],
      env: {
        PATH: process.env.PATH, HOME: root, DSH_HOME: home, TMPDIR: root, NO_COLOR: '1',
        DSH_TELEMETRY_DISABLED: '1', NPM_CONFIG_OFFLINE: 'true', NODE_USE_ENV_PROXY: '1',
        HTTP_PROXY: 'http://127.0.0.1:1', HTTPS_PROXY: 'http://127.0.0.1:1', NO_PROXY: '127.0.0.1,localhost',
      },
    })
    await once(child, 'spawn')
    let output = ''
    for (const stream of [child.stdout, child.stderr]) {
      stream.on('data', bytes => { output = (output + bytes).slice(-32768) })
    }
    const end = Date.now() + 30000
    while (child.exitCode === null && !child.signalCode && Date.now() < end) {
      const url = output.match(/http:\/\/127\.0\.0\.1:\d+\/\?token=[\w-]{43}(?![\w-])/)?.[0]
      if (url && existsSync(join(home, 'seeded'))) return await run(url)
      await pause(100)
    }
    throw new Error('DSH did not start or seed the Web profile')
  } finally {
    if (child?.pid && child.exitCode === null && !child.signalCode) {
      const exited = once(child, 'exit')
      child.kill()
      const timer = setTimeout(() => child.kill('SIGKILL'), 4000)
      await exited
      clearTimeout(timer)
    }
    await rm(root, { recursive: true, force: true })
  }
}

// This runs in the document before Deck and DSH. Keep references in the page,
// return only known feature names, booleans and numbers to the reporter.
function beforeBoot(methods) {
  const read = path => path.split('.').reduce((value, key) => value?.[key], window)
  const originals = methods.map(read)
  const getters = () => ['hostname', 'pathname'].map(k => Object.getOwnPropertyDescriptor(URL.prototype, k).get)
  const originalURL = URL
  const originalGetters = getters()
  const resource = () => {
    const file = new URL('dsh-resource://file/a%2Fb?q=1#L1')
    return file.hostname === 'file' && file.pathname === '/a%2Fb' && file.search === '?q=1' && file.hash === '#L1'
  }
  const nativeURL = resource()
  const css = {
    menu: CSS.supports('top', 'anchor(top)'),
    picker: CSS.supports('position-area', 'top span-left'),
    menuHeight: CSS.supports('height', '100dvh'),
    settings: matchMedia('(width >= 0px)').matches,
    modelGrid: CSS.supports('grid-template-columns', 'subgrid'),
    modelRow: CSS.supports('container-type', 'inline-size'),
  }
  function snapshot() {
    const active = document.documentElement.dataset.deckLayout?.split(' ') || []
    const replaced = methods.filter((key, i) => originals[i] !== undefined && originals[i] !== read(key))
    if (URL !== originalURL || nativeURL && getters().some((getter, i) => getter !== originalGetters[i])) {
      replaced.push('URL')
    }
    return {
      online: navigator.onLine, nativeURL, resource: resource(), replaced,
      supplied: methods.filter((key, i) => originals[i] === undefined && typeof read(key) === 'function'),
      missing: methods.filter(key => read(key) === undefined),
      fallback: Object.keys(css).filter(key => active.includes(key)),
      unexpected: Object.keys(css).filter(key => css[key] && active.includes(key)),
    }
  }
  Object.defineProperty(window, 'deckProbe', { value: snapshot })
}

const endpoints = ['session/list', 'llm/listProviders', 'deviceHub/list', 'remoteConnection/pairingRequests',
  'workspaceFiles/read', 'workspaceFiles/stat']

function observe(page, origin, row) {
  const sockets = row.sockets = []
  const api = row.api = {}
  const record = (name, message) => {
    const code = fault(name, message)
    if (code && !row.errors.includes(code)) row.errors.push(code)
  }
  page.on('pageerror', e => record(e.name, e.message))
  page.on('console', e => { if (['error', 'warning'].includes(e.type())) record(null, e.text()) })
  page.on('websocket', socket => {
    const url = new URL(socket.url())
    if (url.origin !== origin.replace('http:', 'ws:') || url.pathname !== '/api/remote.mux') return
    const counts = { sent: 0, received: 0, failed: false }
    sockets.push(counts)
    socket.on('framesent', () => counts.sent++)
    socket.on('framereceived', () => counts.received++)
    socket.on('socketerror', () => { counts.failed = true })
  })
  page.on('response', response => {
    const { origin: from, pathname } = new URL(response.url())
    if (from !== origin) return
    const endpoint = endpoints.find(name => pathname === '/api/' + name)
    if (endpoint) api[endpoint] = response.status()
  })
}

async function placement(trigger, popup, picker) {
  // Two stable animation frames, bounded by the page timeout. Don't wait for
  // unrelated infinite animations in a future build.
  await (await popup.elementHandle()).waitForElementState('stable')
  const a = await trigger.boundingBox()
  const b = await popup.boundingBox()
  const gap = a.y - b.y - b.height
  const dx = picker ? b.x + b.width - a.x - a.width : b.x - Math.max(12, a.x)
  return {
    gap: Math.round(gap), dx: Math.round(dx),
    inView: b.width > 0 && b.height > 0 && b.x >= 0 && b.y >= 0 && b.x + b.width <= 385 && b.y + b.height <= 854,
    fallback: await popup.evaluate(el => el.hasAttribute('data-deck-menu')),
  }
}

export function placed(box, picker, features) {
  return box.inView && Math.abs(box.gap - (picker ? 8 : 4)) <= 2 && Math.abs(box.dx) <= 2 &&
    box.fallback === features.fallback.includes(picker ? 'picker' : 'menu')
}

export function connected(row, index) {
  const socket = row.sockets[index]
  return row.api['session/list'] === 200 && row.sockets.length === index + 1 &&
    socket?.sent > 0 && socket.received > 0 && !socket.failed
}

async function exercise(page, url, assets, row) {
  const origin = new URL(url).origin
  const button = name => page.getByRole('button', { name, exact: true })
  const steps = row.steps
  async function check(stage, action) {
    try {
      steps[stage] = await action() ? 'PASS' : 'FAIL'
    } catch {
      steps[stage] = 'FAIL'
    }
    return steps[stage] === 'PASS'
  }
  observe(page, origin, row)
  await page.context().route('**/*', route => {
    if (new URL(route.request().url()).origin === origin) return route.continue()
    row.externalRequests++
    return route.abort()
  })
  await page.addInitScript({ content:
    '(' + beforeBoot + ')(' + JSON.stringify(methods) + ');\n' + assets.compat + '(' + JSON.stringify(origin + '/') + ');',
  })
  // Older profiles may show either welcome dialog after the shell or on reload.
  for (const [name, action] of [['预览版说明', '继续'], ['开始使用', '关闭']]) {
    const dialog = page.getByRole('dialog', { name })
    await page.addLocatorHandler(dialog, () => dialog.getByRole('button', { name: action, exact: true }).first().tap())
  }
  async function open(address, index) {
    row.waitingFor = '页面启动'
    await page.goto(address, { waitUntil: 'load', timeout: 20000 })
    await page.locator('[data-shell-overlay]').first().waitFor({ state: 'attached', timeout: 20000 })
    if (!await page.evaluate(assets.area + '(90,0,45,0)')) throw new Error('insets')
    // The drawer button appears while DSH is still restoring the initial
    // session. Wait for real traffic before tapping, including on reload.
    row.waitingFor = '会话列表和双向帧'
    const end = Date.now() + 15000
    while (!connected(row, index) && row.sockets.length <= index + 1 && Date.now() < end) await pause(50)
    if (!connected(row, index)) throw new Error('stream')
    row.waitingFor = '初始会话与输入框'
    await page.locator('[role=treeitem][aria-selected="true"]').first().waitFor({ state: 'attached' })
    await page.locator('[data-composer-input]').first().waitFor({ state: 'attached' })
    row.waitingFor = '侧边栏可操作'
    await button('打开侧边栏').tap()
    // A visible control may still be inert behind a modal or moving drawer.
    await button('账号菜单').tap({ trial: true })
    delete row.waitingFor
  }
  const started = await check('connection', async () => {
    await open(url, 0)
    return !await page.getByText('重新连接中', { exact: true }).first().isVisible()
  })
  row.features = await page.evaluate(() => window.deckProbe?.()).catch(() => null)
  if (!started) return

  await check('menu', async () => {
    const more = button('账号菜单')
    await more.tap()
    row.menu = await placement(more, page.locator('[data-anchor-side][role=menu]'), false)
    return placed(row.menu, false, row.features)
  })
  const panel = page.locator('[data-shortcut-modal="settings"]')
  await check('models', async () => {
    await page.getByRole('menuitem', { name: /设置/ }).tap()
    await panel.getByRole('button', { name: '模型', exact: true }).tap()
    await button('添加模型提供商').waitFor()
    await button('模型选项 1').tap()
    const field = panel.locator('input[aria-label^="模型 ID"]').first()
    await field.waitFor()
    row.fieldWidth = Math.round((await field.boundingBox()).width)
    return row.api['llm/listProviders'] === 200 && row.fieldWidth >= 160 &&
      await field.evaluate(el => !!el.value) &&
      await panel.evaluate(el => el.lastElementChild.scrollWidth <= el.lastElementChild.clientWidth + 1)
  })
  if (await panel.isVisible()) {
    await check('devices', async () => {
      await Promise.all([
        page.waitForResponse(r => new URL(r.url()).pathname === '/api/remoteConnection/pairingRequests'),
        panel.getByRole('button', { name: '远程连接', exact: true }).tap(),
        panel.locator('ul[aria-label="设备列表"] li').first().waitFor(),
      ])
      return row.api['deviceHub/list'] === 200 && row.api['remoteConnection/pairingRequests'] === 200
    })
  }
  if (!connected(row, 0)) steps.connection = 'FAIL'
  const reload = row.sockets.length
  const opened = await check('history', async () => {
    delete row.api['session/list']
    await open(origin + '/', reload)
    row.waitingFor = '选中历史会话'
    await page.locator('[role=treeitem][aria-selected]').filter({ hasText: 'Deck fixture' }).tap()
    await page.locator('[role=treeitem][aria-selected=true]').filter({ hasText: 'Deck fixture' })
      .waitFor({ state: 'attached' })
    row.waitingFor = '历史问答与预览链接'
    for (const text of ['Fixture question', 'Fixture answer', 'Preview fixture']) {
      await page.getByText(text, { exact: true }).first().waitFor()
    }
    delete row.waitingFor
    return connected(row, reload)
  })
  if (!opened) return
  await check('picker', async () => {
    const trigger = page.locator('button[style*="--dsh-model-anchor"]')
    await trigger.tap()
    const popup = page.locator('[data-model-menu]')
    row.picker = await placement(trigger, popup, true)
    await page.keyboard.press('Escape')
    await popup.waitFor({ state: 'hidden' })
    return placed(row.picker, true, row.features)
  })
  await check('preview', async () => {
    await button('Preview fixture').tap()
    await page.getByText('Local fixture content.', { exact: true }).first().waitFor()
    return row.api['workspaceFiles/read'] === 200 && row.features.resource
  })
  if (!connected(row, reload)) steps.history = 'FAIL'
}

export async function probe(chromium, executablePath, major, runtime, assets) {
  const row = { version: major, steps: {}, errors: [], externalRequests: 0 }
  let browser
  try {
    row.blocked = 'Chromium'
    browser = await chromium.launch({
      executablePath, headless: true, timeout: 15000,
      args: ['--disable-gpu', '--host-resolver-rules=MAP * ~NOTFOUND, EXCLUDE 127.0.0.1'],
      env: { PATH: process.env.PATH, HOME: tmpdir(), LD_LIBRARY_PATH: process.env.LD_LIBRARY_PATH,
        FONTCONFIG_FILE: process.env.FONTCONFIG_FILE },
    })
    const version = browser.version()
    if (version.split('.')[0] !== major) return row
    row.version = version
    const page = await browser.newPage({
      viewport: { width: 384, height: 853 }, deviceScaleFactor: 2.8125, locale: 'zh-CN',
      hasTouch: true, isMobile: true, reducedMotion: 'reduce', serviceWorkers: 'block',
    })
    page.setDefaultTimeout(8000)
    row.blocked = 'DSH'
    await withHost(runtime, async url => {
      row.blocked = 'Playwright'
      await exercise(page, url, assets, row)
      const f = row.features
      if (f) row.steps.native = f.replaced.length || f.unexpected.length ? 'FAIL' : 'PASS'
      row.frames = row.sockets.map(s => s.sent + '/' + s.received).join(', ')
      delete row.blocked
      await page.close()
    })
  } catch {
    row.blocked ??= 'cleanup'
  } finally {
    await browser?.close()
  }
  return row
}

if (import.meta.main) {
  const { chromium } = await import('playwright-core')
  const { dependencies } = JSON.parse(readFileSync('package.json', 'utf8'))
  const assets = { compat: readFileSync('dsh-compat.js', 'utf8'), area: readFileSync('safe-area.js', 'utf8') }
  const results = []
  for (const name of Object.keys(dependencies).filter(k => /^chrome\d+$/.test(k))) {
    // Read only the pinned binary. Package launchers share a /tmp executable
    // across versions. A private directory and browser.version() prevent reuse.
    const dir = await mkdtemp(join(tmpdir(), 'deck-browser-'))
    try {
      const binary = join(dir, 'chromium')
      await pipeline(createReadStream(join('node_modules', name, 'bin/chromium.br')),
        createBrotliDecompress(), createWriteStream(binary, { mode: 0o700 }))
      results.push(await probe(chromium, binary, name.slice(6), join(process.cwd(), 'runtime'), assets))
    } finally {
      await rm(dir, { recursive: true, force: true })
    }
  }
  console.log(JSON.stringify(results))
}
