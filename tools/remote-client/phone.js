import { connectPluginStream } from '@source/plugin/src/plugin-stream.ts'
import { native } from './network.js'
import { phoneChannelAvailable } from './policy.js'

export class Phone {
  controller = new AbortController()
  handle = crypto.randomUUID()
  inflight = new Map()
  tail = Promise.resolve()

  constructor(session, onState) {
    this.session = session
    this.hostScoped = session === null
    this.onState = onState
  }

  async open(core, host) {
    const signal = this.controller.signal
    let ok
    try { ok = await native('phone.open', { handle: this.handle, session: this.session }) }
    catch { return this.close('helper') }
    signal.throwIfAborted()
    if (!ok) return this.close()
    this.official = host.official === true
    this.stream = this.official ? await core.openPhone(signal) :
      await connectPluginStream(core, host.deviceId, 'dsh-deck-bridge',
        'dsh-deck-bridge/phone', signal, () => this.close('手机连接结束，请检查主机插件及授权'))
    signal.throwIfAborted()
    this.timeout = setTimeout(() => this.close('未收到插件确认'), 15000)
    void this.read().catch(error => this.close('手机通道已关闭', error))
    const identity = this.hostScoped ? { v: 2, scope: 'host' } : { v: 1, session: this.session }
    await this.write({ op: 'bind', readyAck: true, ...identity })
  }

  close(reason, error) {
    if (this.controller.signal.aborted) return
    clearTimeout(this.timeout)
    this.controller.abort()
    void native('phone.close', { handle: this.handle }).catch(() => {})
    this.onState(false, reason, reason && !this.ready && !this.official ? (['upgrade', 'helper'].includes(reason) ? reason : 'grant') : '', error)
  }

  write(frame) {
    const data = new TextEncoder().encode(JSON.stringify(frame) + '\n')
    this.tail = this.tail.then(() => this.stream.write(data))
    return this.tail
  }

  matches(frame) {
    return this.hostScoped ? frame.v === 2 && frame.scope === 'host' && frame.session === undefined :
      frame.v === 1 && frame.session === this.session
  }

  async read() {
    const decoder = new TextDecoder('utf-8', { fatal: true })
    let buffer = ''
    while (!this.controller.signal.aborted) {
      const bytes = await this.stream.read()
      if (!bytes) return this.close('手机通道已断开')
      buffer += decoder.decode(bytes, { stream: true })
      if (buffer.length > 1100000) throw Error()
      let end
      while ((end = buffer.indexOf('\n')) >= 0) {
        const frame = JSON.parse(buffer.slice(0, end))
        buffer = buffer.slice(end + 1)
        if (!this.bound) {
          if (frame.op !== 'bound' || !this.matches(frame)) throw Error()
          if (!frame.readyAck) return this.close('upgrade')
          this.bound = true
          continue
        }
        if (!this.ready && frame.op === 'ready') {
          if (!this.probed || !this.matches(frame)) throw Error()
          clearTimeout(this.timeout)
          this.ready = true
          this.onState(true)
          continue
        }
        if (frame.op === 'cancel') {
          const pending = this.inflight.get(frame.id)
          // A cancelled claim can cross its successful reply in flight. Android
          // retains the owning request ID until release, even after JS replied.
          if (this.hostScoped ? !pending || pending.session === frame.session : pending) {
            void native('phone.cancel', { handle: this.handle, requestId: frame.id,
              session: this.hostScoped ? frame.session : this.session }).catch(() => {})
          }
          continue
        }
        if (frame.op !== 'request' || this.inflight.size >= 8 || this.inflight.has(frame.id)) throw Error()
        if (!this.ready && (this.probing || frame.method !== 'phone/capabilities')) throw Error()
        if (this.hostScoped && (this.ready ?
          typeof frame.session !== 'string' || !/^[a-zA-Z0-9_-]{1,128}$/.test(frame.session) :
          frame.session !== null)) throw Error()
        if (!this.ready) this.probing = true
        this.inflight.set(frame.id, frame)
        void this.invoke(frame).catch(error => this.close('发送结果失败', error))
      }
    }
  }

  async invoke(frame) {
    const reply = { op: 'reply', id: frame.id }
    if (this.hostScoped) reply.session = frame.session
    try { reply.result = await native('phone.rpc', { handle: this.handle, frame }) }
    catch { reply.error = true }
    try {
      if (!this.ready) {
        if (!phoneChannelAvailable(reply.result)) return this.close('helper')
        this.probed = true
      }
      if (!this.controller.signal.aborted) await this.write(reply)
    } finally {
      this.inflight.delete(frame.id)
    }
  }
}
