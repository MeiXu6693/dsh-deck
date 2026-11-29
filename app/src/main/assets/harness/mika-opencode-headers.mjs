export const name = 'mika-opencode-headers'

export function apply(ctx) {
  const key = process.env.OPENCODE_API_KEY
  if (key !== undefined && !/^[!-~]+$/.test(key)) throw new Error('Invalid OpenCode Go API key format')

  ctx.on('llm-pi-ai/request-headers', (request, headers, next) => {
    if (request.provider !== 'opencode-go') return next()
    const endpoint = new URL(request.baseURL)
    if (endpoint.origin !== 'https://opencode.ai' || endpoint.username || endpoint.password ||
        endpoint.pathname !== '/inference/go/openai/v1') {
      throw new Error('Unexpected OpenCode Go API endpoint')
    }
    headers.set('User-Agent', 'Mika-Harness/1')
    if (request.sessionId !== undefined) {
      const sessionId = String(request.sessionId)
      if (!/^[a-zA-Z0-9_-]{1,128}$/.test(sessionId)) throw new Error('Invalid OpenCode Go session identifier')
      headers.set('x-opencode-session', sessionId)
    }
    return next()
  })
}
