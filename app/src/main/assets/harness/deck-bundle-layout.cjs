'use strict'
// Prepended to both standalone Node scripts. Never load code from the bundle.
const fs = require('node:fs')
const path = require('node:path')
const bridge = 'dsh-deck-bridge'
const provider = 'dsh-cua-android'
const cua = '@deepseek-ai/dsh-cua'
const patchFile = 'cordis.patch.yml'
const providerPatch = 'node_modules/' + provider + '/' + patchFile

function requireThat(condition, reason) {
  if (!condition) throw Error(reason)
}

function regular(dir, relative) {
  const file = path.join(dir, relative)
  requireThat(fs.realpathSync(file) === file && fs.lstatSync(file).isFile(), 'unsafe path')
  return file
}

function hasProvider(bundle) {
  return Array.isArray(bundle.bundleDependencies) &&
    bundle.bundleDependencies.filter(id => id === provider).length === 1 &&
    bundle.dsh?.bundle?.patch === './' + patchFile
}

function verifyInstalledLayout(dir, bundle, android, yaml) {
  verifyBundleLayout(bundle, android, yaml, file => fs.readFileSync(regular(dir, file), 'utf8'))
}

// The installer, Web preload and archive preview must agree on the host-facing
// rows. The rest of the bundle (including optional members) belongs to Bridge.
function verifyBundleLayout(bundle, android, yaml, read) {
  const valid = condition => requireThat(condition, 'invalid bundle layout')
  const enabled = row => !row.disabled && !row.remove && row.config?.enabled !== false
  function member(layers, id) {
    valid(Array.isArray(layers))
    const matches = layers.flatMap(layer => Array.isArray(layer?.insert)
      ? layer.insert.filter(row => row?.id === id || row?.name === id).map(row => ({ layer, row }))
      : [])
    valid(matches.length === 1 && !layers.some(layer => layer?.id === id))
    const { layer, row } = matches[0]
    valid(row.id === id && row.name === id && enabled(layer) && enabled(row))
    return { group: layer.id ?? null, inject: row.inject }
  }

  const text = read(patchFile)
  // A runtime rebuild can inherit the original seed. Only the reviewed bytes
  // through 0.6.16 predate the explicit UI declaration.
  const legacy = /^0\.6\.(?:\d|1[0-6])(?:-dev\.\d+)?$/.test(bundle.version)
  if (legacy && require('node:crypto').createHash('sha256').update(text).digest('hex') ===
    'bd192f08c59bfa9e905170cf63c40405c67b8c4d7b173dcdf495b64925670836') return

  const layers = yaml.parse(text)
  valid(member(layers, bridge).group === null)
  const ui = layers.filter(layer => layer?.id === 'ui-cua')
  valid(ui.length === 1 && ui[0].name === cua && ui[0].disabled === false && enabled(ui[0]))
  const { group, inject } = member(layers, provider)
  valid(Array.isArray(inject))
  if (group === 'cua-runtime') {
    valid(['cuaEnabled', 'computerUse', 'deckPhoneBridge'].every(id => inject.includes(id)))
    return
  }

  // A root provider subscribes to cuaEnabled and computerUse itself. Its own
  // patch must declare exactly the same single service at the same level.
  valid(!legacy && group === null && inject.length === 1 && inject[0] === 'deckPhoneBridge')
  valid(android.dsh?.bundle?.patch === './' + patchFile)
  const own = member(yaml.parse(read(providerPatch)), provider)
  valid(own.group === null && Array.isArray(own.inject) && own.inject.length === 1 && own.inject[0] === inject[0])
}
