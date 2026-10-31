import type { SipMessage } from '@/api/types'

export interface SipFlowPeer {
  key: string
  address: string
  transport: string
}

export function sipPeerKey(message: SipMessage) {
  return JSON.stringify([message.transport.toLowerCase(), message.remoteAddress.toLowerCase(), message.remotePort])
}

export function sipPeerAddress(message: SipMessage) {
  const host = message.remoteAddress.includes(':') ? `[${message.remoteAddress}]` : message.remoteAddress
  return `${host}:${message.remotePort}`
}

/** Keep existing lanes in order, discard unused peers, then append newly observed peers. */
export function updateSipFlowPeers(previous: SipFlowPeer[], messages: SipMessage[]): SipFlowPeer[] {
  const active = new Set(messages.map(sipPeerKey))
  const peers = previous.filter(peer => active.has(peer.key))
  const known = new Set(peers.map(peer => peer.key))
  for (const message of messages) {
    const key = sipPeerKey(message)
    if (!known.has(key)) {
      known.add(key)
      peers.push({ key, address: sipPeerAddress(message), transport: message.transport.toUpperCase() })
    }
  }
  return peers
}

export function sipClock(value: string) {
  const date = new Date(value)
  if (isNaN(date.getTime())) return value
  const pad = (n: number, length = 2) => String(n).padStart(length, '0')
  return `${pad(date.getHours())}:${pad(date.getMinutes())}:${pad(date.getSeconds())}.${pad(date.getMilliseconds(), 3)}`
}

export function sipProfileSourceLabel(source: string | null) {
  return ({
    ENDPOINT: '按消息中的本端地址（Profile IP:端口）推断',
    CALL_ID: '同一 Call-ID 的其他消息已推断出 Profile',
    ONLY_TRACED: '该节点只有这一个 Profile 在追踪'
  } as Record<string, string>)[source ?? ''] ?? ''
}
