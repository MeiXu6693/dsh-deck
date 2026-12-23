'use strict'
// Synchronous Web preload. Nothing is written to the DSH runtime or profile.
const fs = require('node:fs')
const path = require('node:path')
const { createHash } = require('node:crypto')
const { createRequire, registerHooks } = require('node:module')
const { pathToFileURL } = require('node:url')
const { isMainThread } = require('node:worker_threads')

const bridge = 'dsh-deck-bridge'
const provider = 'dsh-cua-android'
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

function declaration(profile, runtime) {
  const pkg = json(profile)
  const bundles = pkg.dsh?.profile?.bundles
  if (!Array.isArray(bundles) || !bundles.includes(bridge)) return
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
  requireThat(bundle.name === bridge && /^\d+\.\d+\.\d+(?:-[\w.-]+)?$/.test(bundle.version) &&
    (spec === 'latest' || spec === bundle.version) &&
    bundle.bundleDependencies?.includes(provider) && bundle.dsh?.bundle?.patch === './cordis.patch.yml',
    'untrusted bundle')
  const android = json(child)
  requireThat(android.name === provider && android.version && bundle.dependencies?.[provider] === android.version,
    'unexpected provider')
  const yaml = createRequire(path.join(runtime, 'package.json'))('yaml')
  // A registry spec alone is not provenance. The initial seed comes from
  // the integrity-checked runtime. DSH saves subsequent updates with pnpm.
  const declarationPath = 'lib/deck-compat.json'
  if (spec === 'latest') {
    const seed = path.join(runtime, 'node_modules', '.deck-profile-seed-' + bridge)
    const original = path.join(seed, 'node_modules', provider)
    requireThat(json(seed).version === bundle.version &&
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
  const patch = yaml.parse(fs.readFileSync(regular(dir, 'cordis.patch.yml'), 'utf8'))
  const overrides = path.join(profile, 'cordis.patch.yml')
  const rules = fs.existsSync(overrides) ? yaml.parse(fs.readFileSync(regular(profile, 'cordis.patch.yml'), 'utf8')) : []
  requireThat(Array.isArray(rules ?? []), 'invalid profile overrides')
  for (const id of [bridge, provider]) {
    const rows = patch[0]?.insert?.filter(row => row.id === id && row.name === id)
    requireThat(rows?.length === 1 && !rows[0].disabled, 'disabled bundle member')
    for (const row of rules ?? []) {
      if (row.id === id && (row.disabled || row.remove || row.name && row.name !== id || row.config?.enabled === false)) return
    }
  }
  const manifest = json(child, declarationPath)
  requireThat(manifest.schema === 1 && manifest.target === target, 'unsupported manifest')
  return { manifest, child }
}

function build(dir, key, rule) {
  const file = regular(dir, 'lib/' + key + '.js')
  const bytes = fs.readFileSync(file)
  requireThat(sha(bytes) === rule.before, 'unexpected original ' + key)
  let text = bytes.toString('utf8')
  for (const [from, to] of rule.edits) {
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

function preload() {
  const runtime = fs.realpathSync(process.env.DECK_HARNESS_RUNTIME)
  const profile = fs.realpathSync(path.join(process.env.DSH_HOME, 'profiles/web'))
  const selected = declaration(profile, runtime)
  if (!selected) return false
  const { child, manifest } = selected
  const dsh = path.join(runtime, 'node_modules/@deepseek-ai/dsh')
  const web = '@deepseek-ai/dsh-web-app'
  const roots = [runtime, dsh, child, path.dirname(path.dirname(child)), profile,
    path.join(runtime, 'node_modules', web), path.join(dsh, 'node_modules', web)]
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
    const version = pkg.version
    requireThat(typeof version === 'string' && Object.hasOwn(manifest.versions, version), 'unsupported CUA version')
    const id = manifest.versions[version]
    if (id === null) continue
    requireThat(typeof id === 'string' && Object.hasOwn(manifest.patches, id), 'unknown patch')
    requireThat(pkg.exports?.['.']?.default === './lib/index.js' &&
      pkg.exports?.['./client']?.default === './lib/client.js', 'unsupported CUA exports')
    const plan = manifest.patches[id]
    const host = build(dir, 'index', plan.index)
    const client = build(dir, 'client', plan.client)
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
    install(hosts, clients, readers)
  }
  return true
}

exports.ready = false
const profileArg = process.argv.indexOf('--profile')
if (isMainThread && profileArg > 0 && process.argv[profileArg + 1] === 'web') {
  try {
    exports.ready = preload()
  } catch (error) {
    // Never forward filesystem paths, YAML excerpts or raw module errors.
    const reason = error.name === 'Error' && !error.code && /^[A-Za-z -]+$/.test(error.message) ? error.message : 'invalid installation'
    console.warn('[deck-cua-compat] ' + reason)
  }
  if (!exports.ready) console.log('[deck-cua-compat] unavailable')
}
