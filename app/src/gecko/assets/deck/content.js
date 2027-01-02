// Isolated extension world. Only Android supplies scripts. Never evaluate a page message here.
(() => {
  if (window !== window.top) return
  const page = window.wrappedJSObject
  const run = page.eval
  const ask = window.prompt.bind(window)
  const channels = new Map()
  const port = browser.runtime.connectNative('deck')
  let active = true
  function send(message) {
    if (active) port.postMessage(message)
  }
  function close() {
    if (!active) return
    active = false
    channels.clear()
    port.disconnect()
  }
  window.addEventListener('pagehide', close, { once: true })
  port.onDisconnect.addListener(close)

  function channel(name) {
    const target = cloneInto({}, page)
    target.postMessage = exportFunction(data => {
      if (typeof data === 'string' && data.length <= 5 * 1024 * 1024) {
        send({ op: 'message', name, data })
      }
    }, page)
    // Xray wrappers hide callable properties assigned by the page. Only unwrap this
    // page-owned receiver, and only pass a cloned string payload back to its callback.
    channels.set(name, target.wrappedJSObject)
    page[name] = target
  }

  function installBridge({ name, token, methods }) {
    // Only the local Deck document gets this object. Keep the per-document nonce in
    // this closure. A page prompt or a postMessage cannot invoke a native method.
    const target = cloneInto({}, page)
    for (const method of methods) {
      target[method] = exportFunction((...args) => {
        if (!active || args.some(v => !['string', 'number', 'boolean'].includes(typeof v))) return null
        const value = ask(token, JSON.stringify([method, ...args]))
        return value === null ? null : JSON.parse(value)[0]
      }, page)
    }
    page[name] = target
  }

  function evaluate(script, id) {
    let data = 'null'
    try {
      // Call the original page-realm evaluator, never the extension's eval.
      const value = Reflect.apply(run, page, [script])
      if (id) data = JSON.stringify(value) ?? 'null'
    } catch {
      send({ op: 'error', kind: 'Error' })
    }
    if (id) send({ op: 'result', id, data })
  }
  window.addEventListener('error', e => {
    if (e.isTrusted && e instanceof ErrorEvent) {
      send({ op: 'error', kind: String(e.message).split(':', 1)[0].slice(0, 24), line: e.lineno })
    }
  })
  port.onMessage.addListener(message => {
    if (!active) return
    switch (message.op) {
      case 'start':
        for (const name of message.names) channel(name)
        if (message.bridge) installBridge(message.bridge)
        for (const script of message.scripts) evaluate(script, 0)
        if (message.remote) {
          browser.runtime.sendMessage({ op: 'status' }).then(status => send({ op: 'ready', status }))
        } else send({ op: 'ready' })
        break
      case 'signedIn':
        browser.runtime.sendMessage({ op: 'signedIn' })
        break
      case 'bootstrap': {
        if (document.contentType !== 'text/plain') return
        const submit = async () => {
          document.body.replaceChildren()
          const marker = await browser.runtime.sendMessage({ op: 'bootstrap' })
          if (active && marker) send({ op: 'handoff', marker })
        }
        if (document.readyState === 'loading') {
          document.addEventListener('DOMContentLoaded', submit, { once: true })
        } else submit()
        break
      }
      case 'grant': {
        if (location.protocol !== 'https:' || location.pathname !== '/__remote/session-bootstrap' ||
            !/^[a-zA-Z0-9_-]{43}$/.test(message.value)) return
        const form = document.createElement('form')
        form.method = 'post'
        form.action = location.origin + '/__remote/session'
        const input = document.createElement('input')
        input.type = 'hidden'
        input.name = 'browserGrant'
        input.value = message.value
        form.appendChild(input)
        document.body.appendChild(form)
        form.submit()
        input.value = ''
        break
      }
      case 'evaluate':
        evaluate(message.script, message.id)
        break
      case 'reply': {
        const target = channels.get(message.name)
        const receive = target?.onmessage
        if (typeof receive === 'function') Reflect.apply(receive, target, [cloneInto({ data: message.data }, page)])
        break
      }
    }
  })
})()
