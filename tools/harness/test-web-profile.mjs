// Exercise DSH's real patch resolver in a disposable, credential-free profile.
import assert from 'node:assert/strict'
import { execFileSync } from 'node:child_process'
import { cpSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs'
import { createRequire } from 'node:module'
import { tmpdir } from 'node:os'
import { join, resolve } from 'node:path'
import { fileURLToPath } from 'node:url'
import test from 'node:test'

const runtime = resolve(process.env.DECK_HARNESS_RUNTIME ?? import.meta.dirname)
const { parse } = createRequire(join(runtime, 'package.json'))('yaml')
const runner = join(runtime, 'node_modules/@deepseek-ai/dsh/lib/bin.js')
const assets = fileURLToPath(new URL('../../app/src/main/assets/harness', import.meta.url))

function resolveProfile(t, profile) {
  const temp = mkdtempSync(join(tmpdir(), 'deck-profile-'))
  t.after(() => rmSync(temp, { recursive: true, force: true }))
  const config = join(temp, 'config')
  cpSync(assets, config, { recursive: true })
  const patch = join(config, 'deck-' + profile + '.yml')
  writeFileSync(patch, readFileSync(patch, 'utf8').replaceAll('__DECK_CONFIG__', config))
  const overlay = parse(readFileSync(patch, 'utf8'), { logLevel: 'error' })
  const dump = (...args) => {
    const output = execFileSync(process.execPath, [runner, '--profile', profile, '--dump-config', ...args], {
      env: { PATH: process.env.PATH, HOME: temp, DSH_HOME: join(temp, 'home'), DECK_HARNESS_RUNTIME: runtime },
      cwd: temp, encoding: 'utf8', timeout: 40000,
    })
    // Treat !!js as data. The DSH CLI has already applied profile precedence.
    return parse(output, { logLevel: 'error' })
  }
  return { upstream: dump(), deck: dump('--patch', patch), overlay }
}

function checkPermissions({ upstream, deck }) {
  for (const id of ['approval', 'permission']) {
    const before = upstream.filter(row => row.id === id)
    assert.equal(before.length, 1, id)
    if (id === 'approval') assert.equal(before[0].inject, undefined, 'Review upstream approval dependencies')
    const expected = id === 'approval' ? { ...before[0], inject: ['systemPrompt'] } : before[0]
    assert.deepEqual(deck.filter(row => row.id === id), [expected], id)
  }
}

for (const profile of ['sdk', 'acp']) {
  test(profile + ' orders approval without changing the installed permission policy', t => {
    checkPermissions(resolveProfile(t, profile))
  })
}

test('Deck uses the installed DSH presets and appends only host services', t => {
  const { upstream, deck, overlay } = resolveProfile(t, 'web')
  checkPermissions({ upstream, deck })
  assert.equal(overlay.some(row => row.id === 'dsh-cua-android' && 'inject' in row), false,
    'Deck must preserve the installed provider injection contract')
  const presets = rows => rows.filter(row => row.name === '@deepseek-ai/dsh-agent-preset')
  assert.ok(presets(upstream).some(p => p.config.id === 'standard'))
  for (const preset of presets(upstream)) {
    const matches = presets(deck).filter(p => p.id === preset.id)
    assert.equal(matches.length, 1, preset.id)
    assert.ok(JSON.stringify(matches[0]) === JSON.stringify(preset), 'Deck replaced DSH preset ' + preset.id)
  }
  for (const id of ['deck-host-control', 'deck-sandbox-context']) {
    assert.equal(deck.filter(row => row.id === id && !row.disabled).length, 1, id)
  }
  const terminals = deck.find(row => row.id === 'optional-persistent-terminals')
  assert.equal(Boolean(terminals), upstream.some(row => row.id === 'optional-persistent-terminals'))
  assert.equal(deck.some(row => row.id === 'deck-android-terminal'), false)
  if (terminals) assert.equal(terminals.config.filter(row => row.id === 'deck-android-terminal').length, 1)
  const group = deck.find(row => row.id === 'cua-runtime')
  assert.ok(group && !group.disabled, 'DSH must own the Computer Use registry')
  const registry = rows => rows.find(row => row.id === 'cua-runtime').config.find(row => row.id === 'cua-provider-registry')
  assert.deepEqual(registry(deck), registry(upstream))
  assert.ok(registry(deck)?.inject?.includes('cuaEnabled'))
  for (const id of ['frame-forwarding', 'app-cast', 'cua-animations']) {
    assert.equal(group.config.find(row => row.id === id)?.disabled, true, id)
  }
  assert.notEqual(deck.find(row => row.id === 'ui-cua')?.disabled, true, 'official ui-cua must stay enabled')
  for (const id of ['client-hmr', 'hmr']) {
    assert.equal(deck.find(row => row.id === id)?.disabled, true, id)
  }
  assert.equal(deck.find(row => row.id === 'connection').config.recovery.followBrowserNetwork, false)
})

test('Android backend uses the DSH session policy before opening a device connection', async () => {
  const { apply, inject } = await import('../../app/src/main/assets/harness/deck-android-terminal.mjs')
  assert.deepEqual(inject, ['terminals', 'sandboxPolicy'])
  let backend
  const owner = { session: { header: { origin: 'subagent' } } }
  let mode = 'workspace-write'
  apply({
    terminals: { registerBackend(value) { backend = value } },
    sandboxPolicy: { resolve({ session }) { assert.equal(session, owner.session); return { mode } } },
  })
  assert.equal(backend.type, 'android')
  await assert.rejects(backend.spawn({ owner }), /restricted DSH sandbox/)
  mode = 'danger-full-access'
  await assert.rejects(backend.spawn({ owner }), /terminal unavailable/)
})
