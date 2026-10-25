<template>
  <div class="page">
    <el-card shadow="never">
      <div class="toolbar">
        <div v-for="s in severities" :key="s" class="stat">
          <SeverityTag :severity="s" />
          <b>{{ summary?.bySeverity[s] ?? 0 }}</b>
        </div>
        <el-divider direction="vertical" />
        <span class="muted">告警中 {{ summary?.firing ?? 0 }}，未确认 {{ summary?.unacked ?? 0 }}，维护中节点 {{ summary?.maintenanceNodes ?? 0 }}</span>
        <div class="spacer" />
        <span class="muted">最近评估 {{ fmtAgo(summary?.engine.lastEvalAt ?? null) }}</span>
        <el-button icon="Refresh" @click="reload">刷新</el-button>
      </div>
      <el-alert v-if="summary?.engine.lastError" type="error" :closable="false" show-icon style="margin-top: 8px"
                :title="`告警评估异常：${summary.engine.lastError}`" description="平台会在下个评估周期重试；期间告警状态可能不是最新。" />
      <div class="muted" style="margin-top: 6px">
        告警只读取平台已采集的运行态（不为评估告警额外查询 FreeSWITCH），数据缺失或过期时保持原状态；告警只在平台内展示，不对外推送通知。
      </div>
    </el-card>

    <el-card shadow="never">
      <el-tabs v-model="tab" @tab-change="onTab">
        <el-tab-pane label="当前告警" name="active">
          <el-table :data="active" size="small" border v-loading="loading.active">
            <el-table-column label="级别" width="70"><template #default="{ row }"><SeverityTag :severity="row.severity" /></template></el-table-column>
            <el-table-column label="告警" min-width="150">
              <template #default="{ row }">{{ row.ruleName }}<div class="muted">{{ row.typeLabel }}</div></template>
            </el-table-column>
            <el-table-column prop="nodeName" label="节点" width="130" />
            <el-table-column label="对象" width="140" show-overflow-tooltip>
              <template #default="{ row }">{{ row.objectKey === '-' ? '节点' : row.objectKey }}</template>
            </el-table-column>
            <el-table-column prop="message" label="说明" min-width="260" show-overflow-tooltip />
            <el-table-column label="当前值" width="90"><template #default="{ row }">{{ row.lastValue ?? '-' }}</template></el-table-column>
            <el-table-column label="触发时间" width="160"><template #default="{ row }">{{ fmtTime(row.firedAt) }}</template></el-table-column>
            <el-table-column label="次数" width="60"><template #default="{ row }">{{ row.occurrence }}</template></el-table-column>
            <el-table-column label="处理" width="150">
              <template #default="{ row }">
                <el-tag v-if="row.inMaintenance" size="small" type="info" disable-transitions>维护中</el-tag>
                <span v-if="row.acked" class="muted" :title="row.ackComment ?? ''">{{ row.ackedBy }} 已确认</span>
                <el-button v-else-if="auth.has('alarm:manage')" link type="primary" size="small" @click="ack(row as AlarmRecord)">确认</el-button>
                <span v-else class="muted">未确认</span>
              </template>
            </el-table-column>
          </el-table>
          <el-empty v-if="!loading.active && !active.length" description="当前没有告警" :image-size="60" />
        </el-tab-pane>

        <el-tab-pane label="历史记录" name="records">
          <div class="toolbar" style="margin-bottom: 8px">
            <el-select v-model="q.status" placeholder="状态" clearable style="width: 110px">
              <el-option label="告警中" value="FIRING" /><el-option label="已恢复" value="RESOLVED" />
            </el-select>
            <el-select v-model="q.severity" placeholder="级别" clearable style="width: 100px">
              <el-option v-for="s in severities" :key="s" :label="severityMeta[s].label" :value="s" />
            </el-select>
            <el-select v-model="q.alarmType" placeholder="类型" clearable style="width: 160px">
              <el-option v-for="t in types" :key="t.type" :label="t.label" :value="t.type" />
            </el-select>
            <el-select v-model="q.nodeId" placeholder="节点" clearable filterable style="width: 160px">
              <el-option v-for="n in scope.nodes" :key="n.node.id" :label="n.node.name" :value="n.node.id" />
            </el-select>
            <el-date-picker v-model="q.range" type="datetimerange" value-format="YYYY-MM-DDTHH:mm:ss" start-placeholder="触发起" end-placeholder="触发止" style="width: 340px" />
            <el-button type="primary" icon="Search" @click="loadRecords(1)">查询</el-button>
          </div>
          <el-table :data="records.records" size="small" border v-loading="loading.records">
            <el-table-column label="级别" width="70"><template #default="{ row }"><SeverityTag :severity="row.severity" /></template></el-table-column>
            <el-table-column label="告警" min-width="140"><template #default="{ row }">{{ row.ruleName }}</template></el-table-column>
            <el-table-column prop="nodeName" label="节点" width="120" />
            <el-table-column label="对象" width="130" show-overflow-tooltip><template #default="{ row }">{{ row.objectKey === '-' ? '节点' : row.objectKey }}</template></el-table-column>
            <el-table-column prop="message" label="说明" min-width="220" show-overflow-tooltip />
            <el-table-column label="状态" width="80">
              <template #default="{ row }"><el-tag size="small" :type="row.status === 'FIRING' ? 'danger' : 'success'" disable-transitions>{{ row.status === 'FIRING' ? '告警中' : '已恢复' }}</el-tag></template>
            </el-table-column>
            <el-table-column label="触发 / 恢复" width="170">
              <template #default="{ row }">{{ fmtTime(row.firedAt) }}<div class="muted">{{ row.resolvedAt ? fmtTime(row.resolvedAt) : '-' }}</div></template>
            </el-table-column>
            <el-table-column label="持续" width="90"><template #default="{ row }">{{ fmtDuration(row.durationSec) }}</template></el-table-column>
            <el-table-column prop="resolveReason" label="恢复原因" min-width="160" show-overflow-tooltip />
            <el-table-column label="确认" width="120" show-overflow-tooltip>
              <template #default="{ row }">{{ row.acked ? `${row.ackedBy}${row.ackComment ? '：' + row.ackComment : ''}` : '-' }}</template>
            </el-table-column>
          </el-table>
          <el-pagination style="margin-top: 8px" layout="total, prev, pager, next" :total="records.total" :page-size="20"
                         :current-page="records.page" @current-change="loadRecords" />
        </el-tab-pane>

        <el-tab-pane label="维护窗口" name="maintenance">
          <div v-if="auth.has('alarm:manage')" class="toolbar" style="margin-bottom: 8px">
            <el-select v-model="mform.nodeId" placeholder="节点" filterable style="width: 180px">
              <el-option v-for="n in scope.nodes" :key="n.node.id" :label="n.node.name" :value="n.node.id" />
            </el-select>
            <el-input v-model="mform.reason" placeholder="维护原因（必填）" style="width: 240px" />
            <el-select v-model="mform.hours" style="width: 120px">
              <el-option v-for="h in [1, 2, 4, 8, 24, 72]" :key="h" :label="`${h} 小时`" :value="h" />
            </el-select>
            <el-button type="primary" :disabled="!mform.nodeId || !mform.reason.trim()" @click="startMaintenance">开始维护</el-button>
            <span class="muted">维护期间不产生该节点的新告警，已有告警继续按条件恢复。</span>
          </div>
          <el-table :data="windows.records" size="small" border v-loading="loading.maintenance">
            <el-table-column prop="nodeName" label="节点" width="140" />
            <el-table-column prop="reason" label="原因" min-width="200" show-overflow-tooltip />
            <el-table-column label="时间" min-width="300">
              <template #default="{ row }">{{ fmtTime(row.startsAt) }} ~ {{ fmtTime(row.endsAt) }}
                <span v-if="row.endedEarlyAt" class="muted">（{{ fmtTime(row.endedEarlyAt) }} 提前结束）</span></template>
            </el-table-column>
            <el-table-column prop="createdBy" label="创建人" width="100" />
            <el-table-column label="状态" width="150">
              <template #default="{ row }">
                <el-tag size="small" :type="row.active ? 'warning' : 'info'" disable-transitions>{{ row.active ? '维护中' : '已结束 / 未开始' }}</el-tag>
                <el-button v-if="row.active && auth.has('alarm:manage')" link type="danger" size="small" @click="endMaintenance(row as MaintenanceWindow)">结束</el-button>
              </template>
            </el-table-column>
          </el-table>
          <el-pagination style="margin-top: 8px" layout="total, prev, pager, next" :total="windows.total" :page-size="20"
                         :current-page="windows.page" @current-change="loadWindows" />
        </el-tab-pane>
      </el-tabs>
    </el-card>
  </div>
