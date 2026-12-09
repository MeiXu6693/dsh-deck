import * as McpClient from '/opt/deck-harness/node_modules/@deepseek-ai/dsh-mcp-client/lib/index.js'

export const name = 'deck-phone-sessions'
export const inject = ['agents']

const HOST_ID = /^[0-9a-f]{16,64}$/
const SESSION_ID = /^[a-zA-Z0-9_-]{1,128}$/

/**
 * One MCP client per DSH agent, so every phone call carries the session that asked for it.
 *
 * SDK profile: X-Deck-Session is the DSH session id that Android itself created.
 * Web profile: Android binds a workspace/turn to each DSH session. The host prefixes
 * the id with DECK_WEB_HOST_ID so Android can refuse sessions from an unregistered host
 * instead of falling back to whichever phone turn happens to be current.
 */
export function apply(ctx) {
  const webBinding = process.env.DECK_WEB_PHONE_BINDING === '1'
  const webHost = process.env.DECK_WEB_HOST_ID
  if (webBinding && !HOST_ID.test(webHost ?? '')) {
    throw new Error('deck-phone-sessions: DECK_WEB_PHONE_BINDING=1 requires a valid DECK_WEB_HOST_ID')
  }
  if (webBinding) {
    const tasks = new Map()
    const outgoing = new Map()
    function publish(sessionId, task, active) {
      const url = process.env.DECK_PHONE_MCP_URL
      const authorization = process.env.DECK_PHONE_MCP_AUTH
      if (!url || !authorization || !SESSION_ID.test(sessionId)) return
      const previous = outgoing.get(sessionId) ?? Promise.resolve()
      const pending = previous.then(async () => {
        const response = await fetch(url, {
          method: 'POST',
          headers: {
            Authorization: authorization,
            'X-Deck-Session': `${webHost}.${sessionId}`,
            'Content-Type': 'application/json',
          },
          body: JSON.stringify({ jsonrpc: '2.0', method: 'notifications/deck-phone-task', params: { task, active } }),
          signal: AbortSignal.timeout(5000),
        })
        await response.body?.cancel()
      }).catch(() => ctx.logger.warn('deck-phone-sessions: Android task notification failed'))
      outgoing.set(sessionId, pending)
      void pending.finally(() => { if (outgoing.get(sessionId) === pending) outgoing.delete(sessionId) })
    }
    ctx.on('session/event', (session, event) => {
      if (event.type === 'user/message' && typeof event.data.id === 'string') {
        const task = (event.data.source?.kind === 'user' ? 'u.' : 's.') + event.data.id
        tasks.set(session.id, task)
        publish(session.id, task, true)
      } else if (event.type === 'turn/end') {
        const task = tasks.get(session.id)
        if (task) publish(session.id, task, false)
        tasks.delete(session.id)
      }
    })
    ctx.on('session/disposed', (session) => {
      const task = tasks.get(session.id)
      if (task) publish(session.id, task, false)
      tasks.delete(session.id)
    })
  }
  ctx.on('agent/created', async ({ agent }) => {
    if (agent.session.header.origin === 'subagent') return
    const sessionId = agent.session.id
    if (!SESSION_ID.test(sessionId)) {
      ctx.logger.warn('deck-phone-sessions: refusing a DSH session id that cannot be bound')
      return
    }
    const session = webBinding ? `${webHost}.${sessionId}` : sessionId
    const cwd = agent.session.header.cwd
    const servers = [
      ['deck_phone', process.env.DECK_PHONE_MCP_URL, process.env.DECK_PHONE_MCP_AUTH],
      ['deck_settings', process.env.DECK_SETTINGS_MCP_URL, process.env.DECK_SETTINGS_MCP_AUTH],
    ]
    await Promise.all(servers.filter(([, url, auth]) => url && auth).map(([serverName, url, Authorization]) => {
      const headers = { Authorization, 'X-Deck-Session': session }
      if (webBinding && typeof cwd === 'string' && cwd.startsWith('/')) headers['X-Deck-Cwd'] = cwd
      const config = McpClient.Config({
        serverName,
        transport: 'streamable-http',
        url,
        headers,
        startupTimeoutMs: 5_000,
        ...(serverName === 'deck_phone' ? { toolCallTimeoutMs: 17 * 60_000 } : {}),
        failOnStartupError: false,
      })
      // 直接把校验后的配置交给 MCP 客户端：{ ...config } 展开会丢掉 toolCallTimeoutMs 之类的字段，
      // 结果退化成默认 120 秒超时，授权等待还没结束调用就被打断了。
      return agent.ctx.plugin(McpClient, config)
    }))
  })
}
