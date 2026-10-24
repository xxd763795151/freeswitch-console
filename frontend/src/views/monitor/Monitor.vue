<template>
  <div class="page">
    <el-card shadow="never">
      <div class="toolbar">
        <el-radio-group v-model="range" @change="loadTrend">
          <el-radio-button value="1h">最近 1 小时</el-radio-button>
          <el-radio-button value="24h">最近 24 小时</el-radio-button>
          <el-radio-button value="7d">最近 7 天</el-radio-button>
        </el-radio-group>
        <span class="muted">范围：{{ scopeText }}（顶部「节点范围」切换）</span>
        <div class="spacer" />
        <el-button icon="Refresh" @click="loadAll">刷新</el-button>
      </div>
    </el-card>

    <el-row :gutter="12">
      <el-col :xs="24" :lg="12">
        <el-card shadow="never"><template #header><div class="card-title">Channel / Call</div></template>
          <TrendChart :series="s.concurrency" :bucket-ms="trend?.bucketMs" />
        </el-card>
      </el-col>
      <el-col :xs="24" :lg="12">
        <el-card shadow="never"><template #header><div class="card-title">SPS（会话创建速率）</div></template>
          <TrendChart :series="s.sps" :bucket-ms="trend?.bucketMs" />
        </el-card>
      </el-col>
      <el-col :xs="24" :lg="12" style="margin-top: 12px">
        <el-card shadow="never"><template #header><div class="card-title">在线节点 / 网关异常</div></template>
          <TrendChart :series="s.health" :bucket-ms="trend?.bucketMs" />
        </el-card>
      </el-col>
      <el-col :xs="24" :lg="12" style="margin-top: 12px">
        <el-card shadow="never"><template #header><div class="card-title">ESL API 平均耗时 / 重连次数</div></template>
          <TrendChart :series="s.esl" :bucket-ms="trend?.bucketMs" />
        </el-card>
      </el-col>
    </el-row>

    <el-card shadow="never">
      <template #header>
        <div class="card-title">当前指标 <span class="muted">平台写入队列 {{ platform?.queued ?? '-' }} / {{ platform?.capacity ?? '-' }}，已丢弃 {{ platform?.dropped ?? 0 }}{{ platform?.pausedUntil ? '，数据库异常暂停写入至 ' + fmtTime(platform.pausedUntil) : '' }}</span></div>
      </template>
      <el-table :data="current" size="small">
        <el-table-column prop="nodeName" label="节点" width="140" />
        <el-table-column label="ESL" width="100"><template #default="{ row }"><StateTag :state="row.runtime.connection.state" /></template></el-table-column>
        <el-table-column label="运行时长" width="140"><template #default="{ row }">{{ fmtDuration(row.runtime.status?.uptimeSeconds) }}</template></el-table-column>
        <el-table-column label="Channel" width="90" align="center"><template #default="{ row }">{{ row.runtime.channels ?? '-' }}</template></el-table-column>
        <el-table-column label="Call" width="80" align="center"><template #default="{ row }">{{ row.runtime.calls ?? '-' }}</template></el-table-column>
        <el-table-column label="SPS / 上限" width="110" align="center"><template #default="{ row }">{{ row.runtime.status?.sps ?? '-' }} / {{ row.runtime.status?.spsMax ?? '-' }}</template></el-table-column>
        <el-table-column label="最大会话" width="90" align="center"><template #default="{ row }">{{ row.runtime.status?.maxSessions ?? '-' }}</template></el-table-column>
        <el-table-column label="使用率" width="140">
          <template #default="{ row }">
            <el-progress v-if="row.runtime.status?.maxSessions" :percentage="usage(row as any)" :stroke-width="10" :status="usage(row as any) > 80 ? 'exception' : undefined" />
            <span v-else>-</span>
          </template>
        </el-table-column>
        <el-table-column label="Profile" min-width="140">
          <template #default="{ row }">
            <el-tag v-for="p in row.runtime.profiles ?? []" :key="p.name" size="small" :type="p.state.startsWith('RUNNING') ? 'success' : 'danger'" style="margin: 2px">{{ p.name }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="网关 异常/总数" width="120" align="center"><template #default="{ row }">{{ row.runtime.gatewayAbnormal }} / {{ row.runtime.gatewayTotal }}</template></el-table-column>
        <el-table-column label="API 耗时" width="90" align="center"><template #default="{ row }">{{ row.runtime.lane.avgLatencyMs || '-' }}ms</template></el-table-column>
        <el-table-column label="重连次数" width="90" align="center"><template #default="{ row }">{{ row.runtime.connection.reconnectCount }}</template></el-table-column>
      </el-table>
    </el-card>
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref, watch } from 'vue'
import { api } from '@/api/http'
import { useScopeStore } from '@/stores/scope'
import { fmtDuration, fmtTime } from '@/utils/format'
import type { RuntimeSnapshot, Series, Trend } from '@/api/types'
import TrendChart from '@/components/TrendChart.vue'
import StateTag from '@/components/StateTag.vue'

