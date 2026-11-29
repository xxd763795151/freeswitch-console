<template>
  <div class="page" v-loading="loading && !data">
    <div class="toolbar">
      <span class="muted">数据来自平台运行态缓存，{{ updatedText }}</span>
      <div class="spacer" />
      <el-switch v-model="autoRefresh" active-text="自动刷新(15s)" />
      <el-button icon="Refresh" @click="load" :loading="loading">刷新</el-button>
    </div>

    <div class="stat-grid" v-if="data">
      <div class="stat clickable" @click="go('/nodes')">
        <div class="label">节点总数</div>
        <div class="value">{{ data.total }}</div>
      </div>
      <div class="stat clickable" @click="go('/nodes', { status: 'ONLINE_ONLY' })">
        <div class="label">在线节点</div>
        <div class="value ok">{{ data.online }}</div>
      </div>
      <div class="stat clickable" @click="go('/nodes', { status: 'OFFLINE_ONLY' })">
        <div class="label">离线 / 异常节点</div>
        <div class="value" :class="{ bad: data.offline > 0 }">{{ data.offline }}</div>
        <div class="muted" v-if="data.disabled">另有 {{ data.disabled }} 个已禁用</div>
      </div>
      <div class="stat clickable" @click="go('/calls')">
        <div class="label">当前 Channel</div>
        <div class="value">{{ data.channels }}</div>
      </div>
      <div class="stat clickable" @click="go('/calls')">
        <div class="label">当前 Call</div>
        <div class="value">{{ data.calls }}</div>
      </div>
      <div class="stat clickable" @click="go('/monitor')">
        <div class="label">当前 SPS</div>
        <div class="value">{{ data.sps }}</div>
      </div>
      <div class="stat clickable" @click="go('/sip/gateways')">
        <div class="label">网关 正常 / 异常</div>
        <div class="value">
          <span class="ok-text">{{ data.gatewayTotal - data.gatewayAbnormal }}</span>
          <span class="muted"> / </span>
          <span :class="{ 'bad-text': data.gatewayAbnormal > 0 }">{{ data.gatewayAbnormal }}</span>
        </div>
      </div>
      <div v-if="alarms" class="stat clickable" @click="go('/monitor/alarms')">
        <div class="label">告警中（严重 / 警告）</div>
        <div class="value">
          <span :class="{ 'bad-text': alarms.bySeverity.CRITICAL > 0 }">{{ alarms.bySeverity.CRITICAL }}</span>
          <span class="muted"> / </span>
          <span :class="{ 'warn-text': alarms.bySeverity.WARNING > 0 }">{{ alarms.bySeverity.WARNING }}</span>
        </div>
        <div class="muted">未确认 {{ alarms.unacked }}{{ alarms.maintenanceNodes ? `，维护中节点 ${alarms.maintenanceNodes}` : '' }}</div>
      </div>
    </div>

    <el-card v-if="alarms && alarms.latest.length" shadow="never">
      <template #header>
        <div class="toolbar"><span class="card-title">当前告警</span><div class="spacer" /><el-link type="primary" @click="go('/monitor/alarms')">全部告警</el-link></div>
      </template>
      <el-table :data="alarms.latest" size="small" :show-header="false">
        <el-table-column width="70"><template #default="{ row }"><SeverityTag :severity="row.severity" /></template></el-table-column>
        <el-table-column width="140"><template #default="{ row }"><b>{{ row.nodeName }}</b></template></el-table-column>
        <el-table-column show-overflow-tooltip><template #default="{ row }">{{ row.ruleName }}：{{ row.message }}</template></el-table-column>
        <el-table-column width="170"><template #default="{ row }"><span class="muted">{{ fmtTime(row.firedAt) }}{{ row.acked ? ' · 已确认' : '' }}</span></template></el-table-column>
      </el-table>
    </el-card>

    <el-row :gutter="12" v-if="data">
      <el-col :xs="24" :lg="14">
        <el-card shadow="never">
          <template #header><div class="card-title">并发趋势（最近 1 小时）</div></template>
          <TrendChart :series="trendSeries" :height="280" />
        </el-card>
      </el-col>
      <el-col :xs="24" :lg="10">
        <el-card shadow="never" class="recent">
          <template #header><div class="card-title">最近操作</div></template>
          <el-empty v-if="!data.recentOperations" description="无审计查看权限" :image-size="60" />
          <el-table v-else :data="data.recentOperations" size="small" :show-header="false" height="280">
            <el-table-column width="150">
              <template #default="{ row }"><span class="muted">{{ fmtTime(row.createdAt) }}</span></template>
            </el-table-column>
            <el-table-column show-overflow-tooltip>
              <template #default="{ row }">
                <el-tag size="small" :type="row.success ? 'success' : 'danger'">{{ row.opType }}</el-tag>
                {{ row.username }} {{ row.nodeName ? '@' + row.nodeName : '' }} {{ row.target }}
              </template>
            </el-table-column>
          </el-table>
        </el-card>
      </el-col>
    </el-row>

    <el-card shadow="never" v-if="data">
      <template #header><div class="card-title">节点运行状态</div></template>
      <el-table :data="data.nodes" size="small" @row-click="(r: any) => go('/nodes/' + r.id)" class="clickable-rows">
        <el-table-column label="节点" min-width="140">
          <template #default="{ row }">
            <b>{{ row.name }}</b>
            <div class="muted">{{ row.host }}:{{ row.port }}</div>
          </template>
        </el-table-column>
        <el-table-column label="状态" width="100">
          <template #default="{ row }"><StateTag :state="row.runtime.connection.state" /></template>
        </el-table-column>
        <el-table-column label="版本" min-width="140" show-overflow-tooltip>
          <template #default="{ row }">{{ row.runtime.status?.version ?? row.runtime.version ?? '-' }}</template>
        </el-table-column>
        <el-table-column label="运行时长" width="140">
          <template #default="{ row }">{{ fmtDuration(row.runtime.status?.uptimeSeconds) }}</template>
        </el-table-column>
        <el-table-column label="Channel / Call" width="120" align="center">
          <template #default="{ row }">{{ row.runtime.channels ?? '-' }} / {{ row.runtime.calls ?? '-' }}</template>
        </el-table-column>
        <el-table-column label="SPS" width="70" align="center">
          <template #default="{ row }">{{ row.runtime.status?.sps ?? '-' }}</template>
        </el-table-column>
        <el-table-column label="会话上限" width="90" align="center">
          <template #default="{ row }">{{ row.runtime.status?.maxSessions ?? '-' }}</template>
        </el-table-column>
        <el-table-column label="网关异常" width="90" align="center">
          <template #default="{ row }">
            <span :class="{ 'bad-text': row.runtime.gatewayAbnormal > 0 }">{{ row.runtime.gatewayAbnormal }}</span>
            <span class="muted"> / {{ row.runtime.gatewayTotal }}</span>
          </template>
        </el-table-column>
        <el-table-column label="ESL 耗时" width="90" align="center">
          <template #default="{ row }">{{ row.runtime.lane.avgLatencyMs ? row.runtime.lane.avgLatencyMs + 'ms' : '-' }}</template>
        </el-table-column>
        <el-table-column label="最近异常" min-width="200" show-overflow-tooltip>
          <template #default="{ row }"><span class="muted">{{ row.runtime.connection.lastError ?? '' }}</span></template>
        </el-table-column>
      </el-table>
    </el-card>
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { api } from '@/api/http'
import { useAuthStore } from '@/stores/auth'
import { useScopeStore } from '@/stores/scope'
import { fmtDuration, fmtTime } from '@/utils/format'
import type { AlarmSummary, AuditEntry, RuntimeSnapshot, Series, Trend } from '@/api/types'
import SeverityTag from '@/components/SeverityTag.vue'
import StateTag from '@/components/StateTag.vue'
import TrendChart from '@/components/TrendChart.vue'

