'use strict'
// Synchronous Web preload. Nothing is written to the DSH runtime or profile.
const fs = require('node:fs')
const path = require('node:path')
const { createHash } = require('node:crypto')
const { createRequire, registerHooks, enableCompileCache, flushCompileCache, constants } = require('node:module')
const { pathToFileURL } = require('node:url')
const { isMainThread } = require('node:worker_threads')

const bridge = 'dsh-deck-bridge'
const provider = 'dsh-cua-android'
const touch = 'dsh-deck-touch'
const target = '@deepseek-ai/dsh-cua'
const sha = bytes => createHash('sha256').update(bytes).digest('hex')
const url = file => pathToFileURL(file).href
const inside = (root, file) => file.startsWith(root + path.sep)
function requireThat(condition, reason) {
  if (!condition) throw Error(reason)
}
function regular(dir, relative) {
  const file = path.join(dir, relative)
  requireThat(fs.realpathSync(file) === file && fs.lstatSync(file).isFile(), 'unsafe path')
  return file
}
const json = (dir, relative = 'package.json') => JSON.parse(fs.readFileSync(regular(dir, relative), 'utf8'))

function hasBundleMembers(bundle) {
  const children = bundle.bundleDependencies
  return Array.isArray(children) && children.length === 2 && children.includes(provider) && children.includes(touch) &&
    Object.keys(bundle.dependencies ?? {}).length === 2 && children.every(name => bundle.dependencies[name])
}

function declaration(profile, runtime, candidate) {
  const pkg = json(profile)
  const bundles = pkg.dsh?.profile?.bundles
  if (!Array.isArray(bundles) || !bundles.includes(bridge)) return
  const yaml = createRequire(path.join(runtime, 'package.json'))('yaml')
  const overrides = path.join(profile, 'cordis.patch.yml')
  const rules = fs.existsSync(overrides) ? yaml.parse(fs.readFileSync(regular(profile, 'cordis.patch.yml'), 'utf8')) : []
  requireThat(Array.isArray(rules ?? []), 'invalid profile overrides')
  for (const row of rules ?? []) {
    if ([bridge, provider].includes(row.id) &&
      (row.disabled || row.remove || row.name && row.name !== row.id || row.config?.enabled === false)) return
  }
  const modules = fs.realpathSync(path.join(profile, 'node_modules'))
  const dir = fs.realpathSync(path.join(modules, bridge))
  const child = path.join(dir, 'node_modules', provider)
  // Trust only Deck's verified registry seed or an exact registry installation
  // selected by DSH. Never follow aliases, linked workspaces or arbitrary paths.
  requireThat(modules === path.join(profile, 'node_modules') &&
    (dir === path.join(modules, bridge) || inside(path.join(modules, '.pnpm'), dir) &&
      dir.endsWith('/node_modules/' + bridge)), 'non-registry path')
  const bundle = json(dir)
  const spec = pkg.dependencies?.[bridge]
  const seeded = spec === 'latest' || (spec === 'dev' && /^\d+\.\d+\.\d+-dev\.\d+$/.test(bundle.version))
  requireThat(bundle.name === bridge && /^\d+\.\d+\.\d+(?:-[\w.-]+)?$/.test(bundle.version) &&
    (seeded || spec === bundle.version) &&
    hasBundleMembers(bundle) && bundle.dsh?.bundle?.patch === './cordis.patch.yml',
    'untrusted bundle')
  const android = json(child)
  requireThat(android.name === provider && android.version && bundle.dependencies?.[provider] === android.version,
    'unexpected provider')
  const patchText = fs.readFileSync(regular(dir, 'cordis.patch.yml'), 'utf8')
  const patch = yaml.parse(patchText)
  // The signed APK can change before the installed bundle. Only the reviewed
  // flat patch shipped through 0.6.16 may resolve the provider at the root.
  const flat = /^0\.6\.(?:\d|1[0-6])(?:-dev\.\d+)?$/.test(bundle.version) &&
    sha(patchText) === 'bd192f08c59bfa9e905170cf63c40405c67b8c4d7b173dcdf495b64925670836'
  requireThat(Array.isArray(patch) && (flat || patch.length === 3), 'invalid bundle layout')
  for (const id of [bridge, provider]) {
    const group = id === provider && !flat ? patch.find(layer => layer?.id === 'cua-runtime') : patch[0]
    const rows = group?.insert?.filter(row => row.id === id && row.name === id)
    requireThat(rows?.length === 1 && !rows[0].disabled, 'disabled bundle member')
  }
  // A registry spec alone is not provenance. The initial seed comes from
  // the integrity-checked runtime. DSH saves subsequent updates with pnpm.
  const declarationPath = 'lib/deck-compat.json'
  if (candidate) {
    requireThat(bundle.version === candidate.from, 'selection changed')
  } else if (seeded) {
    const seed = path.join(runtime, 'node_modules', '.deck-profile-seed-' + bridge)
    const original = path.join(seed, 'node_modules', provider)
    if (!fs.existsSync(path.join(child, declarationPath))) throw Error('unsupported manifest')
    requireThat(fs.existsSync(path.join(original, declarationPath)) && json(seed).version === bundle.version &&
      fs.readFileSync(regular(original, declarationPath)).equals(fs.readFileSync(regular(child, declarationPath))),
      'unverified seed')
  } else {
    const lock = yaml.parse(fs.readFileSync(regular(profile, 'pnpm-lock.yaml'), 'utf8'))
    const dependency = lock.importers?.['.']?.dependencies?.[bridge]
    const resolution = lock.packages?.[bridge + '@' + bundle.version]?.resolution
    requireThat(dependency?.specifier === spec && dependency.version?.split('(')[0] === bundle.version &&
      /^sha512-[A-Za-z0-9+/]+=*$/.test(resolution?.integrity) && !resolution.tarball && !resolution.directory,
      'unverified registry installation')
  }
  if (candidate) return { ...candidate, child, installed: bundle.version }
  requireThat(fs.existsSync(path.join(child, declarationPath)), 'unsupported manifest')
  const manifest = json(child, declarationPath)
  requireThat(manifest.schema === 1 && manifest.target === target, 'unsupported manifest')
  return { manifest, child, bundle, android }
}

