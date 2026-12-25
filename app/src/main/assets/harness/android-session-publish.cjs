'use strict'

// Runs through `node --require` before DSH (and therefore before any plugin,
// tool, PTC runtime or subagent) starts. Reads the one-time startup channel
// file that the Android host wrote into the guest's /tmp, deletes it at once,
// and installs the connection parameters into the trusted in-process channel
// module. The file is not a profile, plugin config, environment variable or
// command-line argument.
const fs = require('node:fs')
const path = require('node:path')
const { createRequire } = require('node:module')

function profileName(argv) {
  const index = argv.indexOf('--profile')
  if (index >= 0) {
    const name = argv[index + 1]
    if (typeof name === 'string' && /^[A-Za-z0-9_-]{1,64}$/.test(name)) return name
  }
  return 'web'
}

const profile = profileName(process.argv)
const secretPath = path.join('/tmp', `.deck-phone-secret-${profile}.json`)
let payload = null
try {
  if (fs.existsSync(secretPath)) {
    const raw = fs.readFileSync(secretPath, 'utf8')
    // Never activate a channel whose on-disk copy could not be consumed.
    fs.unlinkSync(secretPath)
    const parsed = JSON.parse(raw)
    if (parsed !== null && typeof parsed === 'object' && !Array.isArray(parsed) && parsed.version === 1) {
      payload = parsed
    }
  }
} catch {
  payload = null
}

function installRedaction(value) {
  const secrets = []
  for (const section of [value.phone, value.settings, value.control, value.storage, value.terminal]) {
    if (section === null || typeof section !== 'object') continue
    for (const field of ['authorization', 'url']) {
      if (typeof section[field] === 'string' && section[field].length >= 8) secrets.push(section[field])
    }
    if (typeof section.authorization === 'string') {
      const token = section.authorization.replace(/^Bearer\s+/i, '')
      if (token.length >= 8) secrets.push(token)
    }
  }
  if (typeof value.hostId === 'string' && value.hostId.length >= 8) secrets.push(value.hostId)
  if (secrets.length === 0) return
  const ordered = [...new Set(secrets)].sort((a, b) => b.length - a.length)
  const redact = text => {
    let result = text
    for (const secret of ordered) result = result.split(secret).join('[REDACTED]')
    return result
  }
  for (const stream of [process.stdout, process.stderr]) {
    const original = stream.write
    stream.write = function (...args) {
      if (typeof args[0] === 'string') args[0] = redact(args[0])
      else if (Buffer.isBuffer(args[0])) {
        const text = args[0].toString('utf8')
        const cleaned = redact(text)
        if (cleaned !== text) args[0] = Buffer.from(cleaned, 'utf8')
      }
      return original.apply(this, args)
    }
  }
}

if (payload !== null) {
  installRedaction(payload)
  if (profile === 'web' && payload.storage) {
    // The child watches stdin for host exit. Nothing sensitive in argv or env.
    const storage = payload.storage
    delete payload.storage
    setImmediate(() => {
      const timing = require('./deck-cua-compat.cjs').startup
      timing?.mark('mountSpawn')
      try {
        const child = require('node:child_process').spawn('/usr/bin/python3',
          ['-I', '-B', path.join(__dirname, 'deck-storage.py')], { stdio: ['pipe', 'ignore', 'ignore'] })
        child.on('error', () => console.warn('Deck storage helper unavailable'))
        child.on('exit', code => { if (code) console.warn('Deck storage mount stopped') })
        child.stdin.on('error', () => {})
        child.stdin.write(JSON.stringify(storage) + '\n')
        child.stdin.unref()
        child.unref()
        timing?.mark('mountDispatched')
      } catch {
        console.warn('Deck storage mount unavailable')
      }
    })
  }
  try {
    require(path.join(__dirname, 'deck-phone-channel.cjs')).install(payload)
  } catch {
    // Missing helper only disables the host-managed channel; DSH still starts.
  }
  // Suppress only the Android Use provider on incompatibility. The settings
  // client and the official DSH plugin manager remain available for recovery.
  if (profile === 'web' && require('./deck-cua-compat.cjs').ready) try {
    const home = process.env.DSH_HOME || '/workspace/.dsh'
    const profileDir = path.join(home, 'profiles', profile)
    const fromProfile = createRequire(path.join(profileDir, 'package.json'))
    fromProfile(fromProfile.resolve('dsh-deck-bridge/phone-channel')).install({ hostId: payload.hostId, phone: payload.phone })
  } catch {
    // The SDK profile has no Bridge bundle; asset plugins read the config-dir
    // helper installed above.
  }
}
payload = null
if (profile === 'web') require('./deck-cua-compat.cjs').startup?.mark('channelsReady')
