<template>
  <div class="page" v-loading="loading && !detail">
    <template v-if="detail">
      <el-card shadow="never">
        <div class="toolbar">
          <el-button icon="ArrowLeft" link @click="router.push('/nodes')">返回</el-button>
          <span class="node-name">{{ detail.node.name }}</span>
          <StateTag :state="rt.connection.state" />
          <span class="mono muted">{{ detail.node.host }}:{{ detail.node.port }}</span>
          <el-tag v-if="rt.dataIncomplete" type="warning" size="small">事件曾丢失，数据可能不完整</el-tag>
          <div class="spacer" />
          <el-button icon="Refresh" @click="load">刷新</el-button>
          <el-button v-perm="'node:connect'" @click="reconnect" :disabled="!detail.node.enabled">重连</el-button>
          <el-button v-perm="'node:connect'" @click="disconnect" :disabled="!detail.node.enabled || rt.connection.state === 'OFFLINE'">断开</el-button>
        </div>
      </el-card>

      <div class="stat-grid">
        <div class="stat"><div class="label">当前 Channel</div><div class="value">{{ rt.channels ?? '-' }}</div></div>
        <div class="stat"><div class="label">当前 Call</div><div class="value">{{ rt.calls ?? '-' }}</div></div>
        <div class="stat"><div class="label">SPS（上限）</div><div class="value">{{ rt.status?.sps ?? '-' }}<span class="muted"> / {{ rt.status?.spsMax ?? '-' }}</span></div></div>
        <div class="stat"><div class="label">最大会话</div><div class="value">{{ rt.status?.maxSessions ?? '-' }}</div></div>
        <div class="stat"><div class="label">运行时长</div><div class="value small">{{ fmtDuration(rt.status?.uptimeSeconds) }}</div></div>
        <div class="stat"><div class="label">网关异常 / 总数</div><div class="value">{{ rt.gatewayAbnormal }}<span class="muted"> / {{ rt.gatewayTotal }}</span></div></div>
      </div>

      <el-card shadow="never">
        <el-tabs v-model="tab">
          <el-tab-pane label="基本信息" name="basic">
            <el-descriptions :column="2" border size="small">
              <el-descriptions-item label="节点名称">{{ detail.node.name }}</el-descriptions-item>
              <el-descriptions-item label="描述">{{ detail.node.description || '-' }}</el-descriptions-item>
              <el-descriptions-item label="地址">{{ detail.node.host }}:{{ detail.node.port }}</el-descriptions-item>
              <el-descriptions-item label="启用">{{ detail.node.enabled ? '是' : '否' }}</el-descriptions-item>
              <el-descriptions-item label="分组">{{ detail.node.groupIds.map(groupName).join('、') || '-' }}</el-descriptions-item>
              <el-descriptions-item label="标签">{{ detail.node.tags.join('、') || '-' }}</el-descriptions-item>
              <el-descriptions-item label="连接超时">{{ detail.node.connectTimeoutMs }} ms</el-descriptions-item>
              <el-descriptions-item label="命令超时">{{ detail.node.commandTimeoutMs }} ms</el-descriptions-item>
              <el-descriptions-item label="FreeSWITCH 版本" :span="2">{{ rt.version ?? rt.status?.version ?? '-' }}</el-descriptions-item>
              <el-descriptions-item label="累计会话">{{ rt.status?.sessionsSinceStartup ?? '-' }}</el-descriptions-item>
              <el-descriptions-item label="会话峰值 / 5分钟峰值">{{ rt.status?.sessionsPeak ?? '-' }} / {{ rt.status?.sessionsPeak5min ?? '-' }}</el-descriptions-item>
              <el-descriptions-item label="SPS 峰值 / 5分钟峰值">{{ rt.status?.spsPeak ?? '-' }} / {{ rt.status?.spsPeak5min ?? '-' }}</el-descriptions-item>
              <el-descriptions-item label="最低空闲 CPU">{{ rt.status?.idleCpu ?? '-' }}{{ rt.status?.idleCpu != null ? '%' : '' }}</el-descriptions-item>
              <el-descriptions-item label="状态更新">{{ fmtAgo(rt.statusAt) }}</el-descriptions-item>
              <el-descriptions-item label="计数更新">{{ fmtAgo(rt.countsAt) }}</el-descriptions-item>
              <el-descriptions-item label="创建时间">{{ fmtTime(detail.node.createdAt) }}</el-descriptions-item>
              <el-descriptions-item label="更新时间">{{ fmtTime(detail.node.updatedAt) }}</el-descriptions-item>
            </el-descriptions>
          </el-tab-pane>

          <el-tab-pane label="ESL 连接" name="esl">
            <el-descriptions :column="2" border size="small">
              <el-descriptions-item label="命令连接"><StateTag :state="rt.connection.state" /></el-descriptions-item>
              <el-descriptions-item label="事件连接">
                <el-tag size="small" :type="rt.connection.eventOnline ? 'success' : 'info'">{{ rt.connection.eventOnline ? '已订阅' : '未连接' }}</el-tag>
              </el-descriptions-item>
              <el-descriptions-item label="状态开始于">{{ fmtTime(rt.connection.stateSince) }}</el-descriptions-item>
              <el-descriptions-item label="最后连接成功">{{ fmtTime(rt.connection.lastConnectedAt) }}</el-descriptions-item>
              <el-descriptions-item label="重连次数">{{ rt.connection.reconnectCount }}</el-descriptions-item>
              <el-descriptions-item label="最近异常时间">{{ fmtTime(rt.connection.lastErrorAt) }}</el-descriptions-item>
              <el-descriptions-item label="最近异常原因" :span="2">{{ rt.connection.lastError ?? '-' }}</el-descriptions-item>
              <el-descriptions-item label="命令队列 / 执行中">{{ rt.lane.queued }} / {{ rt.lane.running }}</el-descriptions-item>
              <el-descriptions-item label="平均 / 最近耗时">{{ rt.lane.avgLatencyMs }} ms / {{ rt.lane.lastLatencyMs }} ms</el-descriptions-item>
              <el-descriptions-item label="已执行 / 失败 / 拒绝">{{ rt.lane.executed }} / {{ rt.lane.failed }} / {{ rt.lane.rejected }}</el-descriptions-item>
              <el-descriptions-item label="近期错误率">{{ (rt.lane.recentErrorRate * 100).toFixed(1) }}%</el-descriptions-item>
            </el-descriptions>
            <h4>后台采集</h4>
            <el-table :data="collectRows" size="small" border>
              <el-table-column prop="task" label="任务" width="120" />
              <el-table-column label="最近成功" width="160"><template #default="{ row }">{{ fmtAgo(row.lastSuccessAt) }}</template></el-table-column>
              <el-table-column prop="lastDurationMs" label="耗时(ms)" width="90" />
              <el-table-column prop="consecutiveFailures" label="连续失败" width="90" />
              <el-table-column label="最近错误" show-overflow-tooltip><template #default="{ row }">{{ row.lastError ?? '' }}</template></el-table-column>
            </el-table>
            <h4>连接状态记录</h4>
            <el-table :data="detail.connLogs" size="small" border max-height="320">
              <el-table-column label="时间" width="170"><template #default="{ row }">{{ fmtTime(row.createdAt) }}</template></el-table-column>
              <el-table-column label="变化" width="220"><template #default="{ row }">{{ row.fromState ?? '-' }} → {{ row.toState }}</template></el-table-column>
              <el-table-column prop="message" label="说明" show-overflow-tooltip />
            </el-table>
          </el-tab-pane>

          <el-tab-pane label="Sofia Profile" name="profiles">
            <el-alert v-if="rt.sofiaAvailable === false" type="info" :closable="false" title="该节点未加载 mod_sofia" />
            <el-table :data="rt.profiles ?? []" size="small" border>
              <el-table-column prop="name" label="Profile" width="160" />
              <el-table-column prop="state" label="状态" width="140" />
              <el-table-column label="SIP 地址" min-width="180"><template #default="{ row }">{{ row.sipIp }}:{{ row.sipPort }}</template></el-table-column>
              <el-table-column prop="gatewayCount" label="网关数" width="90" />
              <el-table-column prop="url" label="URL" min-width="220" show-overflow-tooltip />
            </el-table>
            <div class="muted" style="margin-top: 6px">更新于 {{ fmtAgo(rt.profilesAt) }}。<el-link type="primary" @click="goScoped('/sip/profiles')">查看 Profile 详情</el-link></div>
          </el-tab-pane>

          <el-tab-pane label="模块 / 能力" name="modules" lazy>
            <CapabilityPanel :node-id="id" />
          </el-tab-pane>

          <el-tab-pane v-if="auth.has('alarm:view')" label="告警 / 维护" name="alarms" lazy>
            <NodeAlarmPanel :node-id="id" />
          </el-tab-pane>

          <el-tab-pane label="最近操作" name="ops">
            <el-empty v-if="!detail.recentOperations" description="无审计查看权限" :image-size="60" />
            <el-table v-else :data="detail.recentOperations" size="small" border>
              <el-table-column label="时间" width="170"><template #default="{ row }">{{ fmtTime(row.createdAt) }}</template></el-table-column>
              <el-table-column prop="username" label="用户" width="110" />
              <el-table-column prop="opType" label="类型" width="150" />
              <el-table-column prop="target" label="对象" min-width="180" show-overflow-tooltip />
              <el-table-column label="结果" width="80"><template #default="{ row }"><el-tag size="small" :type="row.success ? 'success' : 'danger'">{{ row.success ? '成功' : '失败' }}</el-tag></template></el-table-column>
              <el-table-column prop="resultMsg" label="说明" min-width="180" show-overflow-tooltip />
            </el-table>
          </el-tab-pane>
        </el-tabs>
        <div class="toolbar" style="margin-top: 8px">
          <el-button v-perm="'call:view'" @click="goScoped('/calls')">查看该节点通话</el-button>
          <el-button v-perm="'gateway:view'" @click="goScoped('/sip/gateways')">查看该节点网关</el-button>
          <el-button v-perm="'log:view'" @click="goScoped('/logs')">实时日志</el-button>
          <el-button v-perm="'command:execute'" @click="goScoped('/console')">命令控制台</el-button>
          <el-button v-perm="'diagnose:run'" @click="router.push({ path: '/tools/health', query: { nodeId: String(id) } })">健康检查</el-button>
        </div>
      </el-card>
    </template>
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import { api } from '@/api/http'
import { useAuthStore } from '@/stores/auth'
import { useScopeStore } from '@/stores/scope'
import { fmtAgo, fmtDuration, fmtTime } from '@/utils/format'
import type { AuditEntry, ConnLog, NodeInfo, RuntimeSnapshot } from '@/api/types'
import StateTag from '@/components/StateTag.vue'
import CapabilityPanel from './CapabilityPanel.vue'
import NodeAlarmPanel from './NodeAlarmPanel.vue'

