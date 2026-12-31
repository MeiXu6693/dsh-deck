// Only mounted by the isolated test host. DSH itself supplies the policy,
// file tools, permission middleware, shell executor and session state.
import assert from 'node:assert/strict'
import { randomUUID } from 'node:crypto'
import { access, appendFile, mkdir, readFile, realpath, symlink, writeFile } from 'node:fs/promises'
import { join } from 'node:path'
import { connect } from 'node:net'

export const name = 'deck-sandbox-fixture'
export const inject = ['agents', 'agentPresets', 'sessions', 'sandboxPolicy', 'tools', 'subprocess',
  'workspaceRegistry', 'workspaceController']

const report = process.env.DECK_TEST_REPORT
const record = message => appendFile(report, message + '\n')

async function checkControl() {
  const { control } = JSON.parse(await readFile(join(process.env.DSH_HOME, 'fixture.json')))
  const request = async (authorization, operation = 'session/catalog') => {
    const socket = connect('\0' + control.url.slice(1))
    socket.setTimeout(3000, () => socket.destroy(new Error('Control did not reply')))
    try {
      socket.write(JSON.stringify({ authorization, operation }) + '\n')
      let reply = ''
      for await (const chunk of socket) reply += chunk
      return JSON.parse(reply)
    } finally {
      socket.destroy()
    }
  }
  for (const authorization of [undefined, randomUUID()]) {
    assert.equal((await request(authorization)).error?.code, 'unauthorized')
  }
  assert.ok(Array.isArray((await request(control.authorization)).result))
  for (const operation of ['credentials/list', 'provider/catalog', 'session/sandbox-mode', 'session/state', 'session/title', 'settings/write-path', 'settings/read', 'settings/write', 'bash/limits', 'timeline/view']) {
    assert.equal((await request(control.authorization, operation)).error?.code, 'unsupported_operation')
  }
  assert.equal((await request(randomUUID(), 'model/selection')).error?.code, 'unauthorized')
  const selection = (await request(control.authorization, 'model/selection')).result
  for (const field of ['provider', 'model']) {
    assert.equal(typeof selection[field], 'string')
    assert.ok(selection[field].trim().length > 0)
  }
  assert.ok(Object.keys(selection).every(key => ['provider', 'model', 'reasoningEffort'].includes(key)))
  assert.equal(typeof (await request(control.authorization, 'provider/configured')).result, 'boolean')
}

// CUA discovers handoff only on the first capability negotiation in an
// interactive turn. Exercise the standard agent's registered read-only tool,
// without running a model, a user program or an Android application.
async function checkHandoff(ctx, cwd) {
  const handle = await ctx.agents.create({
    sessionId: randomUUID(),
    meta: { cwd, agentPreset: 'standard' },
    setup: async agentCtx => { await ctx.agentPresets.mount(agentCtx, 'standard') },
  })
  const agent = handle.agent
  try {
    const tools = agent.ctx.tools
    const visible = () => !!tools.get('mcp__deck_phone__hand_to_user', agent)
    assert.equal(visible(), false)
    agent.session.append('turn/start', { turn: 1 })
    agent.session.append('user/message', {
      id: randomUUID(), role: 'user', source: { kind: 'user' },
      content: [{ type: 'text', text: 'Check the fixture phone capabilities.' }],
    }, { surfaceOp: 'append' })
    try {
      const { results } = await tools.execute({
        calls: [{ type: 'tool-call', id: 'capabilities', name: 'cua',
          arguments: JSON.stringify({ method: 'getCapabilities', params: {} }) }],
        signal: AbortSignal.timeout(12_000), agent,
      })
      const result = results[0].result
      assert.equal(result.isError, false, result.content[0]?.text?.slice(0, 180))
      assert.equal(result.value.platform, 'android')
      assert.ok(result.value.methods.includes('listApps'))
      assert.equal(visible(), true)
    } finally {
      agent.session.append('turn/end', { turn: 1, reason: { kind: 'completed' } })
    }
    assert.equal(visible(), false)
  } finally {
    await handle.dispose()
  }
}