interface DashboardData {
  total: number
  online: number
  offline: number
  disabled: number
  channels: number
  calls: number
  sps: number
  gatewayTotal: number
  gatewayAbnormal: number
  nodes: Array<{ id: number; name: string; host: string; port: number; enabled: boolean; runtime: RuntimeSnapshot }>
  trend: Trend
  recentOperations: AuditEntry[] | null
}

const router = useRouter()
const scope = useScopeStore()
const auth = useAuthStore()
const data = ref<DashboardData | null>(null)
const alarms = ref<AlarmSummary | null>(null)
const loading = ref(false)
const autoRefresh = ref(true)
const updatedAt = ref(0)
const now = ref(Date.now())
let timer: number | undefined
let clock: number | undefined

const updatedText = computed(() => {
  if (!updatedAt.value) return '加载中'
  const s = Math.round((now.value - updatedAt.value) / 1000)
  return s < 2 ? '刚刚更新' : `${s} 秒前更新`
})

const trendSeries = computed<Series[]>(() => {
  const pts = data.value?.trend.points ?? []
  return [
    { name: 'Channel', data: pts.map(p => [p.time, p.channels]), color: '#409eff', area: true },
    { name: 'Channel 峰值', data: pts.map(p => [p.time, p.channelsMax]), color: '#a0cfff' },
    { name: 'Call', data: pts.map(p => [p.time, p.calls]), color: '#67c23a' }
  ]
})

async function load() {
  loading.value = true
  if (auth.has('alarm:view')) {
    api.get<AlarmSummary>('/alarms/summary', undefined, true).then(s => (alarms.value = s)).catch(() => null)
  }
  try {
    data.value = await api.get<DashboardData>('/dashboard', scope.params)
    updatedAt.value = Date.now()
  } finally {
    loading.value = false
  }
}

function go(path: string, query?: Record<string, string>) {
  router.push({ path, query })
}

watch(() => scope.params, load, { deep: true })
watch(autoRefresh, v => {
  window.clearInterval(timer)
  if (v) timer = window.setInterval(load, 15_000)
})

onMounted(() => {
  load()
  timer = window.setInterval(load, 15_000)
  clock = window.setInterval(() => (now.value = Date.now()), 1000)
})
onUnmounted(() => {
  window.clearInterval(timer)
  window.clearInterval(clock)
})
</script>

<style scoped>
.ok-text { color: #67c23a; }
.bad-text { color: #f56c6c; font-weight: 600; }
.warn-text { color: #e6a23c; font-weight: 600; }
.clickable-rows :deep(tr) { cursor: pointer; }
</style>
