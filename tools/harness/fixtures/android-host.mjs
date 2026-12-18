// Only mounted by the isolated test host. DSH itself supplies the policy,
// tool definitions, permission middleware, PTY registry and session state.
import assert from 'node:assert/strict'
import { randomUUID } from 'node:crypto'
import { appendFile, mkdir, readFile, realpath, symlink, writeFile } from 'node:fs/promises'
import { join } from 'node:path'

export const name = 'deck-sandbox-fixture'
export const inject = ['agents', 'agentPresets', 'sessions', 'sandboxPolicy', 'tools', 'subprocess']

const report = process.env.DECK_TEST_REPORT
const device = process.env.DECK_TEST_DEVICE === '1'
const record = message => appendFile(report, message + '\n')

async function test(ctx) {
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
  let answer = 'allowed-once'
  let number = 0
  const approval = agent.ctx.get('approval')
  const original = approval.request
  const policy = () => ctx.sandboxPolicy.resolve({ session: agent.session })
  const outside = join(other, id + '.txt')
  const grant = { sandbox_permissions: 'danger-full-access', justification: '导出这一个测试文件' }
  const bash = command => ({ description: 'fixture', command })
  const call = async (name, args, expectedError) => {
    const { results } = await agent.ctx.tools.execute({
      calls: [{ type: 'tool-call', id: 'check-' + (++number), name, arguments: JSON.stringify(args) }],
      signal: AbortSignal.timeout(12_000), agent,
    })
    const result = results[0].result
    const text = result.content.map(item => item.text ?? '').join('')
    if (expectedError) {
      assert.equal(result.isError, true, name + ' unexpectedly succeeded')
      assert.match(text, expectedError)
    } else assert.equal(result.isError, false, name + ': ' + text.slice(0, 380))
    await record(`ok ${number} ${name}${expectedError ? ' denied' : ''}`)
    return { text, value: result.value }
  }
  try {
    await ctx.sessions.flush(agent.session)
    assert.equal(policy().workspaceRoot, cwd)
    assert.equal(policy().mode, 'workspace-write')
    approval.request = async request => {
      approvals.push(request.reason)
      assert.match(request.reason, /仅本次，目标/)
      assert.match(request.reason, /导出这一个测试文件/)
      if (request.reason.includes(outside)) assert.equal(await readFile(outside, 'utf8'), 'original')
      return answer
    }
    const status = await agent.ctx.get('commands').execute(agent, '/deck-sandbox', [], AbortSignal.timeout(15_000))
    assert.equal(status?.result.kind, 'success', status?.result.text)
    assert.ok(status.result.text.includes(cwd))
    assert.match(status.result.text, /partial/)
    await record('ok diagnostics')
    const marker = 'deck-fixture-' + id
    await writeFile(outside, 'original')
    await symlink(outside, join(cwd, id + '.link'))
    await call('write', { file_path: 'local.txt', content: marker })
    assert.ok((await call('read', { file_path: 'local.txt' })).text.includes(marker))
    await call('read', { file_path: outside }, /sandbox/)
    await call('read', { file_path: id + '.link' }, /sandbox/)
    await call('grep', { pattern: 'original', path: other }, /sandbox/)
    assert.match((await call('glob', { pattern: '*.txt' })).text, /local\.txt/)
    const echo = await call('bash', bash('pwd; cat local.txt'))
    if (device) {
      assert.ok(echo.text.includes(cwd), echo.text)
      assert.ok(echo.text.includes(marker), echo.text)
    } else assert.match(echo.text, /transport-ok/)
    const write = { file_path: outside, content: 'written once' }
    await call('write', write, /sandbox/)
    answer = 'rejected'
    await call('write', { ...write, ...grant }, /用户拒绝/)
    assert.equal(await readFile(outside, 'utf8'), 'original')
    answer = 'allowed-once'
    await call('write', { ...write, ...grant })
    assert.equal(await readFile(outside, 'utf8'), 'written once')
    await call('write', write, /sandbox/)
    assert.equal(approvals.length, 2)
    assert.ok(approvals.every(reason => reason.includes(outside)))
    assert.equal(policy().mode, 'workspace-write')
    const exportFile = { file_path: '/sdcard/Download/fixture.txt', content: 'fixture' }
    await call('write', exportFile, /justification/)
    answer = 'rejected'
    await call('write', { ...exportFile, ...grant }, /用户拒绝/)
    await call('bash', { ...bash('apt-get install curl'), ...grant }, /用户拒绝/)
    assert.ok(approvals.at(-1).includes('/usr/bin/apt-get'))
    answer = 'allowed-once'
    if (!device) {
      await call('write', { ...exportFile, ...grant })
      await call('write', exportFile, /justification/)
      await call('bash', { ...bash('apt-get install curl'), ...grant })
      await call('bash', { ...bash('echo ok > /sdcard/Download/output.txt'), ...grant })
      await call('bash', bash('echo hi'))
    } else {
      await call('bash', { ...bash('echo ok > once'), workdir: other, ...grant })
      assert.equal(await readFile(join(other, 'once'), 'utf8'), 'ok\n')
      await call('bash', { ...bash('echo no > once'), workdir: other }, /workdir|outside/)
      assert.equal(await readFile(join(other, 'once'), 'utf8'), 'ok\n')
    }
    const terminal = await call('terminal_open', { type: 'shell' })
    const sessionId = terminal.value.sessionId
    try {
      if (device) {
        const response = await call('terminal_send', { sessionId, text: 'pwd; git --version; gh --version' })
        for (const needle of [cwd, 'git version ', 'gh version ']) assert.ok(response.text.includes(needle), response.text)
      }
    } finally {
      await call('terminal_close', { sessionId })
    }
    // The Web terminal sidebar goes through spawnTerminal without sandbox.confine.
    const controller = ctx.get('terminalController')
    assert.ok(controller)
    const userTerminal = await controller.create(agent, {
      id: randomUUID(), cols: 80, rows: 24,
    }, AbortSignal.timeout(5000))
    try {
      assert.equal(userTerminal.shell.path, '/bin/bash')
      assert.equal(userTerminal.cwd, cwd)
    } finally {
      await controller.close(agent, userTerminal.id)
    }
    await record('ok sidebar')
  } finally {
    approval.request = original
    await handle.dispose()
  }
}

export function apply(ctx) {
  if (!report || !process.env.DECK_ANDROID_SANDBOX_SOCKET) throw new Error('Missing test configuration')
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
