<template>
  <div class="page">
    <el-card shadow="never">
      <div class="toolbar">
        <span class="muted">默认展示后台低频采集的缓存数据；点击刷新会实时查询（带缓存与请求合并）。</span>
        <div class="spacer" />
        <el-button icon="Refresh" @click="load(true)" :loading="loading">刷新</el-button>
      </div>
    </el-card>
    <NodeErrors :errors="data?.errors" />
    <el-card shadow="never">
      <el-table :data="data?.rows ?? []" v-loading="loading" size="small">
        <el-table-column prop="nodeName" label="节点" width="130" />
        <el-table-column label="Profile" width="160">
          <template #default="{ row }"><el-link type="primary" @click="open(row as any)">{{ row.profile.name }}</el-link></template>
        </el-table-column>
        <el-table-column label="状态" width="150">
          <template #default="{ row }">
            <el-tag size="small" :type="row.profile.state.startsWith('RUNNING') ? 'success' : 'danger'">{{ row.profile.state }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="SIP 监听" min-width="170">
          <template #default="{ row }"><span class="mono">{{ row.profile.sipIp }}:{{ row.profile.sipPort }}</span></template>
        </el-table-column>
        <el-table-column label="网关数" width="90" align="center">
          <template #default="{ row }">
            <el-link @click="gateways(row as any)">{{ row.profile.gatewayCount }}</el-link>
          </template>
        </el-table-column>
        <el-table-column label="别名" min-width="140">
          <template #default="{ row }">{{ row.profile.aliases.join(', ') || '-' }}</template>
        </el-table-column>
        <el-table-column label="URL" prop="profile.url" min-width="220" show-overflow-tooltip />
        <el-table-column label="更新时间" width="120">
          <template #default="{ row }"><span class="muted">{{ fmtAgo(row.updatedAt) }}</span></template>
        </el-table-column>
      </el-table>
    </el-card>

    <el-drawer v-model="visible" :title="`Profile ${current?.profile.name} · ${current?.nodeName}`" size="55%">
      <div v-loading="detailLoading">
        <el-alert type="info" :closable="false" style="margin-bottom: 8px"
                  title="Profile 启停 / 重启属于高风险操作，V1.0 未提供可视化入口；如确需执行，请在命令控制台中由具备高风险权限的用户操作。" />
        <KvTable :data="detail" />
      </div>
    </el-drawer>
  </div>
</template>

<script setup lang="ts">
import { onMounted, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { api } from '@/api/http'
import { useScopeStore } from '@/stores/scope'
import { fmtAgo } from '@/utils/format'
import type { NodeError, ProfileSummary } from '@/api/types'
import NodeErrors from '@/components/NodeErrors.vue'
import KvTable from '@/components/KvTable.vue'

interface Row { nodeId: number; nodeName: string; profile: ProfileSummary; updatedAt: string }

const scope = useScopeStore()
const router = useRouter()
const data = ref<{ rows: Row[]; errors: NodeError[] } | null>(null)
const loading = ref(false)
const visible = ref(false)
const current = ref<Row | null>(null)
const detail = ref<Record<string, string> | null>(null)
const detailLoading = ref(false)

async function load(refresh: boolean) {
  loading.value = true
  try {
    data.value = await api.get('/sip/profiles', { ...scope.params, refresh })
  } finally {
    loading.value = false
  }
}

async function open(row: Row) {
  current.value = row
  visible.value = true
  detail.value = null
  detailLoading.value = true
  try {
    detail.value = await api.get(`/sip/profiles/${row.nodeId}/${encodeURIComponent(row.profile.name)}`)
  } finally {
    detailLoading.value = false
  }
}

function gateways(row: Row) {
  scope.setScope(`n:${row.nodeId}`)
  router.push({ path: '/sip/gateways', query: { profile: row.profile.name } })
}

watch(() => scope.params, () => load(false), { deep: true })
onMounted(() => load(false))
</script>
