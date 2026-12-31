// Only the immutable top-level controller loads the client. The Android framework
// can transfer a main-frame port even when the provider lacks AndroidX listeners.
(() => {
  if (window !== window.top || location.href !== 'https://remote.deck.invalid/index.html') return
  function start() {
    // esbuild lowers syntax, but these APIs used by the bundled client arrived
    // later. This document never hosts third-party pages or user scripts.
    function provide(target, name, value) {
      if (typeof target[name] !== 'function') Object.defineProperty(target, name, {
        value, configurable: true, writable: true,
      })
    }
    provide(crypto, 'randomUUID', () => {
      const bytes = crypto.getRandomValues(new Uint8Array(16))
      bytes[6] = (bytes[6] & 15) | 64
      bytes[8] = (bytes[8] & 63) | 128
      const s = Array.from(bytes, n => n.toString(16).padStart(2, '0')).join('')
      return [s.slice(0, 8), s.slice(8, 12), s.slice(12, 16), s.slice(16, 20), s.slice(20)].join('-')
    })
    provide(AbortSignal.prototype, 'throwIfAborted', function () {
      if (this.aborted) throw 'reason' in this ? this.reason : new DOMException('Aborted', 'AbortError')
    })
    provide(Object, 'hasOwn', (obj, key) => Object.prototype.hasOwnProperty.call(obj, key))
    provide(String.prototype, 'at', function (index) {
      const i = Math.trunc(index) || 0
      return this[i < 0 ? this.length + i : i]
    })
    // The upstream base64url helpers replace literal characters only.
    provide(String.prototype, 'replaceAll', function (from, to) {
      return this.split(from).join(to)
    })
    const script = document.createElement('script')
    script.src = 'app.js'
    document.head.appendChild(script)
  }
  if (window.DeckRemote) return start()
  window.addEventListener('message', function connect(event) {
    if (!event.isTrusted || event.data !== 'DeckRemote' || event.ports.length !== 1) return
    window.removeEventListener('message', connect)
    window.DeckRemote = event.ports[0]
    start()
  })
})()