function build(dir, key, rule, edits) {
  const file = regular(dir, 'lib/' + key + '.js')
  const bytes = fs.readFileSync(file)
  requireThat(sha(bytes) === rule.before, 'unexpected original ' + key)
  let text = bytes.toString('utf8')
  for (const [from, to] of edits) {
    requireThat(typeof from === 'string' && from && typeof to === 'string' &&
      text.split(from).length === 2, 'non-unique edit ' + key)
    text = text.replace(from, () => to)
  }
  requireThat(sha(text) === rule.after, 'invalid result ' + key)
  return { file, text }
}

// DSH client-modules reads bytes via fs, including an async read on refresh.
// Scope the in-memory view to that reader alone. The revision incorporates
// the patched bytes. No global fs methods or package exports are changed.
function install(hosts, clients, readers) {
  const self = JSON.stringify(url(__filename))
  const facade = {
    'node:fs': 'export * from "node:fs"; import fs from "node:fs"; import view from ' + self +
      '; export const readFileSync=(p,...a)=>view.bytes(p,...a) ?? fs.readFileSync(p,...a);' +
      'export const statSync=(p,...a)=>view.stat(p,fs.statSync(p,...a));',
    'node:fs/promises': 'export * from "node:fs/promises"; import fs from "node:fs/promises"; import view from ' + self +
      '; export const readFile=async(p,...a)=>view.bytes(p,...a) ?? fs.readFile(p,...a);',
  }
  exports.bytes = (file, options) => {
    const client = clients.get(file)
    if (!client) return
    const encoding = typeof options === 'string' ? options : options?.encoding
    return encoding ? client.bytes.toString(encoding) : Buffer.from(client.bytes)
  }
  exports.stat = (file, stat) => {
    const client = clients.get(file)
    if (client) Object.assign(stat, { size: client.bytes.length, mtimeMs: client.revision })
    return stat
  }
  registerHooks({
    resolve(specifier, context, next) {
      if (readers.has(context.parentURL?.split('?')[0]) && Object.hasOwn(facade, specifier)) {
        return { shortCircuit: true, url: 'deck-cua:' + specifier }
      }
      return next(specifier, context)
    },
    load(href, context, next) {
      const source = hosts.get(href.split('?')[0]) ?? (href.startsWith('deck-cua:') ? facade[href.slice(9)] : undefined)
      return source === undefined ? next(href, context) : { format: 'module', shortCircuit: true, source }
    },
  })
}

