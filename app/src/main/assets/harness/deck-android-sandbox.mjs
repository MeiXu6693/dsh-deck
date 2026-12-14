import { configDir, dshModule } from './deck-runtime.mjs'
import { interactive, isBashCommand, isInteractive, openSandboxChannel } from './deck-android-subprocess.mjs'
import { consumeBashGrant, withApproval } from './deck-android-policy.mjs'

const { SandboxProvider, SandboxUnavailableError } = await dshModule('dsh-sandbox')
const { default: LocalSandboxProvider } = await dshModule('dsh-sandbox-local')

export const name = 'deck-android-sandbox'
export const connector = configDir + '/deck-android-subprocess.mjs'
const socketPath = process.env.DECK_ANDROID_SANDBOX_SOCKET ?? ''

export function shellArgv(argv) {
  if (isBashCommand(argv) || isInteractive(argv)) return [...argv]
  // dsh-terminal-bash and the sidebar's shell profile use different arguments.
  if (Array.isArray(argv) && argv.length === 2 && argv[1] === '-i' &&
      ['/bin/bash', 'bash', process.env.SHELL].includes(argv[0]) && typeof argv[0] === 'string') return [...interactive]
  // Any other program the host runs through this provider (git, gh, …) keeps its
  // argv word for word: the sandbox runs it in the same confined Alpine view as
  // bash, with the session workspace bound. Rejecting everything but bash made
  // each new host-side program a separate bug.
  if (Array.isArray(argv) && argv.length > 0 &&
      argv.every((arg) => typeof arg === 'string' && arg.length > 0 && !arg.includes('\u0000'))) {
    return [...argv]
  }
  throw new Error('Deck sandbox [argv] expected a program name and its arguments')
}

export class DeckAndroidSandboxProvider extends SandboxProvider {
  confine(argv, policy, signal) {
    signal?.throwIfAborted()
    const mode = policy.mode
    if (!socketPath) throw new SandboxUnavailableError(mode, 'Deck Android sandbox socket is missing')
    if (!['read-only', 'workspace-write', 'danger-full-access'].includes(mode)) {
      throw new SandboxUnavailableError(mode, 'unknown Android sandbox mode')
    }
    const command = shellArgv(argv)
    // The sandbox provider is also used for plain programs (the Git panel spawns
    // git this way); they run at the session workspace root.
    const request = { v: 1, sessionId: policy.sessionId, root: policy.workspaceRoot, mode, argv: command, cwd: policy.workspaceRoot }
    if (mode === 'danger-full-access') {
      if (!isBashCommand(command)) throw new SandboxUnavailableError(mode, 'terminal sessions cannot retain one-shot permissions')
      request.approvedTarget = consumeBashGrant(policy, command[2])
    }
    if (Buffer.byteLength(JSON.stringify(request)) > 512 * 1024) throw new Error('Deck sandbox command is too large')
    return {
      argv: [process.execPath, connector, Buffer.from(JSON.stringify(request)).toString('base64url')],
      enforcement: 'partial',
      denialSignatures: ['read-only file system', 'operation not permitted', 'permission denied'],
      runnerFailureRules: [{ fatalSignatures: ['deckrun: ', 'abwrap: '] }],
      deck: { socketPath, request },
    }
  }
}

async function describeSandbox(ctx, { agent, signal }) {
  const policy = ctx.sandboxPolicy.resolve({ session: agent.session })
  const root = policy.workspaceRoot
  const output = []
  const channel = openSandboxChannel({
    path: socketPath,
    request: { v: 1, op: 'status', sessionId: policy.sessionId, mode: policy.mode, root, cwd: root },
    onOutput(type, data) { if (type === 'O') output.push(data) },
  })
  const cancel = () => channel.cancel()
  const timer = setTimeout(cancel, 45_000)
  signal.addEventListener('abort', cancel, { once: true })
  try {
    const result = await channel.settled
    signal.throwIfAborted()
    if (result.code !== 0) throw new Error(result.failure ?? 'Android 沙箱未响应，请重新打开本地宿主。')
    const status = JSON.parse(Buffer.concat(output).toString('utf8'))
    return {
      kind: status.ready ? 'success' : 'error',
      text: [
        `会话目录  ${JSON.stringify(root)}`,
        `沙箱根目录  ${JSON.stringify(status.root)}`,
        `工作区权限  ${policy.mode}  ·  联网${status.network ? '已开启' : '已关闭'}`,
        `隔离能力  ${status.detail}`,
        '跨目录写入需要逐次审批。下载目录通过 MediaStore 新建文件。共享存储可能不支持符号链接和 chmod。',
      ].join('\n'),
    }
  } catch (error) {
    return { kind: 'error', text: `会话目录 ${JSON.stringify(root)}\n${error.message}` }
  } finally {
    clearTimeout(timer)
    signal.removeEventListener('abort', cancel)
    channel.cancel()
  }
}

export function apply(ctx) {
  if (!socketPath && process.env.DECK_ANDROID_SANDBOX_ALLOW_LOCAL === '1') {
    ctx.plugin(LocalSandboxProvider)
    return
  }
  ctx.plugin(DeckAndroidSandboxProvider)
  ctx.inject(['commands', 'sandboxPolicy'], scoped => {
    scoped.commands.register({
      definitionId: 'dsh-deck/sandbox',
      name: 'deck-sandbox',
      description: '查看当前会话的工作区、沙箱权限和网络状态',
      handler: invocation => describeSandbox(scoped, invocation),
    })
  })
  ctx.on('tools/execute', (exec, next) => withApproval(ctx, exec, next))
}
