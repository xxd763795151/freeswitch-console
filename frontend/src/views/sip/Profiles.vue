<template>
  <div class="page">
    <el-card shadow="never">
      <div class="toolbar">
        <span class="muted">默认展示后台低频采集的缓存数据；点击刷新会实时查询（带缓存与请求合并）。</span>
        <div class="spacer" />
        <el-button v-perm="'profile:control'" icon="VideoPlay" @click="openStart">启动 Profile</el-button>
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
        <el-table-column v-if="auth.has('profile:control')" label="操作" width="200" fixed="right">
          <template #default="{ row }">
            <el-button link type="primary" size="small" @click="act(row as any, 'rescan')">重新扫描</el-button>
            <el-button link type="warning" size="small" @click="act(row as any, 'restart')">重启</el-button>
            <el-button link type="danger" size="small" @click="act(row as any, 'stop')">停止</el-button>
          </template>
        </el-table-column>
      </el-table>
    </el-card>

    <el-drawer v-model="visible" :title="`Profile ${current?.profile.name} · ${current?.nodeName}`" size="55%">
      <div v-loading="detailLoading">
        <el-alert type="info" :closable="false" style="margin-bottom: 8px"
                  title="重新扫描为一般状态变更；停止 / 重启会中断该 Profile 上的全部注册与通话，属于高风险操作，需 command:dangerous 权限并二次确认。" />
        <KvTable :data="detail" />
      </div>
    </el-drawer>

    <el-dialog v-model="startVisible" title="启动 Profile" width="480px">
      <el-form label-width="90px">
        <el-form-item label="节点">
          <el-select v-model="startNodeId" filterable style="width: 100%" @change="loadKnown">
            <el-option v-for="n in scope.scopedNodes" :key="n.node.id" :label="n.node.name" :value="n.node.id" />
          </el-select>
        </el-form-item>
        <el-form-item label="Profile">
          <el-select v-model="startProfile" filterable allow-create default-first-option style="width: 100%"
                     placeholder="选择或输入 Profile 名称" :loading="knownLoading">
            <el-option v-for="p in known" :key="p.name" :label="`${p.name}（${p.state}）`" :value="p.name" :disabled="p.running" />
          </el-select>
          <div class="muted">已停止的 Profile 不会出现在 sofia status 中，这里列出平台曾采集到的 Profile；也可直接输入配置中存在的名称。</div>
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="startVisible = false">取消</el-button>
        <el-button type="primary" :disabled="!startNodeId || !startProfile" :loading="starting" @click="start">启动</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup lang="ts">
import { onMounted, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { api } from '@/api/http'
import { useAuthStore } from '@/stores/auth'
import { useScopeStore } from '@/stores/scope'
import { fmtAgo } from '@/utils/format'
import { runOp } from '@/utils/ops'
import type { NodeError, ProfileSummary } from '@/api/types'
import NodeErrors from '@/components/NodeErrors.vue'
import KvTable from '@/components/KvTable.vue'

interface Row { nodeId: number; nodeName: string; profile: ProfileSummary; updatedAt: string }
interface KnownProfile { name: string; running: boolean; state: string }

const scope = useScopeStore()
const auth = useAuthStore()
const router = useRouter()
const data = ref<{ rows: Row[]; errors: NodeError[] } | null>(null)
const loading = ref(false)
const visible = ref(false)
const current = ref<Row | null>(null)
const detail = ref<Record<string, string> | null>(null)
const detailLoading = ref(false)
const startVisible = ref(false)
const startNodeId = ref<number | null>(null)
const startProfile = ref('')
const known = ref<KnownProfile[]>([])
const knownLoading = ref(false)
const starting = ref(false)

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

async function act(row: Row, action: 'rescan' | 'restart' | 'stop') {
  const r = await runOp(`/sip/profiles/${row.nodeId}/${encodeURIComponent(row.profile.name)}/${action}`)
  if (r) setTimeout(() => load(true), action === 'rescan' ? 500 : 2000)
}

function openStart() {
  startVisible.value = true
  startNodeId.value = scope.nodeId ?? scope.scopedNodes[0]?.node.id ?? null
  startProfile.value = ''
  loadKnown()
}

async function loadKnown() {
  known.value = []
  if (!startNodeId.value) return
  knownLoading.value = true
  try {
    known.value = await api.get<KnownProfile[]>(`/sip/profiles/${startNodeId.value}/known`)
  } finally {
    knownLoading.value = false
  }
}

async function start() {
  starting.value = true
  try {
    const r = await runOp(`/sip/profiles/${startNodeId.value}/${encodeURIComponent(startProfile.value.trim())}/start`)
    if (r) {
      startVisible.value = false
      setTimeout(() => load(true), 2000)
    }
  } finally {
    starting.value = false
  }
}

function gateways(row: Row) {
  scope.setScope(`n:${row.nodeId}`)
  router.push({ path: '/sip/gateways', query: { profile: row.profile.name } })
}

watch(() => scope.params, () => load(false), { deep: true })
onMounted(() => load(false))
</script>
