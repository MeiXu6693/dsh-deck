'use strict'
// Fixed, host-invoked helper for controlled operations on the DSH home inside
// the Appine store. File contents never arrive through argv or environment.
const fs = require('node:fs')
const path = require('node:path')
const crypto = require('node:crypto')

const ROOT = '/opt/deck-dsh-home'
const CHUNK = '/tmp/.deck-home-chunk'
const PLAN = '/tmp/.deck-home-plan.json'
const MAX_CHUNK = 4 * 1024 * 1024

function fail(message) {
  process.stderr.write(String(message) + '\n')
  process.exit(1)
}

function inside(root, value) {
  const target = path.resolve(value)
  const rel = path.relative(root, target)
  return rel === '' || (!rel.startsWith('..') && !path.isAbsolute(rel))
}

function homePath(value) {
  if (typeof value !== 'string' || !value.startsWith(ROOT + '/') || !inside(ROOT, value)) fail('path outside DSH home')
  const rel = path.relative(ROOT, path.resolve(value))
  if (rel.split(path.sep).some(part => part === '..' || part === '' || part.includes('\0'))) fail('invalid path')
  return path.resolve(value)
}

function lstatSafe(value) {
  try {
    return fs.lstatSync(value)
  } catch (error) {
    if (error && error.code === 'ENOENT') return null
    throw error
  }
}

function checkNoSymlinkParents(value) {
  const resolved = path.resolve(value)
  if (!inside(ROOT, resolved)) fail('path outside DSH home')
  const rel = path.relative(ROOT, resolved)
  const parts = rel.split(path.sep).filter(Boolean)
  let current = ROOT
  const rootStat = lstatSafe(ROOT)
  if (rootStat && (!rootStat.isDirectory() || rootStat.isSymbolicLink())) fail('DSH home is not a directory')
  for (let index = 0; index < parts.length - 1; index++) {
    current = path.join(current, parts[index])
    const stat = lstatSafe(current)
    if (!stat) return resolved
    if (stat.isSymbolicLink() || !stat.isDirectory()) fail('unsafe path component: ' + parts[index])
  }
  return resolved
}

function ensureDir(value, mode = 0o755) {
  const resolved = checkNoSymlinkParents(value)
  if (!inside(ROOT, resolved)) fail('path outside DSH home')
  const rel = path.relative(ROOT, resolved)
  const parts = rel.split(path.sep).filter(Boolean)
  let current = ROOT
  if (!lstatSafe(ROOT)) fs.mkdirSync(ROOT, { mode: 0o755 })
  for (const part of parts) {
    current = path.join(current, part)
    const stat = lstatSafe(current)
    if (stat) {
      if (stat.isSymbolicLink() || !stat.isDirectory()) fail('unsafe directory: ' + part)
    } else {
      fs.mkdirSync(current, { mode: 0o755 })
    }
  }
  if (parts.length > 0) fs.chmodSync(resolved, mode & 0o7777)
  return resolved
}

function fsyncFile(file) {
  const fd = fs.openSync(file, 'r')
  try {
    fs.fsyncSync(fd)
  } finally {
    fs.closeSync(fd)
  }
}

function fsyncDir(dir) {
  let fd
  try {
    fd = fs.openSync(dir, 'r')
    fs.fsyncSync(fd)
  } catch {
    // Some filesystems do not allow fsync on a directory; the rename is still atomic in the store.
  } finally {
    if (fd !== undefined) fs.closeSync(fd)
  }
}

