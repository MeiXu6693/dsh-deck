// Official DSH Web grants a browser login. Android keeps that login in the
// site's WebView profile, never in the controller or the saved host directory.
const bridge = 'dsh-deck-bridge'
const credential = /^[a-zA-Z0-9_-]{43}$/
export function officialAddress(input, manual = false) {
  if (typeof input !== 'string') return
  const text = input.trim()
  if (/^http:\/\//i.test(text)) throw Error('https')
  if (!/^https:\/\//i.test(text)) return
  if (text.startsWith('https://dsh.r2049.cn/pair#v1.')) return
  const invalid = () => { throw Error('invalid') }
  if (text.length > 2331 || /[\\\s\p{Cc}\p{Cf}]/u.test(text) ||
      /%(?:2f|5c|00|0a|0d)/i.test(text) || /\/(?:\.|%2e){1,2}(?:\/|[?#]|$)/i.test(text)) invalid()
  let url
  try { url = new URL(text) } catch { invalid() }
  if (url.username || url.password || !url.hostname || url.hostname === 'remote.deck.invalid' ||
      text.slice(8).split(/[/?#]/)[0].includes('@') || text.startsWith('https:///')) invalid()
  let ticket, token
  if (url.search === '?login=qr' && credential.test(url.hash.slice(1))) {
    ticket = url.hash.slice(1)
  } else if (url.search.startsWith('?token=') && credential.test(url.search.slice(7)) && !text.includes('#')) {
    token = url.search.slice(7)
  } else if (!manual || /[?#]/.test(text)) invalid()
  url.hash = url.search = ''
  if (!url.pathname.endsWith('/')) url.pathname += '/'
  return { root: url.href, name: url.host, ticket, token }
}

export function siteFor(login, address) {
  const root = address.root
  return login?.sites?.find(site => site.root === root) || {
    deviceId: 'web-' + crypto.randomUUID(), membershipId: root,
    root, name: address.name, official: true,
  }
}

// RPC goes through the signed-in profile to the same HTTPS mount as the Web
// app. The native side builds the path and only permits the Android Use bundle.
export class OfficialConnection {
  constructor(native, binding, signal) {
    this.native = native
    this.binding = binding
    this.signal = signal
  }

  async invoke(method, args, handle) {
    this.signal.throwIfAborted()
    const response = await this.native('official.request', { binding: this.binding, method, args, handle })
    this.signal.throwIfAborted()
    if (response?.status !== 200) throw Object.assign(Error('DSH request failed'), { status: response?.status })
    return response.value
  }

  async plugin(method, args) {
    const result = await this.invoke(method, args)
    if (!result?.ok) throw result?.error || Error('manager')
    if (result.value?.ok === false) throw result.value.error || Error('manager')
    return result.value?.ok === true ? result.value.value : result.value
  }

  async setup(enabled, dev) {
    const inventory = async () => (await this.plugin('listBundles', {})).find(row => row.name === bridge)
    const row = await inventory()
    if (row?.enabled && row.installed && !row.error) return 'ready'
    let result
    if (row?.installed && row.availability !== 'missing') {
      if (row.error || !enabled) return 'changed'
      result = await this.plugin('setBundleEnabled', { name: bridge, enabled: true })
    } else {
      if (enabled) return 'changed'
      const spec = dev ? bridge + '@dev' : bridge
      const inspected = await this.plugin('inspect', { spec })
      if (inspected?.status !== 'accepted' || inspected.kind !== 'registry' || inspected.bundle === false) return 'unavailable'
      result = await this.plugin('installBundle', { spec, options: { requestId: crypto.randomUUID(), enabled: true } })
    }
    if (result?.application === 'cancelled') return 'cancelled'
    if (result?.application === 'restart-required') return 'restart'
    if (result?.error || result?.application === 'failed') return 'failed'
    const after = await inventory()
    return after?.installed && after.enabled && !after.error ? 'ready' : 'unverified'
  }

  async supportsPhone() {
    try { return await this.invoke('phone', { op: 'probe' }, crypto.randomUUID()) === 'phone.v1' }
    catch (e) {
      if (e.status === 404 || e.status === 405) return false
      throw e
    }
  }

  // Same newline-delimited frames as Remote's plugin stream. Poll requests
  // carry no credentials or authority beyond the DSH browser login.
  async openPhone(signal) {
    const handle = crypto.randomUUID()
    const send = (op, args) => this.invoke('phone', { op, ...args }, handle)
    signal.throwIfAborted()
    await send('open')
    const close = () => { void send('close').catch(() => {}) }
    if (signal.aborted) { close(); signal.throwIfAborted() }
    signal.addEventListener('abort', close, { once: true })
    return {
      async read() {
        while (!signal.aborted) {
          const data = await send('read')
          if (signal.aborted) return null
          if (typeof data !== 'string') throw Error('Invalid stream reply')
          if (data) return new TextEncoder().encode(data)
        }
        return null
      },
      async write(bytes) {
        const line = new TextDecoder('utf-8', { fatal: true }).decode(bytes)
        for (let start = 0; start < line.length;) {
          signal.throwIfAborted()
          let end = Math.min(start + 256 * 1024, line.length)
          if (/[\uD800-\uDBFF]/.test(line[end - 1])) end--
          await send('write', { data: line.slice(start, end), more: end < line.length })
          start = end
        }
      },
    }
  }
}
