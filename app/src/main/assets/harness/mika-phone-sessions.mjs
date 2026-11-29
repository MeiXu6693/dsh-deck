import * as McpClient from '/opt/mika-harness/node_modules/@deepseek-ai/dsh-mcp-client/lib/index.js'

export const name = 'mika-phone-sessions'
export const inject = ['agents']

export function apply(ctx) {
  ctx.on('agent/created', async ({ agent }) => {
    if (agent.session.header.origin === 'subagent') return
    const servers = [
      ['mika_phone', process.env.MIKA_PHONE_MCP_URL, process.env.MIKA_PHONE_MCP_AUTH],
      ['mika_settings', process.env.MIKA_SETTINGS_MCP_URL, process.env.MIKA_SETTINGS_MCP_AUTH],
    ]
    await Promise.all(servers.filter(([, url, auth]) => url && auth).map(([serverName, url, Authorization]) => {
      const headers = { Authorization, 'X-Mika-Session': agent.session.id }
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
