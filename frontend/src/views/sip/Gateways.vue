<template>
  <div class="page">
    <el-card shadow="never">
      <div class="toolbar">
        <el-input v-model="profile" placeholder="Profile" clearable style="width: 160px" @change="load(false)" />
        <el-input v-model="keyword" placeholder="网关名称 / 代理地址" clearable style="width: 200px" />
        <el-checkbox v-model="abnormalOnly">仅显示异常</el-checkbox>
        <div class="spacer" />
        <span class="muted">NOREG 表示该网关配置为不注册，不视为故障</span>
        <el-button icon="Refresh" @click="load(true)" :loading="loading">刷新</el-button>
      </div>
    </el-card>
    <NodeErrors :errors="data?.errors" />
    <el-card shadow="never">
      <el-table :data="rows" v-loading="loading" size="small">
        <el-table-column prop="nodeName" label="节点" width="120" />
        <el-table-column prop="profile" label="Profile" width="120" />
        <el-table-column label="网关" min-width="140">
          <template #default="{ row }"><el-link type="primary" @click="open(row as any)">{{ row.name }}</el-link></template>
        </el-table-column>
        <el-table-column label="注册状态" width="120">
          <template #default="{ row }"><el-tag size="small" :type="stateType(row as any)">{{ row.state }}</el-tag></template>
        </el-table-column>
        <el-table-column label="状态" width="80">
          <template #default="{ row }"><el-tag size="small" :type="row.status === 'DOWN' ? 'danger' : 'success'">{{ row.status }}</el-tag></template>
        </el-table-column>
        <el-table-column label="代理地址" min-width="200" show-overflow-tooltip>
          <template #default="{ row }"><span class="mono">{{ row.fields.proxy }}</span></template>
        </el-table-column>
        <el-table-column label="Ping" width="90"><template #default="{ row }">{{ row.fields.pingtime ?? '-' }}</template></el-table-column>
        <el-table-column label="呼入/呼出" width="100" align="center">
          <template #default="{ row }">{{ row.fields['calls-in'] ?? '-' }} / {{ row.fields['calls-out'] ?? '-' }}</template>
        </el-table-column>
        <el-table-column label="失败 呼入/呼出" width="120" align="center">
          <template #default="{ row }">{{ row.fields['failed-calls-in'] ?? '-' }} / {{ row.fields['failed-calls-out'] ?? '-' }}</template>
        </el-table-column>
        <el-table-column label="更新时间" width="110">
          <template #default="{ row }"><span class="muted">{{ fmtAgo(row.updatedAt) }}</span></template>
        </el-table-column>
      </el-table>
    </el-card>

    <el-drawer v-model="visible" :title="`网关 ${current?.profile}::${current?.name} · ${current?.nodeName}`" size="50%">
      <div v-loading="detailLoading">
        <el-alert v-if="detail?.abnormal" type="error" :closable="false" show-icon style="margin-bottom: 8px"
                  :title="`网关状态异常：${detail.state} / ${detail.status}`" description="可在实时日志中按网关名称过滤查看相关日志。" />
        <el-alert v-else-if="detail?.state === 'NOREG'" type="info" :closable="false" style="margin-bottom: 8px"
                  title="NOREG：该网关配置为不注册（register=false），属于正常状态" />
        <KvTable :data="detail?.fields" />
        <div class="muted" style="margin-top: 6px">更新于 {{ fmtTime(detail?.updatedAt) }}。网关运行态操作（重新注册 / 取消注册等）计划在 V1.5 提供。</div>
      </div>
    </el-drawer>
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue'
import { useRoute } from 'vue-router'
import { api } from '@/api/http'
import { useScopeStore } from '@/stores/scope'
import { fmtAgo, fmtTime } from '@/utils/format'
import type { NodeError } from '@/api/types'
import NodeErrors from '@/components/NodeErrors.vue'
import KvTable from '@/components/KvTable.vue'

interface Row { nodeId: number; nodeName: string; profile: string; name: string; state: string; status: string; abnormal: boolean; fields: Record<string, string>; updatedAt: string }

const route = useRoute()
const scope = useScopeStore()
const data = ref<{ rows: Row[]; errors: NodeError[] } | null>(null)
const loading = ref(false)
const profile = ref((route.query.profile as string) || '')
const keyword = ref('')
const abnormalOnly = ref(false)
const visible = ref(false)
const current = ref<Row | null>(null)
const detail = ref<Row | null>(null)
const detailLoading = ref(false)

const rows = computed(() => {
  const kw = keyword.value.trim().toLowerCase()
  return (data.value?.rows ?? []).filter(r =>
    (!abnormalOnly.value || r.abnormal) &&
    (!kw || r.name.toLowerCase().includes(kw) || (r.fields.proxy ?? '').toLowerCase().includes(kw)))
})

function stateType(row: Row) {
  if (row.abnormal) return 'danger'
  if (row.state === 'REGED') return 'success'
  if (row.state === 'NOREG') return 'info'
  return 'warning'
}

async function load(refresh: boolean) {
  loading.value = true
  try {
    data.value = await api.get('/sip/gateways', { ...scope.params, profile: profile.value, refresh })
  } finally {
    loading.value = false
  }
}

async function open(row: Row) {
  current.value = row
  visible.value = true
  detail.value = row
  detailLoading.value = true
  try {
    detail.value = await api.get<Row>(`/sip/gateways/${row.nodeId}/${encodeURIComponent(row.name)}`, { profile: row.profile })
  } finally {
    detailLoading.value = false
  }
}

watch(() => scope.params, () => load(false), { deep: true })
onMounted(() => load(false))
</script>
