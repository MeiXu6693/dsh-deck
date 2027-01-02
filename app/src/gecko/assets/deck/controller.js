// Packaged extension page, unavailable to websites. It accepts typed actions only.
(() => {
  if (window !== window.top || location.href !== browser.runtime.getURL('deck/controller.html')) return
  const port = browser.runtime.connectNative('deck')
  port.onMessage.addListener(message => {
    if (message.op === 'prepare') {
      browser.runtime.sendMessage(message).then(ok => {
        if (ok === true) port.postMessage({ op: 'prepared' })
      })
    } else if (message.op === 'start' && message.names.includes('DeckRemote') && !window.DeckRemote) {
      window.DeckRemote = {
        postMessage(data) { port.postMessage({ op: 'message', name: 'DeckRemote', data }) }
      }
      const script = document.createElement('script')
      script.src = browser.runtime.getURL('remote/app.js')
      script.onload = () => port.postMessage({ op: 'ready' })
      document.head.appendChild(script)
    } else if (message.op === 'reply' && message.name === 'DeckRemote') {
      window.DeckRemote.onmessage?.({ data: message.data })
    } else if (message.op === 'action') {
      window.dispatchEvent(new CustomEvent('deck-action', { detail: message.data }))
    }
  })
  window.addEventListener('pagehide', () => port.disconnect(), { once: true })
})()
