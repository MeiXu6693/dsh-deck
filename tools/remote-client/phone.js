import { connectPluginStream } from '@source/plugin/src/plugin-stream.ts'
import { native } from './network.js'

export class Phone {
  controller = new AbortController()
  handle = crypto.randomUUID()
  inflight = new Set()
  tail = Promise.resolve()

  constructor(session, onState) {
    this.session = session
    this.onState = onState
  }

  async open(core, host) {
    const signal = this.controller.signal
    let ok
    try { ok = await native('phone.open', { handle: this.handle, session: this.session }) }
    catch { return this.close('helper', false) }
    signal.throwIfAborted()
    if (!ok) return this.close()
    this.official = host.official === true
    this.stream = this.official ? await core.openPhone(signal) :
      await connectPluginStream(core, host.deviceId, 'dsh-deck-bridge',
        'dsh-deck-bridge/phone', signal, () => this.close('手机连接结束，请检查主机插件及授权'))
    signal.throwIfAborted()
    this.timeout = setTimeout(() => this.close('未收到插件确认'), 15000)
    void this.read().catch(() => this.close('手机通道已关闭'))
    await this.write({ op: 'bind', v: 1, readyAck: true, session: this.session })
  }

  close(reason, retryable = true) {
    if (this.controller.signal.aborted) return
    clearTimeout(this.timeout)
    this.controller.abort()
    void native('phone.close', { handle: this.handle }).catch(() => {})
    this.onState(false, reason, reason && !this.ready && !this.official ? (['upgrade', 'helper'].includes(reason) ? reason : 'grant') : '', retryable)
  }

  write(frame) {
    const data = new TextEncoder().encode(JSON.stringify(frame) + '\n')
    this.tail = this.tail.then(() => this.stream.write(data))
    return this.tail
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
          if (frame.op !== 'bound' || frame.v !== 1 || frame.session !== this.session) throw Error()
          if (!frame.readyAck) return this.close('upgrade', false)
          this.bound = true
          continue
        }
        if (!this.ready && frame.op === 'ready') {
          if (!this.probed || frame.v !== 1 || frame.session !== this.session) throw Error()
          clearTimeout(this.timeout)
          this.ready = true
          this.onState(true)
          continue
        }
        if (frame.op === 'cancel') {
          if (this.inflight.has(frame.id)) void native('phone.cancel', { handle: this.handle, requestId: frame.id }).catch(() => {})
          continue
        }
        if (frame.op !== 'request' || this.inflight.size >= 8 || this.inflight.has(frame.id)) throw Error()
        if (!this.ready && (this.probing || frame.method !== 'phone/capabilities')) throw Error()
        if (!this.ready) this.probing = true
        this.inflight.add(frame.id)
        void this.invoke(frame).catch(() => this.close('发送结果失败'))
      }
    }
  }

  async invoke(frame) {
    const reply = { op: 'reply', id: frame.id }
    if (frame.method === 'tools/call' && frame.params?.name === 'hand_to_user' && !this.handoff) {
      this.handoff = frame.id
      this.onState(true, '主机请求人工接管。副屏请打开预览，主屏请处理完成后交还。')
    }
    try { reply.result = await native('phone.rpc', { handle: this.handle, frame }) }
    catch { reply.error = true }
    try {
      if (!this.ready) {
        const info = reply.result
        if (info?.schemaVersion !== 1 || !Array.isArray(info.tools) ||
            !info.tools.includes('phone_list_apps')) return this.close('helper', false)
        this.probed = true
      }
      if (!this.controller.signal.aborted) await this.write(reply)
    } finally {
      this.inflight.delete(frame.id)
      if (this.handoff === frame.id) {
        this.handoff = undefined
        if (!this.controller.signal.aborted) this.onState(true)
      }
    }
  }
}