// The CLI, editor and Web host must resolve the same module-local registries.
// Ordinary transitive packages may have independent versions.
function sharedServices(runtime, roots) {
  for (const suffix of ['app-boot', 'typert-registry']) {
    const name = '@deepseek-ai/dsh-' + suffix
    const instances = new Set()
    for (const root of roots) {
      const lookup = createRequire(path.join(root, 'package.json')).resolve.paths(name)
      const parent = lookup.find(dir => fs.existsSync(path.join(dir, name, 'package.json')))
      if (!parent) continue
      const dir = fs.realpathSync(path.join(parent, name))
      requireThat(inside(runtime, dir) && json(dir).name === name, 'split service')
      instances.add(dir)
    }
    requireThat(instances.size === 1, 'split service')
  }
}

// Only an explicit, unambiguous opt-in can extend a reviewed baseline.
// A range makes the release eligible for inspection, never for activation by itself.
function equivalentBaseline(support, version, load) {
  const matches = Object.keys(support).filter(key => {
    const range = support[key]?.equivalent?.range
    return typeof range === 'string' && load('semver').satisfies(version, range, { includePrerelease: true })
  })
  requireThat(matches.length === 1, 'unsupported manifest')
  return matches[0]
}

function verifyFiles(files, roots, runtime, profile) {
  for (const key of ['dsh-cua/lib/index.js', 'dsh-cua/lib/client.js', 'dsh-client-modules/lib/index.js',
    'dsh-computer-use/lib/index.js', 'dsh-plugin-manager/lib/index.js']) {
    requireThat(typeof files?.[key] === 'string', 'unsupported manifest')
  }
  for (const [key, expected] of Object.entries(files)) {
    requireThat(/^dsh-[a-z0-9-]+\/lib\/[a-z0-9-]+\.js$/.test(key) && /^[a-f0-9]{64}$/.test(expected),
      'unsupported manifest')
    const [name, , file] = key.split('/')
    const found = new Set()
    for (const root of roots) {
      const pkg = path.join(root, 'node_modules/@deepseek-ai', name)
      if (!fs.existsSync(pkg)) continue
      const dir = fs.realpathSync(pkg)
      if (found.has(dir)) continue
      requireThat((inside(runtime, dir) || inside(profile, dir)) && json(dir).name === '@deepseek-ai/' + name,
        'invalid package path')
      requireThat(fs.existsSync(path.join(dir, 'lib', file)) &&
        sha(fs.readFileSync(regular(dir, 'lib/' + file))) === expected, 'contract changed')
      found.add(dir)
    }
    requireThat(found.size > 0, 'contract changed')
  }
}

