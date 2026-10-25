<template>
  <div class="page">
    <el-card shadow="never">
      <div class="toolbar">
        <el-select v-model="q.nodeId" placeholder="节点" clearable filterable style="width: 180px" @change="load(1)">
          <el-option v-for="n in scope.nodes" :key="n.node.id" :label="n.node.name" :value="n.node.id" />
        </el-select>
        <el-input v-model="q.keyword" placeholder="命令关键字" clearable style="width: 200px" @change="load(1)" />
        <el-select v-model="q.status" placeholder="状态" clearable style="width: 130px" @change="load(1)">
          <el-option v-for="(label, k) in statusLabel" :key="k" :label="label" :value="k" />
        </el-select>
        <el-select v-model="q.mode" placeholder="模式" clearable style="width: 110px" @change="load(1)">
          <el-option label="api" value="API" />
          <el-option label="bgapi" value="BGAPI" />
        </el-select>
        <el-checkbox v-if="auth.has('command:history')" v-model="q.all" @change="load(1)">显示所有用户</el-checkbox>
        <div class="spacer" />
        <el-button icon="Refresh" @click="load()">刷新</el-button>
      </div>
    </el-card>
    <el-card shadow="never">
      <el-table :data="page?.records ?? []" v-loading="loading" size="small">
        <el-table-column label="时间" width="165"><template #default="{ row }">{{ fmtTime(row.createdAt) }}</template></el-table-column>
        <el-table-column prop="username" label="用户" width="110" />
        <el-table-column prop="nodeName" label="节点" width="120" />
        <el-table-column label="命令" min-width="260">
          <template #default="{ row }"><span class="mono">{{ row.mode === 'BGAPI' ? 'bgapi ' : '' }}{{ row.command }}</span></template>
        </el-table-column>
        <el-table-column label="风险" width="90"><template #default="{ row }"><RiskTag :level="row.riskLevel" /></template></el-table-column>
        <el-table-column label="状态" width="90">
          <template #default="{ row }"><el-tag size="small" :type="statusType(row.status)">{{ statusLabel[row.status] ?? row.status }}</el-tag></template>
        </el-table-column>
        <el-table-column label="耗时" width="80"><template #default="{ row }">{{ row.durationMs ?? '-' }}ms</template></el-table-column>
        <el-table-column label="结果摘要" min-width="260" show-overflow-tooltip>
          <template #default="{ row }"><span class="mono">{{ row.resultSummary }}</span></template>
        </el-table-column>
        <el-table-column label="" width="70">
          <template #default="{ row }"><el-button link size="small" @click="reuse(row as any)">再次执行</el-button></template>
        </el-table-column>
      </el-table>
      <el-pagination v-if="page" style="margin-top: 12px" layout="total, prev, pager, next, sizes" :total="page.total"
                     :current-page="page.page" :page-size="size" :page-sizes="[20, 50, 100]"
                     @current-change="load" @size-change="(s: number) => { size = s; load(1) }" />
    </el-card>
  </div>
</template>

<script setup lang="ts">
import { onMounted, reactive, ref } from 'vue'
import { useRouter } from 'vue-router'
import { api } from '@/api/http'
import { useAuthStore } from '@/stores/auth'
import { useScopeStore } from '@/stores/scope'
import { copyText, fmtTime } from '@/utils/format'
import type { PageResult } from '@/api/types'
import RiskTag from '@/components/RiskTag.vue'
import { ElMessage } from 'element-plus'

interface History { id: number; username: string; nodeId: number; nodeName: string; command: string; mode: string; riskLevel: string; status: string; durationMs: number | null; jobUuid: string | null; resultSummary: string | null; createdAt: string }

const auth = useAuthStore()
const scope = useScopeStore()
const router = useRouter()
const page = ref<PageResult<History> | null>(null)
const loading = ref(false)
const size = ref(20)
const q = reactive({ nodeId: undefined as number | undefined, keyword: '', status: '', mode: '', all: false })
const statusLabel: Record<string, string> = { SUCCESS: '成功', FAILED: '失败', ERROR: '错误', TIMEOUT: '超时', SUBMITTED: '已提交', REJECTED: '已拒绝' }

function statusType(s: string) {
  return s === 'SUCCESS' ? 'success' : s === 'SUBMITTED' ? 'primary' : s === 'TIMEOUT' ? 'warning' : 'danger'
}

async function load(p?: number) {
  loading.value = true
  try {
    page.value = await api.get<PageResult<History>>('/console/history', { ...q, page: p ?? page.value?.page ?? 1, size: size.value })
  } finally {
    loading.value = false
  }
}

async function reuse(row: History) {
  await copyText((row.mode === 'BGAPI' ? 'bgapi ' : '') + row.command)
  ElMessage.success('命令已复制，可在命令执行页粘贴（脱敏字段需重新填写）')
  scope.setScope(`n:${row.nodeId}`)
  router.push('/console')
}

onMounted(() => load(1))
</script>