function atomicWrite(target, temp, mode, backup) {
  const finalPath = homePath(target)
  const tempPath = homePath(temp)
  ensureDir(path.dirname(finalPath))
  const tempStat = lstatSafe(tempPath)
  if (!tempStat || tempStat.isSymbolicLink() || !tempStat.isFile()) fail('missing temporary file')
  const finalStat = lstatSafe(finalPath)
  if (finalStat && (finalStat.isSymbolicLink() || !finalStat.isFile())) fail('unsafe target file')
  if (backup !== undefined && backup !== '-') {
    const backupPath = homePath(backup)
    ensureDir(path.dirname(backupPath))
    const backupStat = lstatSafe(backupPath)
    if (backupStat && (backupStat.isSymbolicLink() || !backupStat.isFile())) fail('unsafe backup file')
    if (finalStat) {
      const backupTemp = backupPath + '.tmp'
      const btmp = lstatSafe(backupTemp)
      if (btmp && btmp.isSymbolicLink()) fail('unsafe backup temp')
      fs.copyFileSync(finalPath, backupTemp, fs.constants.COPYFILE_EXCL)
      fs.chmodSync(backupTemp, finalStat.mode & 0o7777)
      fsyncFile(backupTemp)
      fs.renameSync(backupTemp, backupPath)
      fsyncDir(path.dirname(backupPath))
    }
  }
  fsyncFile(tempPath)
  fs.chmodSync(tempPath, mode & 0o7777)
  fs.renameSync(tempPath, finalPath)
  fsyncDir(path.dirname(finalPath))
}

function readStat(value) {
  const resolved = checkNoSymlinkParents(value)
  const stat = lstatSafe(resolved)
  if (!stat) return { type: 'missing' }
  if (stat.isSymbolicLink()) return { type: 'link', mode: stat.mode & 0o7777, target: fs.readlinkSync(resolved) }
  if (stat.isFile()) return { type: 'file', mode: stat.mode & 0o7777, size: stat.size }
  if (stat.isDirectory()) return { type: 'dir', mode: stat.mode & 0o7777 }
  return { type: 'other', mode: stat.mode & 0o7777 }
}

function validGenericPath(value) {
  if (typeof value !== 'string' || value.length === 0 || value.length > 4096 ||
      value.startsWith('/') || value.includes('\0')) return false
  const parts = value.split('/')
  return parts.every(part => part.length > 0 && part.length <= 255 && part !== '.' && part !== '..')
}

function hashFile(file) {
  const hash = crypto.createHash('sha256')
  const fd = fs.openSync(file, 'r')
  const buffer = Buffer.allocUnsafe(1024 * 1024)
  try {
    while (true) {
      const count = fs.readSync(fd, buffer, 0, buffer.length, null)
      if (count <= 0) break
      hash.update(buffer.subarray(0, count))
    }
  } finally {
    fs.closeSync(fd)
  }
  return hash.digest('hex')
}

function readJsonFile(value) {
  const resolved = path.resolve(value)
  if (resolved === PLAN) {
    const text = fs.readFileSync(resolved, 'utf8')
    return JSON.parse(text)
  }
  if (!inside(ROOT, resolved)) fail('invalid manifest path')
  const stat = lstatSafe(resolved)
  if (!stat || stat.isSymbolicLink() || !stat.isFile()) fail('missing manifest')
  return JSON.parse(fs.readFileSync(resolved, 'utf8'))
}

function homeManifest() {
  const rootStat = lstatSafe(ROOT)
  if (!rootStat) return { exists: false, entries: [] }
  if (rootStat.isSymbolicLink() || !rootStat.isDirectory()) fail('DSH home is not a directory')
  const entries = []
  function walk(relative) {
    const absolute = relative ? path.join(ROOT, relative) : ROOT
    const items = fs.readdirSync(absolute).sort()
    for (const item of items) {
      const childRelative = relative ? relative + '/' + item : item
      if (!validGenericPath(childRelative)) fail('unsafe home entry')
      const child = path.join(ROOT, childRelative)
      const stat = fs.lstatSync(child)
      if (stat.isSymbolicLink()) {
        entries.push({ path: childRelative, type: 'link', mode: stat.mode & 0o7777, target: fs.readlinkSync(child) })
      } else if (stat.isDirectory()) {
        entries.push({ path: childRelative, type: 'dir', mode: stat.mode & 0o7777 })
        walk(childRelative)
      } else if (stat.isFile()) {
        entries.push({ path: childRelative, type: 'file', mode: stat.mode & 0o7777, size: stat.size, sha256: hashFile(child) })
      } else {
        fail('unsupported entry in DSH home: ' + childRelative)
      }
    }
  }
  walk('')
  entries.sort((a, b) => a.path.localeCompare(b.path))
  return { exists: true, entries }
}