function inspect(runtime, request, activate) {
  const dsh = path.join(runtime, 'node_modules/@deepseek-ai/dsh')
  const cli = json(dsh)
  if (request.integrity) {
    const locked = json(runtime, 'package-lock.json').packages['node_modules/@deepseek-ai/dsh']
    requireThat(locked?.integrity === request.integrity, 'artifact changed')
  }
  const version = request.version || cli.version
  requireThat(cli.name === '@deepseek-ai/dsh' && (request.preview || cli.version === version), 'selection changed')
  const profile = path.join(process.env.DSH_HOME, 'profiles/web')
  const exists = fs.existsSync(profile)
  requireThat(exists ? fs.realpathSync(profile) === profile : request.staged, 'unsafe path')
  const load = createRequire(path.join(runtime, 'package.json'))
  const engine = pkg => {
    if (pkg.engines?.node) requireThat(load('semver').satisfies(process.version, pkg.engines.node), 'unsupported node')
  }
  engine(cli)
  const services = [runtime, dsh, profile]
  for (const root of [runtime, dsh]) {
    for (const name of ['base', 'web-app', 'config-editor', 'settings']) {
      const dir = path.join(root, 'node_modules/@deepseek-ai/dsh-' + name)
      if (!fs.existsSync(dir)) continue
      services.push(dir, path.join(dir, 'node_modules/@deepseek-ai/dsh-config-editor'))
    }
  }
  const registered = fs.existsSync(path.join(profile, 'package.json'))
  let selected = registered && declaration(profile, runtime, request.candidate)
  if (request.staged && !selected && !fs.existsSync(path.join(profile, '.deck-default-plugins', bridge)) &&
      (!registered || !json(profile).dependencies?.[bridge])) {
    // First install. Inspect the verified default without writing the user's profile.
    const seed = path.join(runtime, 'node_modules', '.deck-profile-seed-' + bridge)
    const child = path.join(seed, 'node_modules', provider)
    requireThat(fs.existsSync(path.join(child, 'lib/deck-compat.json')), 'unsupported manifest')
    const bundle = json(seed)
    requireThat(hasBundleMembers(bundle), 'untrusted bundle')
    selected = { child, bundle, android: json(child), manifest: json(child, 'lib/deck-compat.json') }
  }
  if (!selected) {
    sharedServices(runtime, services)
    requireThat(!request.candidate, 'selection changed')
    return false
  }
  const { child, manifest, bundle, android } = selected
  sharedServices(runtime, [...services, child, path.dirname(path.dirname(child))])
  engine(bundle)
  engine(android)
  const support = manifest?.runtime?.dsh
  requireThat(manifest?.schema === 1 && manifest.target === target && support, 'unsupported manifest')
  const exact = Object.hasOwn(support, version)
  const baseline = exact ? version : equivalentBaseline(support, version, load)
  const rule = support[baseline]
  const capabilities = new Set(['phoneBridge', 'clientAssets'])
  const requires = rule?.requires
  requireThat(Array.isArray(requires), 'unsupported manifest')
  for (const key of requires) {
    if (!capabilities.has(key)) {
      const failure = Error('missing capability')
      if (typeof key === 'string' && /^[a-zA-Z][a-zA-Z0-9]{0,47}$/.test(key)) failure.capability = key
      throw failure
    }
  }
  if (request.preview && version !== cli.version) return exact ? true : 'verify'
  const web = '@deepseek-ai/dsh-web-app'
  const roots = [runtime, dsh, child, path.dirname(path.dirname(child)), profile,
    path.join(runtime, 'node_modules', web), path.join(dsh, 'node_modules', web)]
  if (!exact) verifyFiles(rule.equivalent.files, roots, runtime, profile)
  const dirs = new Set()
  const readers = new Set()
  for (const root of roots) {
    const modules = path.join(root, 'node_modules')
    for (const name of [target, '@deepseek-ai/dsh-client-modules']) {
      const candidate = path.join(modules, name)
      if (!fs.existsSync(candidate)) continue
      const dir = fs.realpathSync(candidate)
      requireThat((inside(runtime, dir) || inside(profile, dir)) && json(dir).name === name, 'invalid package path')
      if (name === target) dirs.add(dir)
      else readers.add(url(regular(dir, 'lib/index.js')))
    }
  }
  requireThat(dirs.size, 'missing CUA')
  const hosts = new Map()
  const clients = new Map()
  for (const dir of dirs) {
    const pkg = json(dir)
    const moduleVersion = !exact && pkg.version === version ? baseline : pkg.version
    requireThat(typeof moduleVersion === 'string' && Object.hasOwn(manifest.versions, moduleVersion), 'unsupported CUA version')
    const id = manifest.versions[moduleVersion]
    if (id === null) continue
    requireThat(typeof id === 'string' && Object.hasOwn(manifest.patches, id), 'unknown patch')
    requireThat(pkg.exports?.['.']?.default === './lib/index.js' &&
      pkg.exports?.['./client']?.default === './lib/client.js', 'unsupported CUA exports')
    const plan = manifest.patches[id]
    const template = plan.editsFrom === undefined ? plan : manifest.patches[plan.editsFrom]
    requireThat(Array.isArray(template?.index?.edits) && Array.isArray(template?.client?.edits), 'unknown patch')
    const host = build(dir, 'index', plan.index, template.index.edits)
    const client = build(dir, 'client', plan.client, template.client.edits)
    hosts.set(url(host.file), host.text)
    clients.set(client.file, { bytes: Buffer.from(client.text), revision: parseInt(plan.client.after.slice(0, 12), 16) })
  }
  if (hosts.size) {
    requireThat(readers.size, 'missing client resource reader')
    for (const reader of readers) {
      const code = fs.readFileSync(new URL(reader), 'utf8')
      requireThat(['node:fs', 'node:fs/promises', 'readFileSync(clientPath)', 'readFile(clientPath)',
        'statSync(clientPath)'].every(token => code.includes(token)), 'unsupported resource reader')
    }
    if (activate) install(hosts, clients, readers)
  }
  return true
}