interface Detail { node: NodeInfo; runtime: RuntimeSnapshot; recentOperations: AuditEntry[] | null; connLogs: ConnLog[] }

const route = useRoute()
const router = useRouter()
const scope = useScopeStore()
const auth = useAuthStore()
const detail = ref<Detail | null>(null)
const loading = ref(false)
const tab = ref('basic')
const id = Number(route.params.id)
const rt = computed(() => detail.value!.runtime)
const collectRows = computed(() => Object.entries(detail.value?.runtime.collect ?? {}).map(([task, v]) => ({ task, ...v })))
let timer: number | undefined

function groupName(gid: number) {
  return scope.groups.find(g => g.id === gid)?.name ?? `#${gid}`
}

async function load() {
  loading.value = true
  try {
    detail.value = await api.get<Detail>(`/nodes/${id}`)
  } finally {
    loading.value = false
  }
}

async function reconnect() {
  await api.post(`/nodes/${id}/reconnect`)
  ElMessage.success('已发起重连')
  setTimeout(load, 1500)
}

async function disconnect() {
  await ElMessageBox.confirm('断开后平台将停止该节点的命令执行与采集，直到手动重连。不会影响 FreeSWITCH 呼叫业务。', '断开 ESL 连接', { type: 'warning' })
  await api.post(`/nodes/${id}/disconnect`)
  ElMessage.success('已断开')
  setTimeout(load, 500)
}

function goScoped(path: string) {
  scope.setScope(`n:${id}`)
  router.push(path)
}

onMounted(() => {
  load()
  timer = window.setInterval(load, 15_000)
})
onUnmounted(() => window.clearInterval(timer))
</script>

<style scoped>
.node-name { font-size: 18px; font-weight: 600; }
.value.small { font-size: 18px; }
h4 { margin: 16px 0 8px; }
</style>
