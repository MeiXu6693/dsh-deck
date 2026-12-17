import { createRequire } from 'node:module'
import { dshModule } from './deck-runtime.mjs'
const McpClient = await dshModule('dsh-mcp-client')
const channel = createRequire(import.meta.url)('./deck-phone-channel.cjs').read?.() ?? null

export const name = 'deck-settings-sessions'
export const inject = ['agents']

export function apply(ctx) {
  const settings = channel?.settings
  const url = settings?.url
  const Authorization = settings?.authorization
  if (typeof url !== 'string' || typeof Authorization !== 'string' || !url || !Authorization) return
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
