import axios, { type AxiosRequestConfig, AxiosError } from 'axios'
import { ElMessage, ElMessageBox } from 'element-plus'

export interface ApiResult<T> {
  code: number
  message: string
  data: T
}

/** 需要二次确认（HTTP 428）时后端返回的详情 */
export interface ConfirmInfo {
  node?: string
  operation?: string
  riskLevel?: string
  riskLabel?: string
  reason?: string
}

export class ApiError extends Error {
  constructor(public status: number, public code: number, message: string, public data?: unknown) {
    super(message)
  }
}

const http = axios.create({
  baseURL: '/api',
  timeout: 120_000,
  // Spring Security CookieCsrfTokenRepository：XSRF-TOKEN Cookie → X-XSRF-TOKEN 头
  xsrfCookieName: 'XSRF-TOKEN',
  xsrfHeaderName: 'X-XSRF-TOKEN',
  withXSRFToken: true
})

let unauthorizedHandler: (() => void) | null = null
let mustChangeHandler: (() => void) | null = null

export function onUnauthorized(handler: () => void) {
  unauthorizedHandler = handler
}

export function onMustChangePassword(handler: () => void) {
  mustChangeHandler = handler
}

function escapeHtml(s: string) {
  return s.replace(/[&<>"']/g, c => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' })[c]!)
}

/** 展示风险确认框，用户确认返回 true */
export async function confirmRisk(info: ConfirmInfo): Promise<boolean> {
  const level = info.riskLevel === 'HIGH' ? '<b style="color:#f56c6c">高风险</b>' : '<b style="color:#e6a23c">状态变更</b>'
  const html = `
    <div style="line-height:1.9">
      <div>风险等级：${level}（${escapeHtml(info.riskLabel ?? '')}）</div>
      ${info.node ? `<div>目标节点：<b>${escapeHtml(info.node)}</b></div>` : ''}
      <div>操作：<code style="word-break:break-all">${escapeHtml(info.operation ?? '')}</code></div>
      ${info.reason ? `<div>说明：${escapeHtml(info.reason)}</div>` : ''}
      <div style="color:#909399;margin-top:6px">确认后将立即在 FreeSWITCH 上执行，并记录操作审计。</div>
    </div>`
  try {
    await ElMessageBox.confirm(html, '操作确认', {
      dangerouslyUseHTMLString: true,
      type: info.riskLevel === 'HIGH' ? 'error' : 'warning',
      confirmButtonText: '确认执行',
      cancelButtonText: '取消',
      confirmButtonClass: info.riskLevel === 'HIGH' ? 'el-button--danger' : ''
    })
    return true
  } catch {
    return false
  }
}

async function request<T>(config: AxiosRequestConfig, silent = false): Promise<T> {
  try {
    const resp = await http.request<ApiResult<T>>(config)
    return resp.data.data
  } catch (e) {
    const err = e as AxiosError<ApiResult<unknown>>
    const status = err.response?.status ?? 0
    const body = err.response?.data
    const code = body?.code ?? status
    const message = body?.message ?? (err.code === 'ECONNABORTED' ? '请求超时' : err.message)
    if (status === 428 && code === 4280) {
      // 二次确认后携带 confirmed=true 重新提交
      const ok = await confirmRisk((body?.data ?? {}) as ConfirmInfo)
      if (!ok) {
        throw new ApiError(status, code, '已取消')
      }
      const data = typeof config.data === 'string' ? JSON.parse(config.data) : { ...(config.data ?? {}) }
      return request<T>({ ...config, data: { ...data, confirmed: true } }, silent)
    }
    const isLoginRequest = config.url === '/auth/login'
    if (status === 401 && !isLoginRequest && unauthorizedHandler) {
      unauthorizedHandler()
    }
    if (status === 403 && code === 4031 && mustChangeHandler) {
      mustChangeHandler()
    }
    if (!silent && (status !== 401 || isLoginRequest)) {
      ElMessage.error({ message, grouping: true })
    }
    throw new ApiError(status, code, message, body?.data)
  }
}

export const api = {
  get: <T>(url: string, params?: Record<string, unknown>, silent = false) =>
    request<T>({ method: 'GET', url, params: clean(params) }, silent),
  post: <T>(url: string, data?: unknown, silent = false) => request<T>({ method: 'POST', url, data: data ?? {} }, silent),
  put: <T>(url: string, data?: unknown) => request<T>({ method: 'PUT', url, data: data ?? {} }),
  del: <T>(url: string) => request<T>({ method: 'DELETE', url })
}

function clean(params?: Record<string, unknown>) {
  if (!params) return undefined
  const out: Record<string, unknown> = {}
  for (const [k, v] of Object.entries(params)) {
    if (v !== undefined && v !== null && v !== '') out[k] = v
  }
  return out
}
