import * as McpClient from '/opt/deck-harness/node_modules/@deepseek-ai/dsh-mcp-client/lib/index.js'

export const name = 'deck-settings-sessions'
export const inject = ['agents']

export function apply(ctx) {
  const url = process.env.DECK_SETTINGS_MCP_URL
  const Authorization = process.env.DECK_SETTINGS_MCP_AUTH
  if (!url || !Authorization) return
  ctx.on('agent/created', async ({ agent }) => {
    if (agent.session.header.origin === 'subagent' ||
        !/^[a-zA-Z0-9_-]{1,128}$/.test(agent.session.id)) return
    const headers = { Authorization, 'X-Deck-Session': agent.session.id }
    const config = McpClient.Config({
      serverName: 'deck_settings',
      transport: 'streamable-http',
      url,
      headers,
      startupTimeoutMs: 5_000,
      failOnStartupError: false,
    })
    return agent.ctx.plugin(McpClient, { ...config, headers })
  })
}
