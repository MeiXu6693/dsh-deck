// Seed the downloaded bundle once; DSH owns later edits, removal and updates.
'use strict'
const fs = require('node:fs')
const path = require('node:path')
const crypto = require('node:crypto')

const name = 'dsh-deck-bridge'
const legacySpec = 'file:node_modules/' + name
// A registry spec keeps the bundle updatable from DSH's plugin page. The
// installed copy stays local until DSH replaces it through pnpm.
const registrySpec = 'latest'
const runtime = process.cwd()
const source = path.join(runtime, 'node_modules', name)
const seed = path.join(runtime, 'node_modules', '.deck-profile-seed-' + name)
const profile = path.join(process.env.DSH_HOME, 'profiles', 'web')
const target = path.join(profile, 'node_modules', name)
const marker = path.join(profile, '.deck-default-plugins', name)
const pending = marker + '.pending'
const manifest = path.join(profile, 'package.json')
const read = file => JSON.parse(fs.readFileSync(file, 'utf8'))
const temp = file => file + '.' + crypto.randomUUID()
const exists = file => fs.existsSync(file)
const write = (file, text) => {
  fs.mkdirSync(path.dirname(file), { recursive: true })
  const next = temp(file)
  fs.writeFileSync(next, text, { flag: 'wx' })
  fs.renameSync(next, file)
}

function bundleVersion(dir) {
  if (!exists(path.join(dir, 'package.json'))) return null
  let pkg
  try {
    pkg = read(path.join(dir, 'package.json'))
  } catch (_) {
    return null
  }
  if (pkg.name !== name || !pkg.dsh?.bundle?.patch) return null
  if (!exists(path.join(dir, 'cordis.patch.yml'))) return null
  return String(pkg.version || '')
}

function childPackage(dir, child) {
  const packageFile = path.join(dir, 'node_modules', child, 'package.json')
  if (!exists(packageFile)) return null
  let pkg
  try {
    pkg = read(packageFile)
  } catch (_) {
    return null
  }
  if (pkg.name !== child || !pkg.version) return null
  if (!exists(path.join(dir, 'node_modules', child, 'lib/index.js'))) return null
  return pkg
}

// The bundled Android Use, Touch and Phone packages must all be present, and
// the bundle patch must declare each row once with Android Use as the CUA provider.
function validatePackagedBundle(dir) {
  if (bundleVersion(dir) == null) throw Error('Missing Deck bundle')
  const children = ['dsh-cua-android', 'dsh-deck-touch', 'dsh-deck-phone']
  for (const child of children) {
    if (childPackage(dir, child) == null) throw Error('Missing bundled package ' + child)
  }
  const patch = fs.readFileSync(path.join(dir, 'cordis.patch.yml'), 'utf8')
  for (const child of children) {
    const rows = patch.split(/\r?\n/).filter(line => new RegExp('^\\s*-?\\s*name:\\s*' + child + '\\s*$').test(line))
    if (rows.length !== 1) throw Error('The bundle patch must declare ' + child + ' exactly once')
  }
}

function copyBundle(from) {
  const version = bundleVersion(from)
  if (version == null) throw Error('Missing Deck bundle')
  validatePackagedBundle(from)
  fs.mkdirSync(path.dirname(target), { recursive: true })
  const stage = temp(target)
  try {
    fs.cpSync(from, stage, { recursive: true, errorOnExist: true, force: false })
    validatePackagedBundle(stage)
    fs.renameSync(stage, target)
    return version
  } finally {
    fs.rmSync(stage, { recursive: true, force: true })
  }
}

// DSH resolves bundles from the installation before the profile. Keeping the
// downloaded copy under node_modules/dsh-deck-bridge would shadow profile
// updates, so keep it under a different name inside the runtime.
function moveRuntimeSeed() {
  if (!exists(source)) return
  if (exists(seed)) {
    if (bundleVersion(source) == null) {
      fs.rmSync(source, { recursive: true, force: true })
      return
    }
    fs.rmSync(seed, { recursive: true, force: true })
  }
  fs.mkdirSync(path.dirname(seed), { recursive: true })
  fs.renameSync(source, seed)
}

