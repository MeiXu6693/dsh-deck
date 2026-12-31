// Seed the downloaded bundle once; DSH owns later edits, removal and updates.
'use strict'
const fs = require('node:fs')
const path = require('node:path')
const crypto = require('node:crypto')

const name = 'dsh-deck-bridge'
// A registry spec keeps the bundle updatable from DSH's plugin page. The
// installed copy stays local until DSH replaces it through pnpm.
const runtime = process.cwd()
const source = path.join(runtime, 'node_modules', name)
const seed = path.join(runtime, 'node_modules', '.deck-profile-seed-' + name)
const profile = path.join(process.env.DSH_HOME, 'profiles', 'web')
const target = path.join(profile, 'node_modules', name)
const marker = path.join(profile, '.deck-default-plugins', name)
const pending = marker + '.pending'
const manifest = path.join(profile, 'package.json')
const read = file => JSON.parse(fs.readFileSync(file, 'utf8'))
const runtimeManifest = path.join(runtime, 'package.json')
const initialVersion = fs.existsSync(runtimeManifest) ? read(runtimeManifest).dependencies?.[name] : undefined
const registrySpec = /^\d+\.\d+\.\d+-dev\.\d+$/.test(initialVersion) ? 'dev' : 'latest'
const temp = file => file + '.' + crypto.randomUUID()
const exists = file => fs.existsSync(file)
const write = (file, text) => {
  fs.mkdirSync(path.dirname(file), { recursive: true })
  const next = temp(file)
  fs.writeFileSync(next, text, { flag: 'wx' })
  fs.renameSync(next, file)
}

const load = require('node:module').createRequire(path.join(runtime, 'package.json'))
const provider = 'dsh-cua-android'

function entry(dir, expected, version) {
  const pkg = read(path.join(dir, 'package.json'))
  if (pkg.name !== expected || !pkg.version || (version && pkg.version !== version)) {
    throw Error('Unexpected package ' + expected)
  }
  fs.accessSync(path.join(dir, 'lib/index.js'))
  return pkg
}

// The same check runs before activation, before copying, and on the final profile copy.
function validatePackagedBundle(dir, pins) {
  const pkg = entry(dir, name, pins?.dependencies[name])
  const children = pkg.bundleDependencies
  const version = pkg.dependencies?.[provider]
  if (pkg.dsh?.bundle?.patch !== './cordis.patch.yml' || !Array.isArray(children) ||
      children.filter(id => id === provider).length !== 1 || !version ||
      (pins && pins.children?.[provider] !== version)) throw Error('Invalid Deck bundle')
  entry(path.join(dir, 'node_modules', provider), provider, version)

  const patchText = fs.readFileSync(path.join(dir, 'cordis.patch.yml'), 'utf8')
  const patch = load('yaml').parse(patchText)
  // Rebuilding a user's DSH runtime retains its pinned seed, even if the
  // active profile has already upgraded to a grouped bundle.
  const flat = /^0\.6\.(?:\d|1[0-6])(?:-dev\.\d+)?$/.test(pkg.version) &&
    crypto.createHash('sha256').update(patchText).digest('hex') ===
      'bd192f08c59bfa9e905170cf63c40405c67b8c4d7b173dcdf495b64925670836'
  // Bridge owns the other plugins and their placement. Check only the host connection.
  if (!Array.isArray(patch)) throw Error('Invalid Deck patch')
  if (!flat) {
    const ui = patch.filter(layer => layer?.id === 'ui-cua')
    if (ui.length !== 1 || ui[0].name !== '@deepseek-ai/dsh-cua' || ui[0].disabled !== false) {
      throw Error('Invalid Deck patch')
    }
  }
  for (const id of [name, provider]) {
    const matches = patch.flatMap(layer => Array.isArray(layer?.insert)
      ? layer.insert.filter(row => row?.id === id || row?.name === id).map(row => ({ layer, row }))
      : [])
    const expectedGroup = id === provider && !flat ? 'cua-runtime' : null
    if (matches.length !== 1) throw Error('Invalid Deck plugin row ' + id)
    const { layer, row } = matches[0]
    if ((layer.id ?? null) !== expectedGroup || layer.disabled || row.name !== id || row.id !== id || row.disabled) {
      throw Error('Invalid Deck plugin row ' + id)
    }
    if (id === provider && (!Array.isArray(row.inject) ||
        !row.inject.includes('computerUse') || !row.inject.includes('cuaEnabled') || !row.inject.includes('deckPhoneBridge'))) {
      throw Error('Missing Android Use dependencies')
    }
  }
  return pkg.version
}

