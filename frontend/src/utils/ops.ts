import { ElNotification } from 'element-plus'
import { api } from '@/api/http'

/** 运行态操作（Profile / 网关 / 模块 / 注册）的执行结果 */
export interface OpResult {
  nodeId: number
  nodeName: string
  command: string
  riskLevel: string
  output: string
  durationMs: number
  note: string | null
}

/**
 * 提交运行态操作。二次确认由 http 层根据服务端 428 统一弹出，确认后自动携带 confirmed 重试；
 * 成功时提示实际下发的命令与结果含义，失败或取消时返回 null（错误已提示）。
 */
export async function runOp<T extends OpResult>(url: string, body: Record<string, unknown> = {}): Promise<T | null> {
  try {
    const r = await api.post<T>(url, body)
    ElNotification({
      type: 'success',
      title: `已执行：${r.command}`,
      message: [r.note, r.output].filter(Boolean).join('；'),
      duration: 6000
    })
    return r
  } catch {
    return null
  }
}