interface NodeMetric { nodeId: number; nodeName: string; runtime: RuntimeSnapshot }
interface Platform { queued: number; capacity: number; dropped: number; consecutiveFailures: number; lastError: string | null; pausedUntil: string | null }

const scope = useScopeStore()
const range = ref('1h')
const trend = ref<Trend | null>(null)
const current = ref<NodeMetric[]>([])
const platform = ref<Platform | null>(null)
let timer: number | undefined

const scopeText = computed(() => scope.nodeId ? `节点 ${scope.nodeName(scope.nodeId)}`
  : scope.groupId ? `分组 ${scope.groups.find(g => g.id === scope.groupId)?.name ?? ''}` : '全部节点')

const s = computed(() => {
  const p = trend.value?.points ?? []
  const pick = (f: (x: (typeof p)[number]) => number | null) => p.map(x => [x.time, f(x)] as [number, number | null])
  return {
    concurrency: [
      { name: 'Channel(均值)', data: pick(x => x.channels), color: '#409eff', area: true },
      { name: 'Channel(峰值)', data: pick(x => x.channelsMax), color: '#a0cfff' },
      { name: 'Call', data: pick(x => x.calls), color: '#67c23a' }
    ] as Series[],
    sps: [
      { name: 'SPS(均值)', data: pick(x => x.sps), color: '#e6a23c', area: true },
      { name: 'SPS(峰值)', data: pick(x => x.spsMax), color: '#f3d19e' }
    ] as Series[],
    health: [
      { name: '在线节点', data: pick(x => x.onlineNodes), color: '#67c23a' },
      { name: '网关异常', data: pick(x => x.gatewayDown), color: '#f56c6c' }
    ] as Series[],
    esl: [
      { name: 'API 耗时(ms)', data: pick(x => x.apiLatencyMs), color: '#909399' },
      { name: '重连次数', data: pick(x => x.reconnects), color: '#f56c6c' }
    ] as Series[]
  }
})

function usage(row: NodeMetric) {
  const max = row.runtime.status?.maxSessions ?? 0
  return max ? Math.min(100, Math.round(((row.runtime.channels ?? 0) / max) * 100)) : 0
}

async function loadTrend() {
  trend.value = await api.get<Trend>('/monitor/trend', { ...scope.params, range: range.value })
}

async function loadAll() {
  const [c, p] = await Promise.all([
    api.get<NodeMetric[]>('/monitor/current', scope.params),
    api.get<Platform>('/monitor/platform', undefined, true).catch(() => null)
  ])
  current.value = c
  platform.value = p
  await loadTrend()
}

watch(() => scope.params, loadAll, { deep: true })
onMounted(() => {
  loadAll()
  timer = window.setInterval(loadAll, 60_000)
})
onUnmounted(() => window.clearInterval(timer))
</script>
