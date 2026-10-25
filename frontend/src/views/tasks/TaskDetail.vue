<template>
  <div class="page" v-loading="!detail">
    <template v-if="detail">
      <el-card shadow="never">
        <div class="toolbar">
          <el-button icon="ArrowLeft" link @click="router.push('/tasks')">返回</el-button>
          <b>#{{ task.id }} {{ task.title }}</b>
          <TaskStatusTag :status="task.status" />
          <RiskTag :level="task.riskLevel" />
          <div class="spacer" />
          <el-button v-if="running && auth.has('task:execute')" type="danger" plain :disabled="task.cancelRequested" @click="cancel">
            {{ task.cancelRequested ? '已请求取消' : '取消未下发的节点' }}
          </el-button>
          <el-button icon="Refresh" @click="load">刷新</el-button>
        </div>
        <el-progress :percentage="percent" :status="progressStatus" style="margin: 10px 0" />
        <el-descriptions :column="3" border size="small">
          <el-descriptions-item label="操作类型">{{ task.opLabel }}</el-descriptions-item>
          <el-descriptions-item label="创建人">{{ task.username }}</el-descriptions-item>
          <el-descriptions-item label="目标节点">{{ task.totalCount }} 个</el-descriptions-item>
          <el-descriptions-item v-if="task.command" label="命令" :span="3"><span class="mono">{{ task.command }}</span></el-descriptions-item>
          <el-descriptions-item label="创建时间">{{ fmtTime(task.createdAt) }}</el-descriptions-item>
          <el-descriptions-item label="开始时间">{{ fmtTime(task.startedAt) }}</el-descriptions-item>
          <el-descriptions-item label="完成时间">{{ fmtTime(task.finishedAt) }}</el-descriptions-item>
          <el-descriptions-item label="成功 / 失败 / 未下发">{{ task.successCount }} / {{ task.failedCount }} / {{ task.cancelledCount }}</el-descriptions-item>
          <el-descriptions-item label="并发 / 失败即停">{{ task.maxConcurrency }} / {{ task.stopOnFailure ? '是' : '否' }}</el-descriptions-item>
          <el-descriptions-item label="任务超时">{{ task.timeoutSec }} 秒</el-descriptions-item>
          <el-descriptions-item v-if="task.statusNote" label="结果说明" :span="3">{{ task.statusNote }}</el-descriptions-item>
        </el-descriptions>
        <el-alert v-if="detail.hiddenItems" type="info" :closable="false" style="margin-top: 8px"
                  :title="`另有 ${detail.hiddenItems} 个节点不在您的授权范围内，未展示其执行结果`" />
      </el-card>

      <el-card shadow="never">
        <template #header><span class="card-title">节点执行结果</span></template>
        <el-table :data="detail.items" size="small" @row-click="openItem" style="cursor: pointer">
          <el-table-column prop="nodeName" label="节点" width="140" />
          <el-table-column label="状态" width="100"><template #default="{ row }"><TaskStatusTag :status="row.status" /></template></el-table-column>
          <el-table-column label="耗时" width="90"><template #default="{ row }">{{ row.durationMs != null ? row.durationMs + ' ms' : '-' }}</template></el-table-column>
          <el-table-column label="结果摘要" min-width="280" show-overflow-tooltip>
            <template #default="{ row }">{{ row.resultSummary ?? '' }}</template>
          </el-table-column>
          <el-table-column label="错误 / 说明" min-width="220" show-overflow-tooltip>
            <template #default="{ row }"><span class="err">{{ row.errorMsg ?? '' }}</span></template>
          </el-table-column>
          <el-table-column label="完成时间" width="160"><template #default="{ row }">{{ fmtTime(row.finishedAt) }}</template></el-table-column>
        </el-table>
        <div class="muted" style="margin-top: 6px">
          取消 / 未下发：命令未发送到 FreeSWITCH；超时：本地停止等待，远端可能仍在执行；结果未知：平台中断，命令可能已执行。
        </div>
      </el-card>
    </template>

    <el-drawer v-model="itemVisible" :title="`${itemDetail?.item.nodeName ?? ''} 执行结果`" size="60%">
      <template v-if="itemDetail">
        <el-alert v-if="itemDetail.item.truncated" type="warning" :closable="false" title="结果超过保存上限，已截断" style="margin-bottom: 8px" />
        <HealthReportView v-if="report" :report="report" />
        <template v-else>
          <div class="toolbar" style="margin-bottom: 6px">
            <div class="spacer" />
            <el-button size="small" @click="copy">复制</el-button>
          </div>
          <pre class="pre">{{ itemDetail.resultText ?? itemDetail.item.errorMsg ?? '(无输出)' }}</pre>
        </template>
      </template>
    </el-drawer>
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { api } from '@/api/http'
import { useAuthStore } from '@/stores/auth'
import { copyText, fmtTime } from '@/utils/format'
import type { HealthReport, OpsTaskDetail, OpsTaskItem } from '@/api/types'
import TaskStatusTag from '@/components/TaskStatusTag.vue'
import RiskTag from '@/components/RiskTag.vue'
import HealthReportView from '@/components/HealthReportView.vue'

interface ItemDetail { item: OpsTaskItem; resultText: string | null }

const route = useRoute()
const router = useRouter()
const auth = useAuthStore()
const id = Number(route.params.id)
const detail = ref<OpsTaskDetail | null>(null)
const itemVisible = ref(false)
const itemDetail = ref<ItemDetail | null>(null)
let timer: number | undefined

const task = computed(() => detail.value!.task)
const running = computed(() => task.value.status === 'PENDING' || task.value.status === 'RUNNING')
const percent = computed(() => {
  const t = task.value
  return t.totalCount ? Math.round((t.successCount + t.failedCount + t.cancelledCount) * 100 / t.totalCount) : 0
})
const progressStatus = computed(() => {
  const s = task.value.status
  return s === 'SUCCESS' ? 'success' : s === 'FAILED' ? 'exception' : s === 'PARTIAL' || s === 'TIMEOUT' ? 'warning' : undefined
})
const report = computed<HealthReport | null>(() => {
  const d = itemDetail.value
  if (!d || d.item.resultType !== 'JSON' || !d.resultText || d.item.truncated) return null
  try {
    return JSON.parse(d.resultText) as HealthReport
  } catch {
    return null
  }
})

async function load() {
  detail.value = await api.get<OpsTaskDetail>(`/tasks/${id}`)
  if (!running.value) window.clearInterval(timer)
}

async function cancel() {
  await api.post(`/tasks/${id}/cancel`)
  ElMessage.success('已请求取消：未下发的节点不再执行，已下发的命令不能撤回')
  load()
}

async function openItem(row: OpsTaskItem) {
  itemDetail.value = await api.get<ItemDetail>(`/tasks/${id}/items/${row.id}`)
  itemVisible.value = true
}

async function copy() {
  if (await copyText(itemDetail.value?.resultText ?? '')) ElMessage.success('已复制')
}

onMounted(async () => {
  await load()
  if (running.value) timer = window.setInterval(load, 2000)
})
onUnmounted(() => window.clearInterval(timer))
</script>

<style scoped>
.err { color: #e6a23c; }
</style>