if (process.argv[1] === 'verify-install') {
  const pins = JSON.parse(process.argv[2])
  const bytes = fs.readFileSync('package-lock.json')
  const { packages } = JSON.parse(bytes)
  for (const [dep, version] of Object.entries(pins.dependencies)) {
    const installed = read(path.join('node_modules', dep, 'package.json'))
    const locked = packages['node_modules/' + dep]
    if (installed.name !== dep || installed.version !== version || locked.version !== version ||
        (pins.integrity[dep] && locked.integrity !== pins.integrity[dep])) throw Error('Install mismatch for ' + dep)
  }
  validatePackagedBundle(source, pins)
  fs.accessSync('node_modules/@deepseek-ai/dsh/lib/bin.js')
  fs.accessSync('node_modules/.bin/pnpm', fs.constants.X_OK)
  if (load('koffi').version !== pins.dependencies.koffi ||
      !Object.keys(require.cache).some(p => p.endsWith('/linux_arm64/koffi.node'))) throw Error('Invalid Koffi binary')
  fs.renameSync(source, seed)
  fs.writeFileSync('verified.sha256', crypto.createHash('sha256').update(bytes).digest('hex'), { flag: 'wx' })
  process.exit(0)
}

const markerText = version => version + '\nprofile-bundle\nregistry\n'

// An audit must never seed, clean up or change the profile it is checking.
if (process.argv[1] === 'audit-profile') {
  if (exists(source) || exists(pending)) throw Error('Shadowed or incomplete Deck profile')
  const version = verifyRegistration(JSON.parse(process.argv[2]))
  if (fs.readFileSync(marker, 'utf8') !== markerText(version)) throw Error('Invalid Deck marker')
  console.log('DECK_BUNDLE_OK ' + version)
  process.exit(0)
}

// DSH resolves the runtime before the profile. Move the seed out of the lookup
// path even if the user removed the bundle or installed a different source.
if (exists(source)) {
  validatePackagedBundle(source)
  fs.renameSync(source, seed)
}

function copySeed() {
  validatePackagedBundle(seed)
  fs.mkdirSync(path.dirname(target), { recursive: true })
  const stage = temp(target)
  try {
    fs.cpSync(seed, stage, { recursive: true, errorOnExist: true, force: false })
    validatePackagedBundle(stage)
    fs.renameSync(stage, target)
  } finally {
    fs.rmSync(stage, { recursive: true, force: true })
  }
}

function verifyRegistration(pins) {
  const installed = read(manifest)
  const list = installed.dsh?.profile?.bundles
  if (installed.dependencies?.[name] !== registrySpec ||
      !Array.isArray(list) || list.filter(id => id === name).length !== 1) throw Error('Invalid Web profile')
  return validatePackagedBundle(target, pins)
}

function finishRegistration() {
  write(marker, markerText(verifyRegistration()))
  fs.rmSync(pending, { force: true })
  console.log('DECK_BUNDLE_REGISTERED')
}

const pkg = exists(manifest) ? read(manifest) : { name: 'dsh-profile-web', private: true }
const deps = pkg.dependencies ?? {}
const recorded = Object.prototype.hasOwnProperty.call(deps, name) ? deps[name] : undefined
if (exists(marker)) {
  fs.rmSync(pending, { force: true })
} else if (recorded !== undefined) {
  if (exists(pending) && recorded === registrySpec) {
    finishRegistration()
  } else {
    // Remember a user-managed dependency without updating its source or installing it again.
    const version = exists(path.join(target, 'package.json')) ? read(path.join(target, 'package.json')).version : ''
    write(marker, markerText(version))
    fs.rmSync(pending, { force: true })
  }
} else if (!exists(target) || exists(pending)) {
  pkg.name ??= 'dsh-profile-web'
  pkg.private ??= true
  pkg.dependencies = { ...deps, [name]: registrySpec }
  pkg.dsh ??= {}
  pkg.dsh.profile ??= {}
  const bundles = pkg.dsh.profile.bundles ??= ['@deepseek-ai/dsh-base', '@deepseek-ai/dsh-web-app']
  if (!Array.isArray(bundles) || bundles.filter(id => id === name).length > 1) throw Error('Invalid DSH Web bundle list')
  if (!bundles.includes(name)) bundles.push(name)
  write(pending, 'pending\n')
  if (exists(target)) validatePackagedBundle(target)
  else copySeed()
  write(manifest, JSON.stringify(pkg, null, 2) + '\n')
  finishRegistration()
}
