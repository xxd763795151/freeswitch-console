type Handler = (msg: any) => void

/**
 * 单例 WebSocket：自动重连；重连后重放订阅消息。
 */
class ConsoleSocket {
  private ws: WebSocket | null = null
  private handlers = new Map<string, Set<Handler>>()
  private subscriptions = new Map<string, object>()
  private retry = 0
  private timer: number | undefined
  private closedByUser = false
  connected = false

  connect() {
    this.closedByUser = false
    if (this.ws && (this.ws.readyState === WebSocket.OPEN || this.ws.readyState === WebSocket.CONNECTING)) return
    const proto = location.protocol === 'https:' ? 'wss' : 'ws'
    const ws = new WebSocket(`${proto}://${location.host}/ws`)
    this.ws = ws
    ws.onopen = () => {
      this.connected = true
      this.retry = 0
      this.emit('open', {})
      this.subscriptions.forEach(msg => ws.send(JSON.stringify(msg)))
    }
    ws.onmessage = ev => {
      try {
        const msg = JSON.parse(ev.data)
        this.emit(msg.type, msg)
      } catch {
        /* 忽略 */
      }
    }
    ws.onclose = () => {
      this.connected = false
      this.emit('close', {})
      if (!this.closedByUser) {
        const delay = Math.min(30_000, 1000 * 2 ** this.retry++)
        this.timer = window.setTimeout(() => this.connect(), delay)
      }
    }
  }

  close() {
    this.closedByUser = true
    window.clearTimeout(this.timer)
    this.subscriptions.clear()
    this.ws?.close()
    this.ws = null
  }

  send(msg: object) {
    if (this.ws?.readyState === WebSocket.OPEN) this.ws.send(JSON.stringify(msg))
  }

  /** 发送并记住订阅，重连后自动重发 */
  subscribe(key: string, msg: object) {
    this.subscriptions.set(key, msg)
    this.send(msg)
  }

  unsubscribe(key: string, msg: object) {
    this.subscriptions.delete(key)
    this.send(msg)
  }

  on(type: string, handler: Handler) {
    if (!this.handlers.has(type)) this.handlers.set(type, new Set())
    this.handlers.get(type)!.add(handler)
    return () => this.handlers.get(type)?.delete(handler)
  }

  private emit(type: string, msg: unknown) {
    this.handlers.get(type)?.forEach(h => h(msg))
  }
}

export const socket = new ConsoleSocket()
