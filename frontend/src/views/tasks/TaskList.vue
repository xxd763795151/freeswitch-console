<template>
  <div class="page">
    <el-card shadow="never">
      <el-tabs v-model="tab">
        <el-tab-pane label="运维任务" name="ops" />
        <el-tab-pane v-if="auth.has('command:execute')" label="后台 API 命令" name="bgapi" />
      </el-tabs>
      <div v-if="tab === 'ops'" class="toolbar">
        <el-select v-model="q.op" placeholder="操作类型" clearable style="width: 170px" @change="load(1)">
          <el-option v-for="t in types" :key="t.op" :label="t.label" :value="t.op" />
        </el-select>
        <el-select v-model="q.status" placeholder="状态" clearable style="width: 130px" @change="load(1)">
          <el-option v-for="(m, k) in taskStatusMeta" :key="k" :label="m.label" :value="k" />
        </el-select>
        <el-checkbox v-model="q.mine" @change="load(1)">只看我创建的</el-checkbox>
        <div class="spacer" />
        <el-button icon="Refresh" @click="load()">刷新</el-button>
        <el-button v-perm="'task:execute'" type="primary" icon="Plus" @click="dialog = true">新建批量任务</el-button>
      </div>
      <div v-else class="toolbar">
        <span class="muted">bgapi 提交成功只表示 FreeSWITCH 已接受任务；最终结果以 BACKGROUND_JOB 为准，本地等待超时不代表远端已停止。</span>
        <div class="spacer" />
        <el-button icon="Refresh" @click="loadJobs(1)">刷新</el-button>
      </div>
    </el-card>

    <el-card v-if="tab === 'ops'" shadow="never">
      <el-table :data="page?.records ?? []" v-loading="loading" size="small" @row-click="(r: OpsTask) => router.push(`/tasks/${r.id}`)" style="cursor: pointer">
        <el-table-column prop="id" label="ID" width="70" />
        <el-table-column prop="title" label="任务" min-width="260" show-overflow-tooltip />
        <el-table-column label="状态" width="100"><template #default="{ row }"><TaskStatusTag :status="row.status" /></template></el-table-column>
        <el-table-column label="风险" width="90"><template #default="{ row }"><RiskTag :level="row.riskLevel" /></template></el-table-column>
        <el-table-column label="进度" width="200">
          <template #default="{ row }">
            <el-progress :percentage="percent(row as OpsTask)" :status="progressStatus(row as OpsTask)" :stroke-width="10" />
            <span class="muted">成功 {{ row.successCount }} · 失败 {{ row.failedCount }} · 未下发 {{ row.cancelledCount }} / {{ row.totalCount }}</span>
          </template>
        </el-table-column>
        <el-table-column prop="username" label="创建人" width="100" />
        <el-table-column label="创建时间" width="160"><template #default="{ row }">{{ fmtTime(row.createdAt) }}</template></el-table-column>
        <el-table-column label="完成时间" width="160"><template #default="{ row }">{{ fmtTime(row.finishedAt) }}</template></el-table-column>
      </el-table>
      <el-pagination v-if="page" style="margin-top: 8px" layout="total, prev, pager, next" :total="page.total"
                     :page-size="page.size" :current-page="page.page" @current-change="load" />
    </el-card>

    <el-card v-else shadow="never">
      <el-table :data="jobs?.records ?? []" v-loading="loading" size="small">
        <el-table-column label="时间" width="160"><template #default="{ row }">{{ fmtTime(row.createdAt) }}</template></el-table-column>
        <el-table-column prop="username" label="用户" width="100" />
        <el-table-column prop="nodeName" label="节点" width="120" />
        <el-table-column label="命令" min-width="220"><template #default="{ row }"><span class="mono">{{ row.command }}</span></template></el-table-column>
        <el-table-column label="状态" width="100"><template #default="{ row }"><TaskStatusTag :status="row.status === 'SUBMITTED' ? 'RUNNING' : row.status" /></template></el-table-column>
        <el-table-column label="Job-UUID" width="300"><template #default="{ row }"><span class="mono">{{ row.jobUuid ?? '-' }}</span></template></el-table-column>
        <el-table-column prop="resultSummary" label="结果摘要" min-width="200" show-overflow-tooltip />
      </el-table>
      <el-pagination v-if="jobs" style="margin-top: 8px" layout="total, prev, pager, next" :total="jobs.total"
                     :page-size="jobs.size" :current-page="jobs.page" @current-change="loadJobs" />
    </el-card>

    <NewTaskDialog v-model="dialog" @created="t => router.push(`/tasks/${t.id}`)" />
  </div>
</template>

<script setup lang="ts">
import { onMounted, onUnmounted, reactive, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { api } from '@/api/http'
import { useAuthStore } from '@/stores/auth'
import { fmtTime, taskStatusMeta } from '@/utils/format'
import type { OpsTask, PageResult } from '@/api/types'
import TaskStatusTag from '@/components/TaskStatusTag.vue'
import RiskTag from '@/components/RiskTag.vue'
import NewTaskDialog from './NewTaskDialog.vue'

interface OpType { op: string; label: string }
interface Job { id: number; createdAt: string; username: string; nodeName: string; command: string; status: string; jobUuid: string | null; resultSummary: string }

const router = useRouter()
const auth = useAuthStore()
const tab = ref<'ops' | 'bgapi'>('ops')
const q = reactive({ op: '', status: '', mine: false })
const types = ref<OpType[]>([])
const page = ref<PageResult<OpsTask> | null>(null)
const jobs = ref<PageResult<Job> | null>(null)
const loading = ref(false)
const dialog = ref(false)
let timer: number | undefined

function percent(t: OpsTask) {
  const done = t.successCount + t.failedCount + t.cancelledCount
  return t.totalCount ? Math.round(done * 100 / t.totalCount) : 0
}

function progressStatus(t: OpsTask) {
  if (t.status === 'SUCCESS') return 'success'
  if (t.status === 'FAILED') return 'exception'
  if (t.status === 'PARTIAL' || t.status === 'TIMEOUT') return 'warning'
  return undefined
}

async function load(p?: number) {
  loading.value = true
  try {
    page.value = await api.get<PageResult<OpsTask>>('/tasks', { ...q, page: p ?? page.value?.page ?? 1, size: 20 })
  } finally {
    loading.value = false
  }
}

async function loadJobs(p?: number) {
  loading.value = true
  try {
    jobs.value = await api.get<PageResult<Job>>('/console/history', { mode: 'BGAPI', all: auth.has('command:history'), page: p ?? 1, size: 20 })
  } finally {
    loading.value = false
  }
}

watch(tab, t => (t === 'ops' ? load() : loadJobs(1)))

onMounted(async () => {
  types.value = await api.get<OpType[]>('/tasks/ops')
  load(1)
  // 有执行中的任务时自动刷新进度
  timer = window.setInterval(() => {
    if (tab.value === 'ops' && page.value?.records.some(t => t.status === 'PENDING' || t.status === 'RUNNING')) load()
  }, 3000)
})
onUnmounted(() => window.clearInterval(timer))
</script>
