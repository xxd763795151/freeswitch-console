import type { RegistrationRow, SipTestTarget } from '@/api/types'

/** 由注册记录构造测试目标：节点 + Profile + 用户 + Call-ID + Contact 精确定位一个终端 */
export function toTarget(row: RegistrationRow): SipTestTarget {
  const r = row.registration
  return { nodeId: row.nodeId, profile: r.profile, user: r.user, callId: r.callId, contact: r.contact }
}

export function sameTarget(a: RegistrationRow, b: RegistrationRow) {
  return a.nodeId === b.nodeId && a.registration.profile === b.registration.profile
    && a.registration.callId === b.registration.callId && a.registration.contact === b.registration.contact
}
