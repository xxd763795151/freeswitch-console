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

export const capabilityMeta: Record<string, { label: string; type: TagType }> = {
  SUPPORTED: { label: '支持', type: 'success' },
  UNSUPPORTED: { label: '不支持', type: 'danger' },
  UNKNOWN: { label: '未知', type: 'info' }
}

export const taskStatusMeta: Record<string, { label: string; type: TagType }> = {
  PENDING: { label: '等待中', type: 'info' },
  RUNNING: { label: '执行中', type: 'primary' },
  SUCCESS: { label: '成功', type: 'success' },
  PARTIAL: { label: '部分成功', type: 'warning' },
  FAILED: { label: '失败', type: 'danger' },
  TIMEOUT: { label: '超时', type: 'warning' },
  CANCELLED: { label: '已取消', type: 'info' },
  UNKNOWN: { label: '结果未知', type: 'warning' }
}

export const healthResultMeta: Record<string, { label: string; type: TagType }> = {
  PASS: { label: '正常', type: 'success' },
  WARN: { label: '警告', type: 'warning' },
  FAIL: { label: '异常', type: 'danger' },
  SKIP: { label: '跳过', type: 'info' },
  UNKNOWN: { label: '未完成', type: 'info' }
}

export const sipTraceOffMeta: Record<string, { label: string; type: TagType }> = {
  NOT_OWNER: { label: '无需关闭', type: 'info' },
  PENDING: { label: '待关闭', type: 'warning' },
  DONE: { label: '已关闭', type: 'success' },
  FAILED: { label: '关闭失败', type: 'danger' },
  ABANDONED: { label: '无法关闭', type: 'danger' }
}

/** SIP 消息摘要：请求行或状态行。 */
export function sipSummary(m: { request: boolean; method: string | null; requestUri: string | null; statusCode: number | null; reason: string | null }) {
  if (m.request) return `${m.method ?? ''} ${m.requestUri ?? ''}`
  if (m.statusCode != null) return `${m.statusCode} ${m.reason ?? ''}${m.method ? ` (${m.method})` : ''}`
  return '(无法解析的消息)'
}

export const severityMeta: Record<string, { label: string; type: TagType }> = {
  CRITICAL: { label: '严重', type: 'danger' },
  WARNING: { label: '警告', type: 'warning' },
  INFO: { label: '提示', type: 'info' }
}

export const thresholdModeLabel: Record<string, string> = {
  NONE: '无阈值（条件成立即异常）',
  AUTO: '平台内置判定',
  ABSOLUTE: '绝对值',
  PERCENT: '百分比'
}
