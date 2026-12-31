// Injected at document start for the active WebView origin only.
(() => {
  if (window !== window.top || !window.DeckDevicePanelPort) return
  const port = window.DeckDevicePanelPort
  const post = port.postMessage.bind(port)
  const now = performance.now.bind(performance)
  const send = (id, action, data) => {
    const raw = '__DECK_PANEL_KEY__' + JSON.stringify({ id, action, data })
    if (raw.length > 160000) throw new Error('反馈内容过长，请缩短描述或取消附加 DSH 配置摘要。')
    post(raw)
  }
  const pending = new Map()
  let sequence = 0
  let clicked = -Infinity

  // Bounded to this main document. Never forward raw errors, URLs, function
  // names, console arguments or form values. Native checks the grammar too.
  const webErrors = []
  const types = new Set(['TypeError', 'RangeError', 'ReferenceError', 'SyntaxError',
    'URIError', 'EvalError', 'AggregateError', 'DOMException'])
  function sourceOf(raw) {
    if (!raw) return 'unknown'
    if (raw.includes('ui-settings-models')) return 'models'
    if (raw.includes('dsh-deck-bridge')) return 'deck'
    if (raw.includes('/plugins/')) return 'plugin'
    if (raw.includes('/assets/')) return 'asset'
    return 'unknown'
  }
  function section() {
    const panel = window.document?.querySelector('[data-shortcut-modal="settings"]')
    const selected = panel?.querySelector('nav button[aria-current="true"]')
    if (panel?.querySelector('[data-slot="settings.section"] [data-slot-item="models"]') ||
        /^(模型|模型设置|Models|モデル|Modelos|Modèles|Modelle|Модели)$/i.test(selected?.textContent.trim() || '') ||
        /settings[/?&=].*\bmodels\b/i.test(window.location?.hash || '')) return 'models'
    if (panel?.querySelector('[data-deck-settings]')) return 'deck'
    return panel ? 'settings' : 'other'
  }
  function record(kind, error, event) {
    try {
      const type = types.has(error?.name) ? error.name : 'Error'
      const message = String(error?.message || event?.message || '').slice(0, 480)
      const react = /Minified React error #(\d{1,4})/.exec(message)
      const reason = react ? 'react-' + react[1]
        : /Cannot read propert/.test(message) ? 'property'
        : /is not a function/.test(message) ? 'call'
        : /is not iterable/.test(message) ? 'iterate'
        : /is not defined/.test(message) ? 'undefined'
        : /Maximum call stack/.test(message) ? 'recursion'
        : /Invalid hook call|Rendered (more|fewer) hooks/.test(message) ? 'hooks'
        : /JSON|Unexpected token/.test(message) ? 'parse' : 'unknown'
      const frames = []
      for (const line of String(error?.stack || '').slice(0, 4096).split('\n').slice(1, 12)) {
        const at = /:(\d{1,7}):(\d{1,7})\)?$/.exec(line)
        if (at) frames.push(sourceOf(line) + ':' + at[1] + ':' + at[2])
        if (frames.length === 4) break
      }
      if (!frames.length) {
        const file = event?.filename || event?.target?.src || event?.target?.href
        frames.push(sourceOf(file) + ':' + (event?.lineno || 0) + ':' + (event?.colno || 0))
      }
      const page = frames.some(f => f.startsWith('models:')) ? 'models' : section()
      const entry = [kind, page, type, reason, frames.join('>')].join(' ')
      if (webErrors[webErrors.length - 1]?.entry === entry) return
      webErrors.push({ entry, ms: Math.round(now()) })
      if (webErrors.length > 24) webErrors.shift()
    } catch { /* Reporting must never break the page. */ }
  }
  window.addEventListener('error', e => {
    if (e.target === window) record('script', e.error, e)
    else if (e.target?.tagName === 'SCRIPT' || e.target?.tagName === 'LINK') record('resource', null, e)
  }, true)
  window.addEventListener('unhandledrejection', e => record('promise', e.reason))
  // React error boundaries can consume the exception before window.onerror.
  if (typeof window.console?.error === 'function' && !Object.isFrozen(window.console)) {
    const original = window.console.error
    const reportError = function (...args) {
      try {
        const error = args.find(arg => arg instanceof Error)
        if (error) record('console', error)
        else if (typeof args[0] === 'string' && /React error|component stack|error boundary/i.test(args[0])) {
          record('console', null, { message: args[0] })
        }
      } catch {}
      return original.apply(this, args)
    }
    try { window.console.error = reportError } catch {}
  }

  // A settings slot can fail silently. Check once after navigation without
  // scanning other pages, reading model values or keeping an observer alive.
  let checkSection
  window.addEventListener('click', event => {
    if (!event.isTrusted) return
    clicked = now()
    if (!event.target?.closest?.('[data-shortcut-modal="settings"] nav button')) return
    clearTimeout(checkSection)
    checkSection = setTimeout(() => {
      if (section() !== 'models') return
      const panel = window.document.querySelector('[data-shortcut-modal="settings"]')
      const content = panel?.querySelector('[data-slot="settings.section.view"]') || panel?.lastElementChild
      if (content?.querySelector('[data-slot-error]')) record('boundary')
      else if (content && !content.querySelector('h2, p, button, input, [role="alert"]')) record('blank')
    }, 1500)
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
    configSource: '__DECK_CONFIG_SOURCE__',
    request(action, data = {}) {
      if (action !== 'discard') {
        if (now() - clicked > 1500) return Promise.reject(new Error('请重新点击操作'))
        clicked = -Infinity
      }
      if (action === 'submit' && data.appLogs === true && webErrors.length) {
        data = { ...data, webErrors: webErrors.map(({ entry, ms }) => ({ entry, ms })) }
      }
      const id = ++sequence
      return new Promise((resolve, reject) => {
        pending.set(id, { resolve, reject, session: action === 'submit' ? data.session : '' })
        try { send(id, action, data) } catch (error) { pending.delete(id); reject(error) }
      })
    },
  })
})()
