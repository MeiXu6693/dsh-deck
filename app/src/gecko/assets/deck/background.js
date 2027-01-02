// Only the packaged start page may register a remote tab. No grant, login URL or
// browsing data is stored here. All other tabs use Gecko's normal networking.
const routes = new Map()
const controller = browser.runtime.getURL('deck/controller.html')
browser.tabs.onRemoved.addListener(tab => routes.delete(tab))
browser.runtime.onMessage.addListener((message, sender) => {
  if (!sender.tab || sender.frameId !== 0) return
  const id = sender.tab.id
  if (message.op === 'prepare' && sender.url === controller && !routes.has(id)) {
    const root = new URL(message.root)
    if (root.protocol !== 'https:' || root.username || root.password || root.search || root.hash ||
        !root.pathname.endsWith('/') || !/^[0-9a-f-]{36}$/.test(message.marker)) return
    routes.set(id, { root, login: !message.relay, marker: message.marker,
      bootstrap: message.relay ? root.origin + '/__remote/session-bootstrap' : null })
    return Promise.resolve(true)
  }
  const route = routes.get(id)
  if (route?.bootstrap && sender.url === route.bootstrap && message.op === 'bootstrap') {
    if (!route.plain) return
    route.plain = false
    return Promise.resolve(route.marker)
  }
  if (!route || sender.url.split('#')[0] !== route.root.href) return
  if (message.op === 'signedIn') route.login = false
  if (message.op === 'status') return Promise.resolve(route.status || 0)
})

// Gecko has no WebViewClient interceptor. Guard subresources, too, including redirects.
const filter = { urls: ['https://*/*', 'http://*/*', 'wss://*/*', 'ws://*/*'] }
browser.webRequest.onBeforeRequest.addListener(request => {
  const route = routes.get(request.tabId)
  if (!route) return
  const target = new URL(request.url)
  if (target.protocol === 'wss:') target.protocol = 'https:'
  if (target.protocol !== 'https:' || target.username || target.password ||
      target.hostname === 'remote.deck.invalid') return { cancel: true }
  if (!route.login && (target.origin !== route.root.origin ||
      !target.pathname.startsWith(route.root.pathname) || /%(?:00|0a|0d|2f|5c)/i.test(target.pathname))) {
    return { cancel: true }
  }
  if (request.url !== route.bootstrap) return
  if (request.type !== 'main_frame' || request.method !== 'GET' || route.used) return { cancel: true }
  route.used = true
  route.requestId = request.requestId
}, filter, ['blocking'])

browser.webRequest.onHeadersReceived.addListener(request => {
  const route = routes.get(request.tabId)
  if (!route || request.type !== 'main_frame') return
  route.status = request.statusCode
  if (request.url !== route.bootstrap) return
  // Gecko can bypass response stream filters on HTTP errors. Require an inert
  // text document and an acknowledgement from its isolated top-level script.
  if (!route.used || request.requestId !== route.requestId ||
      ![200, 400, 401, 403, 404, 405].includes(request.statusCode)) return { cancel: true }
  route.plain = true
  return { responseHeaders: [
    ...request.responseHeaders.filter(h => /^(transfer-encoding|content-length|content-encoding)$/i.test(h.name)),
    { name: 'Content-Type', value: 'text/plain; charset=utf-8' },
    { name: 'X-Content-Type-Options', value: 'nosniff' },
    { name: 'Cache-Control', value: 'no-store' },
    { name: 'Referrer-Policy', value: 'same-origin' },
    { name: 'Content-Security-Policy', value: "default-src 'none'; base-uri 'none'; form-action 'self'" }
  ] }
}, filter, ['blocking', 'responseHeaders'])

// Ask the same native proxy policy as the rest of Deck, without sending a URL.
// Undefined leaves the platform's network settings intact when there is no override.
browser.proxy.onRequest.addListener(async request => {
  const host = new URL(request.url).hostname
  if (host === '127.0.0.1' || host === 'localhost' || host === '[::1]') return
  const rule = await browser.runtime.sendNativeMessage('deckProxy', { host })
  return rule?.type ? rule : undefined
}, filter)