// Read registry data only. Do not extract paths or import candidate code.
function readCandidate(runtime, request) {
  const load = createRequire(path.join(runtime, 'package.json'))
  const prefix = 'package/node_modules/' + provider + '/'
  const files = new Map()
  const wanted = ['package/package.json', prefix + 'package.json', prefix + 'lib/deck-compat.json',
    'package/node_modules/' + touch + '/package.json']
  const bytes = fs.readFileSync(request.archive)
  requireThat(createHash('sha512').update(bytes).digest('base64') === request.digest, 'artifact changed')
  const tar = load('tar')
  const parser = tar.t({ sync: true, strict: true, onReadEntry(entry) {
    if (!wanted.includes(entry.path)) return entry.resume()
    requireThat(entry.type === 'File' && entry.size < 256 * 1024 && !files.has(entry.path), 'invalid archive')
    const chunks = []
    files.set(entry.path, chunks)
    entry.on('data', data => chunks.push(data))
    entry.resume()
  } })
  parser.end(require('node:zlib').gunzipSync(bytes, { maxOutputLength: 16 * 1024 * 1024 }))
  const [bundle, android, manifest, touchPackage] = wanted.map(key =>
    files.has(key) ? JSON.parse(Buffer.concat(files.get(key)).toString('utf8')) : null)
  requireThat(bundle?.name === bridge && bundle.version === request.target &&
    hasBundleMembers(bundle) && bundle.dsh?.bundle?.patch === './cordis.patch.yml', 'invalid archive')
  for (const [name, pkg] of [[provider, android], [touch, touchPackage]]) {
    requireThat(pkg?.name === name && pkg.version && bundle.dependencies[name] === pkg.version, 'invalid archive')
  }
  return { from: request.from, bundle, android, manifest }
}

