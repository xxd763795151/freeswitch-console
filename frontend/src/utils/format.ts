import type { ConnState } from '@/api/types'

export function fmtTime(value: string | number | null | undefined) {
  if (value === null || value === undefined || value === '') return '-'
  const d = typeof value === 'number' ? new Date(value) : new Date(value)
  if (isNaN(d.getTime())) return String(value)
  const p = (n: number) => String(n).padStart(2, '0')
  return `${d.getFullYear()}-${p(d.getMonth() + 1)}-${p(d.getDate())} ${p(d.getHours())}:${p(d.getMinutes())}:${p(d.getSeconds())}`
}

export function fmtDuration(seconds: number | null | undefined) {
  if (seconds === null || seconds === undefined) return '-'
  const d = Math.floor(seconds / 86400)
  const h = Math.floor((seconds % 86400) / 3600)
  const m = Math.floor((seconds % 3600) / 60)
  const s = Math.floor(seconds % 60)
  if (d > 0) return `${d}天${h}小时${m}分`
  if (h > 0) return `${h}小时${m}分${s}秒`
  if (m > 0) return `${m}分${s}秒`
  return `${s}秒`
}

export function fmtAgo(value: string | null | undefined) {
  if (!value) return '-'
  const diff = (Date.now() - new Date(value).getTime()) / 1000
  if (diff < 5) return '刚刚'
  if (diff < 60) return `${Math.floor(diff)}秒前`
  if (diff < 3600) return `${Math.floor(diff / 60)}分钟前`
  if (diff < 86400) return `${Math.floor(diff / 3600)}小时前`
  return fmtTime(value)
}

export const stateMeta: Record<ConnState, { label: string; type: 'success' | 'warning' | 'danger' | 'info' | 'primary' }> = {
  ONLINE: { label: '在线', type: 'success' },
  CONNECTING: { label: '连接中', type: 'primary' },
  RECONNECTING: { label: '重连中', type: 'warning' },
  OFFLINE: { label: '离线', type: 'danger' },
  AUTH_FAILED: { label: '认证失败', type: 'danger' },
  DISABLED: { label: '已禁用', type: 'info' }
}

export const riskMeta: Record<string, { label: string; type: 'success' | 'warning' | 'danger' | 'info' }> = {
  READ: { label: '只读', type: 'success' },
  CHANGE: { label: '状态变更', type: 'warning' },
  HIGH: { label: '高风险', type: 'danger' },
  FORBIDDEN: { label: '禁止', type: 'info' }
}

type TagType = 'success' | 'warning' | 'danger' | 'info' | 'primary'

export const sipTestPhaseLabel: Record<string, string> = {
  SUBMITTED: '呼叫中',
  RINGING_A: '振铃中',
  ANSWERED_A: '已接听',
  PLAYING: '播放中',
  PLAYED: '播放完成',
  CALLING_B: 'A 已接听，呼叫 B 端',
  RINGING_B: 'B 端振铃中',
  ANSWERED_B: 'B 端已接听',
  BRIDGED: '已桥接'
}

export const sipTestResultMeta: Record<string, { label: string; type: TagType }> = {
  COMPLETED: { label: '已完成', type: 'success' },
  INTERRUPTED: { label: '播放中断', type: 'warning' },
  CANCELLED: { label: '已取消', type: 'info' },
  TIMEOUT: { label: '超时', type: 'warning' },
  FAILED: { label: '失败', type: 'danger' },
  UNKNOWN: { label: '结果待确认', type: 'info' }
}

export const sipTestStageLabel: Record<string, string> = {
  SUBMITTED: '命令已提交',
  ESTABLISHED: '呼叫已建立',
  FINISHED: '测试已结束'
}

/** 前端生成的幂等请求标识，重复提交不会重复呼叫 */
export function newRequestId() {
  if (typeof crypto !== 'undefined' && 'randomUUID' in crypto) return crypto.randomUUID()
  return 'r' + Date.now().toString(36) + Math.random().toString(36).slice(2, 12)
}

export async function copyText(text: string) {
  try {
    await navigator.clipboard.writeText(text)
    return true
  } catch {
    const ta = document.createElement('textarea')
    ta.value = text
    document.body.appendChild(ta)
    ta.select()
    const ok = document.execCommand('copy')
    document.body.removeChild(ta)
    return ok
  }
}

export function download(filename: string, content: string, type = 'text/plain;charset=utf-8') {
  const blob = new Blob([content], { type })
  const url = URL.createObjectURL(blob)
  const a = document.createElement('a')
  a.href = url
  a.download = filename
  a.click()
  setTimeout(() => URL.revokeObjectURL(url), 1000)
}