</template>

<script setup lang="ts">
import { onMounted, onUnmounted, reactive, ref } from 'vue'
import { useRoute } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import { api } from '@/api/http'
import { useAuthStore } from '@/stores/auth'
import { useScopeStore } from '@/stores/scope'
import { fmtAgo, fmtDuration, fmtTime, severityMeta } from '@/utils/format'
import type { AlarmRecord, AlarmRuleType, AlarmSummary, MaintenanceWindow, PageResult } from '@/api/types'
import SeverityTag from '@/components/SeverityTag.vue'

const severities = ['CRITICAL', 'WARNING', 'INFO'] as const
const route = useRoute()
const auth = useAuthStore()
const scope = useScopeStore()
const tab = ref((route.query.tab as string) || 'active')
const summary = ref<AlarmSummary | null>(null)
const active = ref<AlarmRecord[]>([])
const types = ref<AlarmRuleType[]>([])
const records = ref<PageResult<AlarmRecord>>({ total: 0, page: 1, size: 20, records: [] })
const windows = ref<PageResult<MaintenanceWindow>>({ total: 0, page: 1, size: 20, records: [] })
const loading = reactive({ active: false, records: false, maintenance: false })
const q = reactive({
  status: '', severity: '', alarmType: '',
  nodeId: (route.query.nodeId ? Number(route.query.nodeId) : null) as number | null,
  range: null as [string, string] | null
})
const mform = reactive({ nodeId: (route.query.nodeId ? Number(route.query.nodeId) : null) as number | null, reason: '', hours: 2 })
let timer: number | undefined