if (process.argv[1] === 'deck-check-runtime' && process.execArgv[0] === '-e') {
  const request = JSON.parse(process.argv[2])
  const runtime = fs.realpathSync(process.cwd())
  let result
  try {
    if (request.archive) request.candidate = readCandidate(runtime, request)
    const status = inspect(runtime, request, false)
    result = { status: status === 'verify' ? 'verify' : status ? 'ready' : 'disabled' }
  } catch (error) {
    const reasons = {
      'unsupported manifest': 'pending', 'unsupported CUA version': 'pending', 'unknown patch': 'pending',
      'unverified seed': 'seed', 'unverified registry installation': 'registry', 'non-registry path': 'registry',
      'untrusted bundle': 'registry', 'unexpected provider': 'registry', 'contract changed': 'pending',
      'invalid bundle layout': 'layout', 'disabled bundle member': 'layout',
      'missing CUA': 'module', 'unsupported CUA exports': 'module', 'missing client resource reader': 'reader',
      'unsupported resource reader': 'reader', 'unexpected original index': 'patch', 'unexpected original client': 'patch',
      'invalid result index': 'patch', 'invalid result client': 'patch', 'non-unique edit index': 'patch',
      'non-unique edit client': 'patch',
      'unsupported node': 'node', 'missing capability': 'host', 'split service': 'split',
      'selection changed': 'changed', 'artifact changed': 'changed', 'invalid archive': 'archive',
    }
    result = { status: Object.hasOwn(reasons, error.message) ? reasons[error.message] :
      error.code === 'ENOENT' ? 'missing' : error.code === 'MODULE_NOT_FOUND' ? 'dependency' : 'invalid',
      capability: error.capability }
  } finally {
    if (request.archive && /^\/tmp\/deck-[a-f0-9-]{36}\.tgz$/.test(request.archive)) fs.rmSync(request.archive, { force: true })
  }
  console.log('DECK_CHECK ' + JSON.stringify(result))
}

exports.ready = false
const profileArg = process.argv.indexOf('--profile')
if (isMainThread && profileArg > 0 && process.argv[profileArg + 1] === 'web') {
  const cache = process.env.DECK_WEB_COMPILE_CACHE
  const timing = process.env.DECK_WEB_STARTUP_TIMING === '1'
  delete process.env.DECK_WEB_STARTUP_TIMING
  delete process.env.DECK_WEB_COMPILE_CACHE
  const started = performance.now()
  let enabled = false
  if (cache && typeof enableCompileCache === 'function') {
    // This process only. Keep the cache outside profiles, workspaces and signed inputs.
    const status = enableCompileCache(cache).status
    enabled = status === constants.compileCacheStatus.ENABLED
    // Android may kill a background host without letting Node flush on exit.
    if (enabled) setTimeout(() => {
      const writing = performance.now()
      flushCompileCache()
      if (timing) console.log('[deck-start] cacheFlushMs=' + Math.round(performance.now() - writing))
    }, 15000).unref()
  }
  const checking = performance.now()
  try {
    const runtime = fs.realpathSync(process.env.DECK_HARNESS_RUNTIME)
    exports.ready = inspect(runtime, {}, true)
  } catch (error) {
    // Never forward filesystem paths, YAML excerpts or raw module errors.
    const reason = error.name === 'Error' && !error.code && /^[A-Za-z -]+$/.test(error.message) ? error.message : 'invalid installation'
    console.warn('[deck-cua-compat] ' + reason)
  }
  if (timing) {
    const ms = value => Math.round(value)
    console.log('[deck-start] nodeMs=' + ms(started) + ' cacheMs=' + ms(checking - started) +
      ' compatMs=' + ms(performance.now() - checking) + ' cacheEnabled=' + enabled)
    try { exports.startup = beginStartupTiming() } catch {
      console.warn('[deck-timing] unavailable=1')
    }
  }
  if (!exports.ready) console.log('[deck-cua-compat] unavailable')
}