function homePrepare(manifestPath) {
  const manifest = readJsonFile(manifestPath)
  if (!manifest || !Array.isArray(manifest.entries)) fail('invalid home manifest')
  if (lstatSafe(ROOT)) fail('target DSH home already exists')
  fs.mkdirSync(ROOT, { mode: 0o755 })
  for (const entry of manifest.entries) {
    if (!validPathEntry(entry)) fail('invalid home manifest entry')
    const target = path.join(ROOT, entry.path)
    if (entry.type === 'dir') {
      ensureDir(target, entry.mode)
    } else if (entry.type === 'link') {
      ensureDir(path.dirname(target))
      if (lstatSafe(target)) fail('duplicate home entry')
      fs.symlinkSync(entry.target, target)
    } else if (entry.type === 'file') {
      ensureDir(path.dirname(target))
    }
  }
  fsyncDir(ROOT)
}

function validPathEntry(entry) {
  if (!entry || typeof entry.path !== 'string' || typeof entry.type !== 'string') return false
  if (!validGenericPath(entry.path)) return false
  if (entry.type === 'link') return typeof entry.target === 'string' && entry.target.length <= 4096
  return Number.isInteger(entry.mode)
}

function homeVerify(manifestPath) {
  const expected = readJsonFile(manifestPath)
  if (!expected || !Array.isArray(expected.entries)) fail('invalid home manifest')
  const actual = homeManifest()
  if (!actual.exists) fail('target DSH home is missing')
  const a = JSON.stringify(actual.entries)
  const b = JSON.stringify(expected.entries)
  if (a !== b) {
    const left = new Map(actual.entries.map(e => [e.path, e]))
    const right = new Map(expected.entries.map(e => [e.path, e]))
    for (const [p, e] of right) {
      const got = left.get(p)
      if (!got) fail('missing entry: ' + p)
      if (JSON.stringify(got) !== JSON.stringify(e)) fail('entry differs: ' + p)
    }
    for (const p of left.keys()) if (!right.has(p)) fail('unexpected entry: ' + p)
    fail('home manifest differs')
  }
  for (const entry of actual.entries) {
    const target = path.join(ROOT, entry.path)
    if (entry.type === 'file') {
      fs.chmodSync(target, entry.mode)
      fsyncFile(target)
    } else if (entry.type === 'dir') fsyncDir(target)
  }
  fsyncDir(ROOT)
  process.stdout.write('OK\n')
}

function str(value, name) {
  if (typeof value !== 'string' || value.length === 0 || value.length > 4096 || value.includes('\0')) fail('invalid ' + name)
  return value
}

