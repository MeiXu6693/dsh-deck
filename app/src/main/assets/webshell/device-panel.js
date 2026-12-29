// Injected at document start for the active WebView origin only.
(() => {
  if (window !== window.top || !window.DeckDevicePanelPort) return
  const port = window.DeckDevicePanelPort
  const post = port.postMessage.bind(port)
  const now = performance.now.bind(performance)
  const send = (id, action, data) => post('__DECK_PANEL_KEY__' + JSON.stringify({ id, action, data }))
  const pending = new Map()
  let sequence = 0
  let clicked = -Infinity
  window.addEventListener('click', event => {
    if (event.isTrusted) clicked = now()
  }, true)

  function release(item) {
    item.stop?.abort()
    if (item.reader) item.reader.cancel().catch(() => {})
    item.chunk = null
  }

  // Fetch on the host that displayed the choice. Keep WebView credentials in
  // WebView. Native pulls one chunk at a time and stops at the first ZIP entry.
  async function pull(item) {
    if (!item.reader) {
      const path = '/api/session.export?sessionId=' + encodeURIComponent(item.session) + '&includeDescendants=false'
      item.stop = new AbortController()
      const response = await fetch(path, {
        credentials: 'same-origin', mode: 'same-origin', redirect: 'error', cache: 'no-store',
        signal: item.stop.signal,
      })
      if (!response.ok || !response.body) throw new Error('export')
      item.reader = response.body.getReader()
    }
    while (!item.chunk?.length) {
      const part = await item.reader.read()
      if (part.done) return ''
      item.chunk = part.value
    }
    const bytes = item.chunk.subarray(0, 48 * 1024)
    item.chunk = item.chunk.subarray(bytes.length)
    let binary = ''
    for (let start = 0; start < bytes.length; start += 4096) {
      binary += String.fromCharCode(...bytes.subarray(start, start + 4096))
    }
    return btoa(binary)
  }

  port.onmessage = async event => {
    const result = JSON.parse(event.data)
    const item = pending.get(result.id)
    if (!item) return
    if (result.pull && item.session) {
      let data
      try { data = await pull(item) } catch { data = '!' }
      if (pending.get(result.id) === item) send(result.id, 'chunk', data)
      return
    }
    release(item)
    if (result.packed) return
    pending.delete(result.id)
    if (result.error) item.reject(new Error(result.error))
    else item.resolve(result.value)
  }

  window.DeckDevicePanel = Object.freeze({
    supportsAppLogs: true,
    request(action, data = {}) {
      if (action !== 'discard') {
        if (now() - clicked > 1500) return Promise.reject(new Error('请重新点击操作'))
        clicked = -Infinity
      }
      const id = ++sequence
      return new Promise((resolve, reject) => {
        pending.set(id, { resolve, reject, session: action === 'submit' ? data.session : '' })
        try { send(id, action, data) } catch (error) { pending.delete(id); reject(error) }
      })
    },
  })
})()