// Dev Web only. Passive Node diagnostics, never log module URLs, request data or plugin names.
// Times are positions on Node's monotonic clock. Concurrent import windows are not additive.
function beginStartupTiming() {
  const dc = require('node:diagnostics_channel')
  const points = { begin: Math.round(performance.now()) }
  const subscriptions = []
  const active = new WeakMap()
  let count = 0, pending = 0, since = 0, busy = 0, longest = 0
  let requires = 0, depth = 0, requireStart = 0, requireTime = 0
  let finished = false
  let context
  const startCpu = process.cpuUsage()
  const startIdle = performance.nodeTiming.idleTime
  function mark(key) {
    if (!finished) points[key] ??= Math.round(performance.now())
  }
  function observe(name, handler) {
    const channel = dc.channel(name)
    // Exceptions from diagnostics subscribers would otherwise terminate the process.
    const listener = event => { try { handler(event) } catch {} }
    channel.subscribe(listener)
    subscriptions.push(() => channel.unsubscribe(listener))
  }
  function start(event) {
    const url = String(event.url ?? event.id ?? '')
    // bin.js has top-level await for the entire launch. Exclude that enclosing span.
    if (!url || url.startsWith('node:') || url.endsWith('/dsh/lib/bin.js')) return
    const now = performance.now()
    if (pending++ === 0) since = now
    count++
    let label
    if (url.endsWith('/profile-boot.js') || url === './profile-boot.js') label = 'profile'
    else if (url.includes('/dsh-experimental-inspector/')) label = 'inspector'
    else if (url.includes('/dsh-web-app/')) label = 'web'
    else if (url.includes('/deck-host-control.mjs')) label = 'control'
    if (label) mark(label + 'Start')
    if (url.includes('/@deepseek-ai/') && !url.includes('/@deepseek-ai/dsh/lib/')) mark('firstPackage')
    active.set(event, { now, label })
  }
  function end(event) {
    const entry = active.get(event)
    if (!entry) return
    active.delete(event)
    const now = performance.now()
    if (--pending === 0) busy += now - since
    longest = Math.max(longest, now - entry.now)
    points.lastImport = Math.round(now)
    if (entry.label) mark(entry.label + 'End')
  }
  function log(data) {
    console.log('[deck-timing] ' + Object.entries(data).map(([k, v]) => k + '=' + v).join(' '))
  }
  async function stalls(ctx, cutoff) {
    try {
      const list = await ctx?.get('inspector')?.stalls?.list()
      if (!Array.isArray(list)) return log({ stallData: 0 })
      const durations = list.filter(p => p.capturedAt >= performance.timeOrigin && p.capturedAt <= cutoff)
        .map(p => p.durationMs).filter(Number.isFinite)
      log({ stallData: 1, captures: durations.length, longestStallMs: Math.round(Math.max(0, ...durations)) })
    } catch { log({ stallData: 0 }) }
  }
  function finish(reason) {
    if (finished) return
    mark(reason)
    finished = true
    clearTimeout(timer)
    for (const unsubscribe of subscriptions) unsubscribe()
    const now = performance.now()
    const cpu = process.cpuUsage(startCpu)
    log({ ...points, imports: count, pending, longestMs: Math.round(longest),
      requires, requireMs: Math.round(requireTime),
      importUnionMs: Math.round(busy + (pending ? now - since : 0)),
      cpuMs: Math.round((cpu.user + cpu.system) / 1000),
      idleMs: Math.round(performance.nodeTiming.idleTime - startIdle) })
    const ctx = context
    context = undefined
    if (ctx) setTimeout(() => { void stalls(ctx, performance.timeOrigin + now) }, 1000).unref()
  }
  const timer = setTimeout(() => finish('timeout'), 45000).unref()
  observe('tracing:module.import:start', start)
  observe('tracing:module.import:asyncEnd', end)
  observe('tracing:module.import:error', end)
  // Count nested CommonJS work once. It can be part of a dynamic import too.
  observe('tracing:module.require:start', () => {
    requires++
    if (depth++ === 0) requireStart = performance.now()
  })
  observe('tracing:module.require:end', () => {
    if (depth > 0 && --depth === 0) requireTime += performance.now() - requireStart
  })
  observe('tracing:net.server.listen:asyncEnd', event => {
    if (event.server.address()?.port) mark('firstListen')
  })
  observe('http.server.request.start', ({ request }) => {
    if (request.method === 'HEAD' && request.url === '/' && request.socket.localAddress === '127.0.0.1') {
      finish('probe')
    }
  })
  return {
    mark,
    control(ctx) {
      if (finished || context) return
      context = ctx
      mark('controlApply')
      // Observe settlement after apply returns to Cordis. Never block the loader on itself.
      setImmediate(async () => {
        try {
          const loader = ctx.get('loader')
          if (!loader || finished) return
          await loader.await()
          finish('loaderReady')
        } catch { /* The HTTP probe and deadline still release the observers. */ }
      })
    },
  }
}
