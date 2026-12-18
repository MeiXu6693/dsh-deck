import { test } from 'node:test'
import assert from 'node:assert/strict'
import fs from 'node:fs'
import os from 'node:os'
import path from 'node:path'
import addons from '../../app/src/main/assets/harness/deck-native-addons.cjs'

test('only installed, source-buildable glibc prebuilds in the release are selected', t => {
  const root = fs.mkdtempSync(path.join(os.tmpdir(), 'deck-addons-'))
  t.after(() => fs.rmSync(root, { recursive: true, force: true }))
  const packages = { '': {}, 'node_modules/optional': {} }
  function add(name, symbol, source = true) {
    const id = 'node_modules/' + name
    const dir = path.join(root, id)
    packages[id] = {}
    const pre = path.join(dir, 'prebuilds/linux-arm64')
    fs.mkdirSync(pre, { recursive: true })
    fs.writeFileSync(path.join(pre, 'addon.node'), '\x7fELF\0' + symbol)
    if (source) fs.writeFileSync(path.join(dir, 'binding.gyp'), '{}')
    return pre
  }
  add('native', 'GLIBC_2.17')
  add('sub/node_modules/@scope/other', 'ld-linux-aarch64.so.1')
  add('working', 'GLIBCXX_3.4')
  add('binary-only', 'GLIBC_2.28', false)
  fs.writeFileSync(path.join(add('multi', 'GLIBC_2.17'), 'addon.musl.node'), 'musl')
  fs.symlinkSync('native', path.join(root, 'node_modules/link'))
  packages['node_modules/link'] = { link: true }
  packages['node_modules/../node_modules/native'] = {}
  assert.deepEqual(addons.targets(root, packages).map(t => t.id),
    ['node_modules/native', 'node_modules/sub/node_modules/@scope/other'])
})