async function test(ctx) {
  if (process.env.DECK_TEST_PROVIDER === '1') {
    await checkControl()
    assert.equal(ctx.get('cuaEnabled'), true, 'CUA preferences')
    assert.ok(ctx.get('deckPhoneBridge'), 'Deck phone transport')
    assert.equal(ctx.get('computerUse')?.providerName, 'dsh-cua', 'Computer Use provider')
  }
  const root = await realpath(process.env.DECK_WORK_ROOT)
  const registry = ctx.get('workspaceRegistry')
  // The registry resolves both directory-based and environment-based workspaces.
  const workspace = await registry.resolveByPath(root)
  assert.ok(workspace, 'Deck must register the shared work root as a Workspace')
  assert.ok(registry.list().some(row => row.id === workspace.id))
  assert.equal(workspace.title, 'default-workspace')
  const selected = await registry.initializeDefault(() => assert.fail('default workspace must already exist'))
  assert.ok(selected?.id)
  assert.equal(selected.id, workspace.id)
  await ctx.workspaceController?.initializeDefault(AbortSignal.timeout(4000))
  await assert.rejects(access(join(root, 'deepseek-harness', 'default-workspace')))
  await record('default workspace is the shared work root')
  const id = randomUUID()
  const base = process.env.DECK_WORK_ROOT
  const cwd = join(base, 'dsh-deck', 'docs')
  const other = join(base, 'other')
  await mkdir(cwd, { recursive: true })
  await mkdir(other, { recursive: true })
  await record(`stage session (cwd=${cwd} real=${await realpath(cwd)})`)
  const handle = await ctx.agents.create({
    sessionId: id,
    meta: { cwd, agentPreset: 'standard' },
    setup: async agentCtx => { await ctx.agentPresets.mount(agentCtx, 'standard') },
  })
  const agent = handle.agent
  const approvals = []
  let answer = 'rejected'
  let number = 0
  const approval = agent.ctx.get('approval')
  assert.equal(typeof approval?.request, 'function', 'DSH approval must be available')
  assert.ok(agent.ctx.get('permissionPresets'), 'DSH permission presets must be available')
  const original = approval.request
  const policy = () => ctx.sandboxPolicy.resolve({ session: agent.session })
  const outside = join(other, id + '.txt')
  const grant = { sandbox_permissions: 'danger-full-access', justification: 'Export this fixture once to ' + outside }
  const bash = command => ({ description: 'fixture', command })
  const call = async (name, args, expectedError) => {
    const { results } = await agent.ctx.tools.execute({
      calls: [{ type: 'tool-call', id: 'check-' + (++number), name, arguments: JSON.stringify(args) }],
      signal: AbortSignal.timeout(12_000), agent,
    })
    const result = results[0].result
    const text = result.content.map(item => item.text ?? '').join('')
    if (name === 'bash' && result.isError && text.includes('no sandbox backend is usable')) {
      assert.match(text, /refusing to run the command unconfined/)
      await record('bash backend unavailable, command refused')
      return { unavailable: true }
    }
    if (expectedError) {
      assert.equal(result.isError, true, name + ' unexpectedly succeeded')
      assert.match(text, expectedError, name + ' denied: ' + text.slice(0, 450))
    } else assert.equal(result.isError, false, name + ': ' + text.slice(0, 380))
    await record(`ok ${number} ${name}${expectedError ? ' denied' : ''}`)
    return { text, value: result.value }
  }
  try {
    await ctx.sessions.flush(agent.session)
    assert.equal(policy().workspaceRoot, cwd)
    assert.equal(policy().mode, 'workspace-write')
    if (process.env.DECK_TEST_PROVIDER === '1') await checkHandoff(ctx, cwd)
    approval.request = async request => {
      approvals.push(request.reason)
      assert.equal(request.toolName, 'write')
      assert.ok(request.reason.includes(grant.justification))
      assert.ok(request.reason.includes(grant.sandbox_permissions))
      assert.equal(await readFile(outside, 'utf8'), 'original')
      return answer
    }
    const marker = 'deck-fixture-' + id
    await writeFile(outside, 'original')
    await symlink(outside, join(cwd, id + '.link'))
    await call('write', { file_path: 'local.txt', content: marker })
    assert.ok((await call('read', { file_path: 'local.txt' })).text.includes(marker))
    // The upstream workspace-write policy confines changes. Check both direct and
    // symlinked writes in the disposable fixture, including the persisted bytes.
    await call('write', { file_path: id + '.link', content: marker }, /outside|sandbox|symlink|denied/i)
    assert.equal(await readFile(outside, 'utf8'), 'original')
    assert.match((await call('glob', { pattern: '*.txt' })).text, /local\.txt/)
    const echo = await call('bash', bash('pwd && cat local.txt'))
    if (!echo.unavailable) {
      assert.ok(echo.text.includes(cwd), echo.text)
      assert.ok(echo.text.includes(marker), echo.text)
      await record('bash confined to session workspace')
    }
    const write = { file_path: outside, content: 'written once' }
    await call('write', write, /sandbox/)
    await call('write', { ...write, sandbox_permissions: grant.sandbox_permissions }, /justification/)
    assert.equal(approvals.length, 0)
    await call('write', { ...write, ...grant }, /denied|reject|cancel|declin|refus/i)
    assert.equal(await readFile(outside, 'utf8'), 'original')
    answer = 'allowed-once'
    await call('write', { ...write, ...grant })
    assert.equal(await readFile(outside, 'utf8'), 'written once')
    await call('write', { ...write, content: 'must stay denied' }, /sandbox/)
    assert.equal(await readFile(outside, 'utf8'), 'written once')
    assert.equal(approvals.length, 2)
    assert.equal(policy().mode, 'workspace-write')
  } finally {
    approval.request = original
    await handle.dispose()
  }
  const homeId = randomUUID()
  const home = await ctx.agents.create({
    sessionId: homeId,
    meta: { cwd: root, agentPreset: 'standard' },
    setup: async agentCtx => { await ctx.agentPresets.mount(agentCtx, 'standard') },
  })
  try {
    await ctx.sessions.flush(home.agent.session)
    const policy = ctx.sandboxPolicy.resolve({ session: home.agent.session })
    assert.equal(policy.workspaceRoot, root)
    const { results } = await home.agent.ctx.tools.execute({
      calls: [{
        type: 'tool-call',
        id: 'home-' + randomUUID(),
        name: 'bash',
        arguments: JSON.stringify({
          description: 'fixture',
          command: 'mkdir -p "$HOME/.config/gh" && printf ok > "$HOME/.config/gh/hosts.yml" && cat "$HOME/.config/gh/hosts.yml"',
        }),
      }],
      signal: AbortSignal.timeout(12_000),
      agent: home.agent,
    })
    const result = results[0].result
    const text = result.content.map(item => item.text ?? '').join('')
    if (result.isError && text.includes('no sandbox backend is usable')) {
      await record('HOME write backend unavailable')
    } else {
      assert.equal(result.isError, false, 'write HOME: ' + text.slice(0, 400))
      assert.ok(text.includes('ok'), text)
      assert.equal(await readFile(join(root, '.config', 'gh', 'hosts.yml'), 'utf8'), 'ok')
      await record('bash writes HOME under the shared work root')
    }
  } finally {
    await home.dispose()
  }
}

export function apply(ctx) {
  if (!report || !process.env.DECK_WORK_ROOT) throw new Error('Missing test configuration')
  const timer = setTimeout(async () => {
    try {
      await test(ctx)
      await record('PASS')
      process.exit(0)
    } catch (error) {
      await record('FAIL ' + String(error.stack).slice(0, 820))
      process.exit(1)
    }
  }, 600)
  ctx.on('dispose', () => clearTimeout(timer))
}
