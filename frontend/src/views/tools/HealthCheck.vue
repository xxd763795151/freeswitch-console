<template>
  <div class="page">
    <el-card shadow="never">
      <div class="toolbar">
        <el-select v-model="nodeId" placeholder="选择节点" filterable style="width: 220px">
          <el-option v-for="n in scope.scopedNodes" :key="n.node.id" :label="n.node.name" :value="n.node.id" />
        </el-select>
        <el-button type="primary" icon="FirstAidKit" :loading="checking" :disabled="!nodeId" @click="check">开始检查</el-button>
        <el-button v-perm="'task:execute'" @click="batch = true">批量健康检查</el-button>
        <div class="spacer" />
        <el-link v-if="taskId" type="primary" @click="router.push(`/tasks/${taskId}`)">在任务中心查看 #{{ taskId }}</el-link>
      </div>
      <div class="muted" style="margin-top: 6px">
        检查 ESL 连接、运行状态、会话容量、SPS、Sofia 与关键模块、Profile、网关、后台采集与命令耗时。
        只执行只读命令，单次检查的命令数、时长与返回数据量受系统设置限制，同一节点同一时间只执行一个诊断。
      </div>
    </el-card>
    <el-card v-if="report || error" shadow="never">
      <el-alert v-if="error" type="error" :closable="false" :title="error" />
      <HealthReportView v-if="report" :report="report" />
    </el-card>
    <NewTaskDialog v-model="batch" preset-op="HEALTH_CHECK" @created="t => router.push(`/tasks/${t.id}`)" />
  </div>
</template>

<script setup lang="ts">
import { onMounted, onUnmounted, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { api } from '@/api/http'
import { useScopeStore } from '@/stores/scope'
import { newRequestId } from '@/utils/format'
import type { HealthReport, OpsTask, OpsTaskDetail } from '@/api/types'
import HealthReportView from '@/components/HealthReportView.vue'
import NewTaskDialog from '@/views/tasks/NewTaskDialog.vue'

const route = useRoute()
const router = useRouter()
const scope = useScopeStore()
const nodeId = ref<number | null>(route.query.nodeId ? Number(route.query.nodeId) : scope.nodeId)
const checking = ref(false)
const report = ref<HealthReport | null>(null)
const error = ref('')
const taskId = ref<number | null>(null)
const batch = ref(false)
let timer: number | undefined

async function check() {
  checking.value = true
  report.value = null
  error.value = ''
  try {
    const task = await api.post<OpsTask>('/diagnose/health', { nodeId: nodeId.value, requestId: newRequestId() })
    taskId.value = task.id
    window.clearInterval(timer)
    timer = window.setInterval(() => poll(task.id), 1000)
  } catch {
    checking.value = false
  }
}

async function poll(id: number) {
  const d = await api.get<OpsTaskDetail>(`/tasks/${id}`, undefined, true).catch(() => null)
  if (!d || d.task.status === 'PENDING' || d.task.status === 'RUNNING') return
  window.clearInterval(timer)
  checking.value = false
  const item = d.items[0]
  if (!item) return
  const full = await api.get<{ resultText: string | null }>(`/tasks/${id}/items/${item.id}`)
  if (item.resultType === 'JSON' && full.resultText) {
    report.value = JSON.parse(full.resultText) as HealthReport
  } else {
    error.value = item.errorMsg ?? '健康检查未完成'
  }
}

onMounted(async () => {
  await scope.refresh()
  if (!nodeId.value) nodeId.value = scope.scopedNodes.find(n => n.runtime.online)?.node.id ?? null
  if (route.query.nodeId && nodeId.value) check()
})
onUnmounted(() => window.clearInterval(timer))
</script>
