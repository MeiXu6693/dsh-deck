export const name = 'deck-opencode-headers'

export function apply(ctx) {
  const key = process.env.OPENCODE_API_KEY
  if (key !== undefined && !/^[!-~]+$/.test(key)) throw new Error('Invalid OpenCode Go API key format')

  ctx.on('llm-pi-ai/request-headers', (request, headers, next) => {
    if (request.provider !== 'opencode-go') return next()
    const endpoint = new URL(request.baseURL)
    // The Go console accepts both the ACP-era inference path and the newer zen path;
    // a request without x-opencode-session is answered with 400 MissingSessionID.
    const acceptedPaths = new Set(['/inference/go/openai/v1', '/zen/go/v1'])
    const pathname = endpoint.pathname.replace(/\/+$/, '')
    if (endpoint.origin !== 'https://opencode.ai' || endpoint.username || endpoint.password ||
        !acceptedPaths.has(pathname)) {
      throw new Error('Unexpected OpenCode Go API endpoint')
    }
    headers.set('User-Agent', 'Deck-Harness/1')
    const rawSession = request.sessionId ?? request.agent?.session?.header?.id
    const sessionId = rawSession === undefined || rawSession === null ? 'deck-' + process.pid : String(rawSession)
    if (!/^[a-zA-Z0-9_-]{1,128}$/.test(sessionId)) throw new Error('Invalid OpenCode Go session identifier')
    headers.set('x-opencode-session', sessionId)
    return next()
  })
}
