// Only our packaged page has this AndroidX message port. Never navigate to the host.
let serial = 0
const pending = new Map()
const sockets = new Map()
function post(op, id, args = {}) {
  DeckRemote.postMessage(JSON.stringify({ ...args, op, id }))
}
export function native(op, args) {
  return new Promise((resolve, reject) => {
    const id = ++serial
    pending.set(id, { resolve, reject })
    try { post(op, id, args) } catch (error) { pending.delete(id); reject(error) }
  })
}
DeckRemote.onmessage = ({ data }) => {
  const m = JSON.parse(data)
  if (m.event) {
    sockets.get(m.id)?.emit(m)
    return
  }
  const p = pending.get(m.id)
  if (!p) return
  pending.delete(m.id)
  if (m.error) p.reject(new Error('Native operation unavailable'))
  else p.resolve(m.value)
}

class RemoteSocket {
  static OPEN = 1
  static CONNECTING = 0
  static CLOSING = 2
  static CLOSED = 3
  id = ++serial
  readyState = 0
  bufferedAmount = 0

  constructor(url) {
    sockets.set(this.id, this)
    post('socket.open', this.id, { url })
  }

  send(data) {
    if (this.readyState !== 1 || typeof data !== 'string') throw Error('Socket unavailable')
    this.bufferedAmount += data.length
    post('socket.send', this.id, { data })
  }

  close() {
    if (this.readyState > 1) return
    this.readyState = 2
    post('socket.close', this.id)
  }

  emit(message) {
    switch (message.event) {
      case 'open':
        if (this.readyState === 0) { this.readyState = 1; this.onopen?.({}) }
        break
      case 'message':
        if (this.readyState === 1) this.onmessage?.({ data: message.data })
        break
      case 'sent':
        this.bufferedAmount = Math.max(0, this.bufferedAmount - message.size)
        break
      case 'close':
        sockets.delete(this.id)
        this.readyState = 3
        if (message.error) this.onerror?.({})
        this.onclose?.({ code: message.code, reason: message.reason || '' })
        break
    }
  }
}
globalThis.WebSocket = RemoteSocket
export const server = 'https://dsh.r2049.cn'
export async function request(url, init) {
  init.signal?.throwIfAborted()
  const response = await native('api', { url, method: init.method || 'GET',
    authorization: init.headers.Authorization, body: init.body })
  init.signal?.throwIfAborted()
  return new Response(response.text || null, { status: response.status })
}