function markerLines() {
  if (!exists(marker)) return []
  return fs.readFileSync(marker, 'utf8').split(/\r?\n/)
}

function hasRegistryMarker() {
  return markerLines().includes('registry')
}

function writeMarker(version) {
  const current = markerLines()
  const value = version || current[0] || ''
  write(marker, value + '\nprofile-bundle\nregistry\n')
}

function availableSource() {
  return bundleVersion(source) != null ? source : (bundleVersion(seed) != null ? seed : null)
}

const pkg = exists(manifest) ? read(manifest) : { name: 'dsh-profile-web', private: true }
const deps = pkg.dependencies ?? {}
const recorded = Object.prototype.hasOwnProperty.call(deps, name) ? deps[name] : undefined
const markerExists = exists(marker)
const pendingExists = exists(pending)

if (recorded === undefined) {
  if (markerExists) {
    // The user removed the bundle from DSH. Remember the migration without adding it back.
    if (!hasRegistryMarker()) writeMarker(bundleVersion(target) || markerLines()[0] || '')
    moveRuntimeSeed()
    fs.rmSync(pending, { force: true })
    console.log('DECK_BUNDLE_PRESERVED_REMOVED')
    process.exit(0)
  }
  if (exists(target) && !pendingExists) {
    // A pre-existing profile copy we did not write: leave its manifest alone.
    moveRuntimeSeed()
    console.log('DECK_BUNDLE_PRESERVED_EXISTING')
    process.exit(0)
  }
  pkg.name ??= 'dsh-profile-web'
  pkg.private ??= true
  pkg.dependencies = { ...deps, [name]: registrySpec }
  pkg.dsh ??= {}
  pkg.dsh.profile ??= {}
  const bundles = pkg.dsh.profile.bundles ??= ['@deepseek-ai/dsh-base', '@deepseek-ai/dsh-web-app']
  if (!Array.isArray(bundles)) throw Error('Invalid DSH Web bundle list')
  if (!bundles.includes(name)) bundles.push(name)
  const reusable = pendingExists && bundleVersion(target) != null
  write(pending, 'pending\n')
  let version = reusable ? bundleVersion(target) : null
  if (!reusable) {
    const from = availableSource()
    if (from == null) throw Error('Missing Deck bundle')
    version = copyBundle(from)
  }
  try {
    write(manifest, JSON.stringify(pkg, null, 2) + '\n')
  } catch (error) {
    if (!reusable && recorded === undefined) {
      // A failed first copy must not look like a pre-existing user copy.
      fs.rmSync(target, { recursive: true, force: true })
    }
    throw error
  }
  moveRuntimeSeed()
  writeMarker(version)
  fs.rmSync(pending, { force: true })
  console.log('DECK_BUNDLE_REGISTERED')
  process.exit(0)
}

if (recorded === legacySpec) {
  // Migrate the app-written local dependency so DSH's plugin page can update it.
  let version = bundleVersion(target)
  if (version == null) {
    const from = availableSource()
    if (from == null) throw Error('Missing Deck bundle')
    version = copyBundle(from)
  }
  pkg.dependencies = { ...deps, [name]: registrySpec }
  write(manifest, JSON.stringify(pkg, null, 2) + '\n')
  moveRuntimeSeed()
  writeMarker(version)
  fs.rmSync(pending, { force: true })
  console.log('DECK_BUNDLE_MIGRATED')
  process.exit(0)
}

// A registry or user-chosen source (for example an exact version or Git spec)
// belongs to DSH and the user: keep the manifest untouched. Only make sure the
// profile copy exists, stop the runtime seed from shadowing it, and finish the
// one-time legacy-marker migration.
const version = bundleVersion(target)
if (version != null) {
  if (!markerExists || !hasRegistryMarker()) writeMarker(version)
  moveRuntimeSeed()
}
fs.rmSync(pending, { force: true })
console.log('DECK_BUNDLE_PRESERVED_SOURCE')
process.exit(0)
