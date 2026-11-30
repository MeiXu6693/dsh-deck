// Debug-only: ensure the OpenCode Go provider receives the x-opencode-session header.
// Loaded from the debug WebVerify profile patch; unused by the product profiles.
export const name = 'deck-opencode-session-debug'

const SESSION_LIMIT = 128

export function apply(ctx) {
  ctx.on('llm-pi-ai/request-headers', (request, headers, next) => {
    if (request.provider !== 'opencode-go') return next()
    const baseURL = String(request.baseURL || "")
    if (!baseURL.startsWith('https://opencode.ai/')) throw new Error('Unexpected OpenCode Go API endpoint: ' + baseURL)
    headers.set('User-Agent', 'Deck-Harness/1')
    const raw = request.sessionId
    if (raw !== undefined && raw !== null) {
      const id = String(raw)
      if (!/^[a-zA-Z0-9_-]{1,128}$/.test(id)) throw new Error('Invalid OpenCode Go session identifier')
      headers.set('x-opencode-session', id)
    }
    return next()
  })
}