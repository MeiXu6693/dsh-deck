'use strict'

// Only the installer invokes this script, in a fresh, unselected npm release.
// No npm lifecycle scripts, user home, proxy or writable system tree in the build.
const fs = require('node:fs')
const path = require('node:path')
const { spawnSync } = require('node:child_process')

function targets(root, packages) {
  const result = []
  for (const [id, entry] of Object.entries(packages)) {
    if (entry.link || !id.startsWith('node_modules/')) continue
    const names = id.slice('node_modules/'.length).split('/node_modules/')
    if (!names.every(name => /^(?:@[\w.-]+\/)?[\w-][\w.-]*$/.test(name))) continue
    const dir = path.join(root, id)
    if (fs.existsSync(path.join(dir, 'build/Release'))) continue
    const pre = path.join(dir, 'prebuilds/linux-arm64')
    if (!fs.existsSync(path.join(dir, 'binding.gyp')) || !fs.existsSync(pre)) continue
    if (fs.realpathSync(pre) !== pre) throw Error('Unexpected native package link')
    const files = fs.readdirSync(pre, { withFileTypes: true })
      .filter(f => f.isFile() && f.name.endsWith('.node')).map(f => f.name)
    if (files.some(f => /musl/i.test(f)) || fs.existsSync(pre + '-musl')) continue
    const glibc = files.some(file => {
      const bytes = fs.readFileSync(path.join(pre, file))
      return bytes.toString('latin1', 0, 4) === '\x7fELF' &&
        (bytes.includes('GLIBC_') || bytes.includes('ld-linux-aarch64.so.1'))
    })
    if (glibc) result.push({ id, dir })
  }
  return result
}

function build(root, { id, dir }) {
  // gyp may write helper makefiles outside build/. Keep all writes in a disposable copy.
  const work = fs.mkdtempSync(root + '/.native-')
  try {
    fs.cpSync(dir, work, { recursive: true, verbatimSymlinks: true })
    compile(root, id, work)
    const release = path.join(work, 'build/Release')
    if (fs.realpathSync(release) !== release) throw Error('Unexpected native build link')
    const output = path.join(dir, 'build')
    if (!fs.existsSync(output)) fs.mkdirSync(output)
    if (fs.realpathSync(output) !== output) throw Error('Unexpected build directory link')
    fs.renameSync(release, path.join(output, 'Release'))
  } finally {
    fs.rmSync(work, { recursive: true, force: true })
  }
}

function compile(root, id, work) {
  const cwd = '/src/' + id
  const sandbox = [
    '--unshare-net', '--unshare-pid', '--die-with-parent', '--clearenv',
    '--setenv', 'PATH', '/usr/bin:/bin', '--setenv', 'HOME', '/tmp',
    '--ro-bind', '/usr', '/usr', '--ro-bind', '/lib', '/lib', '--ro-bind', '/bin', '/bin',
    '--dev', '/dev', '--proc', '/proc', '--tmpfs', '/tmp',
    '--ro-bind', root + '/.npm-cli/package', '/npm',
    '--ro-bind', root + '/node_modules', '/src/node_modules',
    '--bind', work, cwd, '--chdir', cwd, '--', '/usr/bin/node',
  ]
  function run(args) {
    const result = spawnSync('/usr/bin/bwrap', [...sandbox, ...args], { stdio: 'inherit' })
    if (result.status !== 0) throw Error('Native addon build or validation failed for ' + id)
  }
  run(['/npm/node_modules/node-gyp/bin/node-gyp.js', 'configure', 'build', '--nodedir=/usr', '--jobs=1'])
  // Resolve all symbols, including those lazy loading would miss until first use.
  run(['-e', [
    "const files = require('fs').readdirSync('build/Release').filter(f => f.endsWith('.node'))",
    "if (!files.length) process.exit(1)",
    "for (const f of files) process.dlopen({ exports: {} }, './build/Release/' + f, require('os').constants.dlopen.RTLD_NOW)",
  ].join('\n')])
}

if (require.main === module) {
  const root = process.cwd()
  const packages = JSON.parse(fs.readFileSync('package-lock.json', 'utf8')).packages
  const pending = targets(root, packages)
  if (pending.length && !['/usr/bin/g++', '/usr/bin/make', '/usr/include/node/config.gypi']
    .every(file => fs.existsSync(file))) process.exit(75)
  for (const target of pending) build(root, target)
}
module.exports = { targets }