async function loadSummary() {
  summary.value = await api.get<AlarmSummary>('/alarms/summary', undefined, true).catch(() => summary.value)
}

async function loadActive() {
  loading.active = true
  try {
    active.value = await api.get<AlarmRecord[]>('/alarms/active', undefined, true)
  } catch { /* 保留上次结果 */ } finally {
    loading.active = false
  }
}

async function loadRecords(page = 1) {
  loading.records = true
  try {
    records.value = await api.get<PageResult<AlarmRecord>>('/alarms/records', {
      page, size: 20, status: q.status, severity: q.severity, alarmType: q.alarmType, nodeId: q.nodeId ?? undefined,
      from: q.range?.[0], to: q.range?.[1]
    })
  } catch { /* 已提示 */ } finally {
    loading.records = false
  }
}

async function loadWindows(page = 1) {
  loading.maintenance = true
  try {
    windows.value = await api.get<PageResult<MaintenanceWindow>>('/alarms/maintenance', { page, size: 20 })
  } catch { /* 已提示 */ } finally {
    loading.maintenance = false
  }
}

function onTab(name: string | number) {
  if (name === 'records') loadRecords(1)
  if (name === 'maintenance') loadWindows(1)
}

function reload() {
  loadSummary()
  loadActive()
  onTab(tab.value)
}

async function ack(row: AlarmRecord) {
  let comment = ''
  try {
    const r = await ElMessageBox.prompt(`确认告警「${row.ruleName}」（${row.nodeName}）。确认只记录处理人，告警仍按条件自动恢复。`, '确认告警', {
      inputPlaceholder: '处理说明（可选）', confirmButtonText: '确认', cancelButtonText: '取消'
    })
    comment = r.value ?? ''
  } catch {
    return
  }
  try {
    await api.post(`/alarms/records/${row.id}/ack`, { comment })
    ElMessage.success('已确认')
    reload()
  } catch { /* 已提示 */ }
}

async function startMaintenance() {
  if (!mform.nodeId) return
  try {
    await api.post('/alarms/maintenance', {
      nodeId: mform.nodeId, reason: mform.reason.trim(), durationMin: mform.hours * 60
    })
    ElMessage.success('已开始维护')
    mform.reason = ''
    loadWindows(1)
    loadSummary()
  } catch { /* 已提示 */ }
}

async function endMaintenance(row: MaintenanceWindow) {
  try {
    await api.post(`/alarms/maintenance/${row.id}/end`)
    ElMessage.success('维护已结束')
    loadWindows(windows.value.page)
    loadSummary()
  } catch { /* 已提示 */ }
}

onMounted(async () => {
  await scope.refresh()
  types.value = await api.get<AlarmRuleType[]>('/alarms/rule-types', undefined, true).catch(() => [])
  reload()
  timer = window.setInterval(() => {
    loadSummary()
    if (tab.value === 'active') loadActive()
  }, 30_000)
})
onUnmounted(() => window.clearInterval(timer))
</script>

<style scoped>
.stat { display: inline-flex; align-items: center; gap: 6px; margin-right: 8px; }
.stat b { font-size: 18px; }
</style>
