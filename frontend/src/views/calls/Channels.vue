<template>
  <div class="page">
    <el-card shadow="never">
      <div class="toolbar">
        <el-input v-model="q.uuid" placeholder="Channel UUID" clearable style="width: 300px" prefix-icon="Search" @change="load(false)" />
        <el-input v-model="q.callerNumber" placeholder="主叫号码" clearable style="width: 140px" @change="load(false)" />
        <el-input v-model="q.destination" placeholder="被叫号码" clearable style="width: 140px" @change="load(false)" />
        <el-input v-model="q.state" placeholder="状态 如 CS_EXECUTE / ACTIVE" clearable style="width: 200px" @change="load(false)" />
        <el-input v-model="q.keyword" placeholder="任意字段关键字" clearable style="width: 160px" @change="load(false)" />
        <el-tooltip content="SIP Call-ID 不在基础列表中，需要查询完整变量（较重），仅支持单节点" placement="top">
          <el-input v-model="q.callId" placeholder="SIP Call-ID（单节点）" clearable style="width: 200px" @change="load(false)" />
        </el-tooltip>
        <div class="spacer" />
        <el-select v-model="interval" style="width: 130px">
          <el-option label="手动刷新" :value="0" />
          <el-option label="每 5 秒" :value="5" />
          <el-option label="每 10 秒" :value="10" />
          <el-option label="每 30 秒" :value="30" />
        </el-select>
        <el-button icon="Refresh" @click="load(true)" :loading="loading">刷新</el-button>
      </div>
      <div class="muted" style="margin-top: 6px">
        完整 Channel 列表为按需查询（短缓存、多用户合并请求），共 {{ result?.rows.length ?? 0 }} 条，查询时间 {{ fmtTime(result?.fetchedAt) }}
        <el-button v-if="q.uuid" link type="primary" size="small" @click="locate">在所有节点中定位该 UUID</el-button>
      </div>
    </el-card>

    <NodeErrors :errors="result?.errors" />

    <el-card shadow="never">
      <el-table :data="result?.rows ?? []" v-loading="loading" size="small" @row-dblclick="openDetail" max-height="calc(100vh - 300px)">
        <el-table-column label="节点" width="110" prop="nodeName" show-overflow-tooltip />
        <el-table-column label="UUID" width="290">
          <template #default="{ row }">
            <el-link type="primary" class="mono" @click="openDetail(row as any)">{{ row.uuid }}</el-link>
          </template>
        </el-table-column>
        <el-table-column label="主叫" min-width="120" show-overflow-tooltip>
          <template #default="{ row }">{{ row.callerNumber }}<span class="muted" v-if="row.callerName && row.callerName !== row.callerNumber"> {{ row.callerName }}</span></template>
        </el-table-column>
        <el-table-column label="被叫" prop="destination" min-width="110" show-overflow-tooltip />
        <el-table-column label="方向" prop="direction" width="80" />
        <el-table-column label="状态" width="130">
          <template #default="{ row }">
            <div>{{ row.callState ?? '-' }}</div>
            <div class="muted">{{ row.state }}</div>
          </template>
        </el-table-column>
        <el-table-column label="创建时间" width="160" prop="createdAt" />
        <el-table-column label="时长" width="100">
          <template #default="{ row }">{{ fmtDuration(row.durationSeconds) }}</template>
        </el-table-column>
        <el-table-column label="Profile / 网关" width="130" show-overflow-tooltip>
          <template #default="{ row }">{{ row.gateway ? '网关 ' + row.gateway : row.profile ?? '-' }}</template>
        </el-table-column>
        <el-table-column label="Codec" width="110" show-overflow-tooltip>
          <template #default="{ row }">{{ row.readCodec ?? '-' }}{{ row.writeCodec && row.writeCodec !== row.readCodec ? '/' + row.writeCodec : '' }}</template>
        </el-table-column>
        <el-table-column label="应用" prop="application" width="110" show-overflow-tooltip />
        <el-table-column label="操作" width="150" fixed="right">
          <template #default="{ row }">
            <el-button link type="primary" size="small" @click="openDetail(row as any)">详情</el-button>
            <el-button v-perm="'call:hangup'" link type="danger" size="small" @click="hangup(row.nodeId, row.uuid)">挂断</el-button>
          </template>
        </el-table-column>
      </el-table>
    </el-card>

    <ChannelDetail v-model="detailVisible" :node-id="detailNode" :uuid="detailUuid" @changed="load(true)" />
  </div>
</template>

<script setup lang="ts">
import { onMounted, onUnmounted, reactive, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import { api } from '@/api/http'
import { useScopeStore } from '@/stores/scope'
import { fmtDuration, fmtTime } from '@/utils/format'
import type { ChannelRow, NodeError } from '@/api/types'
import NodeErrors from '@/components/NodeErrors.vue'
import ChannelDetail from './ChannelDetail.vue'

interface ChannelList { rows: ChannelRow[]; errors: NodeError[]; truncated: boolean; fetchedAt: string }

const scope = useScopeStore()
const q = reactive({ uuid: '', callerNumber: '', destination: '', state: '', keyword: '', callId: '' })
const result = ref<ChannelList | null>(null)
const loading = ref(false)
const interval = ref(10)
const detailVisible = ref(false)
const detailNode = ref(0)
const detailUuid = ref('')
let timer: number | undefined

async function load(refresh: boolean) {
  loading.value = true
  try {
    result.value = await api.get<ChannelList>('/calls/channels', { ...scope.params, ...q, refresh })
  } finally {
    loading.value = false
  }
}

async function locate() {
  const ids = await api.get<number[]>('/calls/locate', { uuid: q.uuid.trim() })
  if (!ids.length) {
    ElMessage.warning('在可访问的在线节点中未找到该 Channel')
    return
  }
  detailNode.value = ids[0]
  detailUuid.value = q.uuid.trim()
  detailVisible.value = true
}

function openDetail(row: ChannelRow) {
  detailNode.value = row.nodeId
  detailUuid.value = row.uuid
  detailVisible.value = true
}

async function hangup(nodeId: number, uuid: string) {
  try {
    const r = await api.post<string>(`/calls/${nodeId}/${uuid}/hangup`, {})
    ElMessage.success(`已挂断：${r}`)
    load(true)
  } catch {
    /* 已提示或已取消 */
  }
}

function schedule() {
  window.clearInterval(timer)
  if (interval.value > 0) timer = window.setInterval(() => !detailVisible.value && load(false), interval.value * 1000)
}

watch(interval, schedule)
watch(() => scope.params, () => load(false), { deep: true })
onMounted(() => {
  load(false)
  schedule()
})
onUnmounted(() => window.clearInterval(timer))
</script>
