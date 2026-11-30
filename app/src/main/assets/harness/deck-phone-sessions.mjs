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
        failOnStartupError: false,
      })
      return agent.ctx.plugin(McpClient, { ...config, headers })
    }))
  })
}