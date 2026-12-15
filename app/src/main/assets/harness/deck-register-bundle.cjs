// Register the downloaded bundle once. DSH owns later edits, removal and updates.
'use strict'
const fs = require('node:fs')
const path = require('node:path')
const name = 'dsh-deck-bridge'
const source = path.join(process.cwd(), 'node_modules', name)
const profile = path.join(process.env.DSH_HOME, 'profiles', 'web')
const target = path.join(profile, 'node_modules', name)
const marker = path.join(profile, '.deck-default-plugins', name)
const manifest = path.join(profile, 'package.json')
const read = file => JSON.parse(fs.readFileSync(file, 'utf8'))
const temp = file => file + '.' + require('node:crypto').randomUUID()
const write = (file, text) => {
  const next = temp(file)
  fs.writeFileSync(next, text, { flag: 'wx' })
  fs.renameSync(next, file)
}
if (fs.existsSync(marker)) process.exit(0)
const pkg = fs.existsSync(manifest) ? read(manifest) : { name: 'dsh-profile-web', private: true }
pkg.dependencies ??= {}
if (Object.hasOwn(pkg.dependencies, name)) process.exit(0)
pkg.dsh ??= {}
pkg.dsh.profile ??= {}
const bundles = pkg.dsh.profile.bundles ??= ['@deepseek-ai/dsh-base', '@deepseek-ai/dsh-web-app']
if (!Array.isArray(bundles)) throw Error('Invalid DSH Web bundle list')
if (fs.existsSync(target)) process.exit(0)
fs.mkdirSync(path.dirname(target), { recursive: true })
fs.mkdirSync(path.dirname(marker), { recursive: true })
const stage = temp(target)
try {
  fs.cpSync(source, stage, { recursive: true, errorOnExist: true, force: false })
  const installed = read(path.join(stage, 'package.json'))
  if (installed.name !== name || !installed.dsh?.bundle?.patch) throw Error('Missing Deck bundle')
  fs.accessSync(path.join(stage, 'cordis.patch.yml'))
  fs.renameSync(stage, target)
  try {
    pkg.dependencies[name] = 'file:node_modules/' + name
    if (!bundles.includes(name)) bundles.push(name)
    write(manifest, JSON.stringify(pkg, null, 2) + '\n')
  } catch (error) {
    fs.renameSync(target, stage)
    throw error
  }
  write(marker, installed.version + '\nprofile-bundle\n')
} finally {
  fs.rmSync(stage, { recursive: true, force: true })
}