function main() {
  if (__filename === '/tmp/.deck-store-fs.cjs') {
    try { fs.unlinkSync(__filename) } catch (_) {}
  }
  const command = process.argv[2]
  const args = process.argv.slice(3)
  switch (command) {
    case 'prepare-profile': {
      const profile = args[0]
      if (profile !== 'web' && profile !== 'sdk') fail('invalid profile')
      const dir = ensureDir(path.join(ROOT, 'profiles', profile))
      const state = profile === 'web' ? {
        manifest: readStat(path.join(dir, 'package.json')).type,
      } : {}
      process.stdout.write(JSON.stringify(state) + '\n')
      break
    }
    case 'mkdir':
      ensureDir(homePath(args[0]), args[1] === undefined ? 0o755 : Number(args[1]))
      process.stdout.write('OK\n')
      break
    case 'read-stat':
      process.stdout.write(JSON.stringify(readStat(args[0])) + '\n')
      break
    case 'write-atomic':
      atomicWrite(args[0], args[1], Number(args[2]), args[3])
      process.stdout.write('OK\n')
      break
    case 'home-manifest':
      process.stdout.write(JSON.stringify(homeManifest()) + '\n')
      break
    case 'home-prepare':
      homePrepare(args[0] === PLAN ? PLAN : path.resolve(args[0]))
      process.stdout.write('OK\n')
      break
    case 'home-remove': {
      const stat = lstatSafe(ROOT)
      if (stat) {
        if (stat.isSymbolicLink()) fs.unlinkSync(ROOT)
        else fs.rmSync(ROOT, { recursive: true, force: true })
      }
      process.stdout.write('OK\n')
      break
    }
    case 'home-verify':
      homeVerify(args[0] === PLAN ? PLAN : path.resolve(args[0]))
      break
    case 'chunk-read': {
      const source = homePath(str(args[0], 'source'))
      const index = Number(args[1])
      const size = Number(args[2])
      if (!Number.isSafeInteger(index) || index < 0 || !Number.isSafeInteger(size) || size < 1 || size > MAX_CHUNK) fail('invalid chunk')
      const stat = lstatSafe(source)
      if (!stat || stat.isSymbolicLink() || !stat.isFile()) fail('source is not a regular file')
      const offset = index * size
      const length = Math.max(0, Math.min(size, stat.size - offset))
      const buffer = Buffer.allocUnsafe(length)
      if (length > 0) {
        const fd = fs.openSync(source, 'r')
        try {
          let done = 0
          while (done < length) {
            const count = fs.readSync(fd, buffer, done, length - done, offset + done)
            if (count <= 0) break
            done += count
          }
          if (done !== length) fail('short chunk read')
        } finally {
          fs.closeSync(fd)
        }
      }
      fs.writeFileSync(CHUNK, buffer, { mode: 0o600 })
      process.stdout.write(String(length) + '\n')
      break
    }
    case 'chunk-append': {
      const target = homePath(str(args[0], 'target'))
      const index = Number(args[1])
      const mode = Number(args[2])
      if (!Number.isSafeInteger(index) || index < 0 || !Number.isInteger(mode)) fail('invalid append')
      const chunkStat = lstatSafe(CHUNK)
      if (!chunkStat || chunkStat.isSymbolicLink() || !chunkStat.isFile()) fail('missing chunk')
      ensureDir(path.dirname(target))
      const targetStat = lstatSafe(target)
      if (targetStat && (targetStat.isSymbolicLink() || !targetStat.isFile())) fail('unsafe append target')
      const data = fs.readFileSync(CHUNK)
      if (index === 0) fs.writeFileSync(target, data, { mode: mode & 0o7777 })
      else fs.appendFileSync(target, data)
      fs.chmodSync(target, mode & 0o7777)
      fs.unlinkSync(CHUNK)
      process.stdout.write('OK\n')
      break
    }
    case 'home-chmod': {
      const manifest = readJsonFile(PLAN)
      if (!manifest || !Array.isArray(manifest.entries)) fail('invalid home manifest')
      for (const entry of manifest.entries) {
        if (!validPathEntry(entry)) fail('invalid home manifest entry')
        const target = path.join(ROOT, entry.path)
        if (entry.type === 'file') {
          const stat = lstatSafe(target)
          if (!stat || stat.isSymbolicLink() || !stat.isFile()) fail('missing target file: ' + entry.path)
          fs.chmodSync(target, entry.mode)
        } else if (entry.type === 'dir') {
          const stat = lstatSafe(target)
          if (!stat || stat.isSymbolicLink() || !stat.isDirectory()) fail('missing target dir: ' + entry.path)
          fs.chmodSync(target, entry.mode)
        }
      }
      process.stdout.write('OK\n')
      break
    }
    case 'cleanup':
      for (const file of [CHUNK, PLAN]) {
        try { fs.unlinkSync(file) } catch (_) {}
      }
      process.stdout.write('OK\n')
      break
    default:
      fail('unsupported command')
  }
}

main()
