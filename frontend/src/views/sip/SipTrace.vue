<template>
  <el-row :gutter="12">
    <el-col :xs="24" :lg="8">
      <div class="page">
        <el-card shadow="never">
          <template #header><span class="card-title">SIP Trace</span></template>
          <el-form label-width="70px">
            <el-form-item label="节点">
              <el-select v-model="form.nodeId" filterable style="width: 100%" @change="loadStatus">
                <el-option v-for="n in scope.scopedNodes" :key="n.node.id" :label="n.node.name" :value="n.node.id" :disabled="!n.runtime.online" />
              </el-select>
            </el-form-item>
            <template v-if="status">
              <el-form-item label="日志级别">
                <el-tag v-if="status.coreLogLevel" size="small" :type="status.coreLevelOk ? 'success' : 'danger'" disable-transitions>
                  核心 {{ status.coreLogLevel }}
                </el-tag>
                <span v-else class="muted">未知</span>
                <span class="muted" style="margin-left: 8px">SIP Trace 节点 {{ status.activeNodes }} / {{ status.maxNodes }}，本节点会话 {{ status.activeOnNode }} / {{ status.maxSessionsPerNode }}</span>
              </el-form-item>
              <el-form-item label="Profile">
                <div class="profiles">
                  <div v-for="p in status.profiles" :key="p.name" class="toolbar">
                    <b>{{ p.name }}</b>
                    <el-tag size="small" :type="p.running ? 'success' : 'info'" disable-transitions>{{ p.running ? '运行中' : '未运行' }}</el-tag>
                    <el-tag v-if="p.platformOn" size="small" type="warning" disable-transitions>平台已开启 · {{ p.managedSessions }} 个会话</el-tag>
                    <el-tag v-if="p.captureSessions" size="small" disable-transitions>仅捕获 · {{ p.captureSessions }}</el-tag>
                    <el-tag v-if="p.offPending" size="small" type="danger" disable-transitions>平台开启的跟踪待关闭</el-tag>
                  </div>
                  <span v-if="!status.profiles.length" class="muted">未获取到 Profile</span>
                </div>
              </el-form-item>
            </template>
            <template v-if="auth.has('trace:control')">
              <el-form-item label="跟踪">
                <el-select v-model="form.profile" filterable allow-create default-first-option style="width: 100%" placeholder="选择或输入 Profile">
                  <el-option v-for="p in status?.profiles ?? []" :key="p.name" :label="p.name" :value="p.name" :disabled="!p.running" />
                </el-select>
              </el-form-item>
              <el-form-item label="方式">
                <el-radio-group v-model="form.mode">
                  <el-radio value="MANAGED">平台开启（托管）</el-radio>
                  <el-radio value="CAPTURE_ONLY">仅捕获（已在平台外开启）</el-radio>
                </el-radio-group>
              </el-form-item>
              <el-button type="primary" style="width: 100%" :loading="starting" :disabled="!form.nodeId || !form.profile" @click="start">开始</el-button>
            </template>
          </el-form>
          <ul class="notes muted">
            <li v-if="form.mode === 'MANAGED'">托管：平台下发 <code>sofia profile … siptrace on</code>（需确认），同一 Profile 的多个会话共享；最后一个会话结束、租约到期（页面关闭后约 5 分钟）或达到最长时长时，平台自动关闭。</li>
            <li v-else>仅捕获：平台不下发任何开关，只接收已在平台外开启的跟踪输出；结束时不会关闭 siptrace。</li>
            <li v-for="(n, i) in status?.notes ?? []" :key="i">{{ n }}</li>
            <li>捕获使用一条 DEBUG 级别日志连接，会增加节点日志输出与网络负载，请按需短时使用。SIP 报文只保存在平台内存中，认证信息与 SRTP 密钥已脱敏。</li>
          </ul>
        </el-card>

        <el-card shadow="never">
          <template #header>
            <div class="toolbar"><span class="card-title">会话</span><div class="spacer" /><el-button link icon="Refresh" @click="loadSessions" /></div>
          </template>
          <el-empty v-if="!sessions.length" description="暂无 SIP Trace 会话" :image-size="50" />
          <div v-for="s in sessions" :key="s.id" class="session" :class="{ selected: s.id === selectedId }" @click="select(s.id)">
            <div class="toolbar">
              <b>#{{ s.id }}</b>
              <el-tag size="small" :type="statusType(s)" disable-transitions>{{ statusLabel(s) }}</el-tag>
              <span>{{ s.nodeName }} / {{ s.profile }}</span>
              <div class="spacer" />
              <span class="muted">{{ s.capturedCount }} 条</span>
            </div>
            <div class="muted">
              {{ s.mode === 'MANAGED' ? '托管' : '仅捕获' }} · {{ s.username }} · {{ fmtTime(s.startedAt) }}
              <template v-if="!s.active"> · {{ s.endReason }}</template>
            </div>
            <div v-if="s.offStatus && s.offStatus !== 'NOT_OWNER'" class="toolbar">
              <el-tag size="small" :type="sipTraceOffMeta[s.offStatus]?.type" disable-transitions>{{ sipTraceOffMeta[s.offStatus]?.label }}</el-tag>
              <span v-if="s.offError" class="muted ellipsis" :title="s.offError">{{ s.offError }}</span>
              <el-button v-if="(s.offStatus === 'PENDING' || s.offStatus === 'FAILED') && auth.has('trace:control')" link size="small" type="primary"
                         @click.stop="retryOff(s)">补发关闭</el-button>
            </div>
          </div>
        </el-card>
      </div>
    </el-col>

    <el-col :xs="24" :lg="16">
      <el-card shadow="never">
        <template #header>
          <div class="toolbar">
            <span class="card-title">SIP 消息</span>
            <template v-if="current">
              <span>{{ current.nodeName }} / {{ current.profile }}</span>
              <el-tag v-if="current.active" size="small" :type="current.captureConnected ? 'success' : 'warning'" disable-transitions>
                {{ current.captureConnected ? '捕获中' : '连接未就绪' }}
              </el-tag>
              <span v-if="current.active" class="muted">租约至 {{ fmtTime(current.leaseUntil) }}（最长至 {{ fmtTime(current.maxUntil) }}）</span>
            </template>
            <div class="spacer" />
            <template v-if="current">
              <el-button v-if="current.active && auth.has('trace:control')" size="small" type="danger" plain @click="stop">停止</el-button>
              <el-button size="small" :disabled="!messages.length" @click="exportText">导出</el-button>
            </template>
          </div>
        </template>
        <template v-if="current">
          <div class="toolbar" style="margin-bottom: 8px">
            <el-input v-model="filter.callId" placeholder="Call-ID" clearable class="mono" style="width: 260px" @change="applyFilters" @keyup.enter="applyFilters" />
            <el-input v-model="filter.keyword" placeholder="关键字（号码、方法、头字段…）" clearable prefix-icon="Search" style="width: 240px" @change="applyFilters" @keyup.enter="applyFilters" />
            <span class="muted">已捕获 {{ current.capturedCount }} 条{{ current.droppedCount ? `，丢弃 ${current.droppedCount}` : '' }}；显示 {{ messages.length }} 条</span>
          </div>
          <SipTraceNotices :session="current" :evicted="evicted" :limited="messages.length >= MAX_MESSAGES"
                           :max-messages="MAX_MESSAGES" :loading-more="hasMoreMessages" />
          <el-tabs v-model="tab" @tab-change="onTab">
            <el-tab-pane label="消息" name="messages">
              <div class="toolbar message-view-toolbar">
                <el-radio-group v-model="messageView" size="small" aria-label="消息展示方式">
                  <el-radio-button value="table">表格</el-radio-button>
                  <el-radio-button value="flow">时序图</el-radio-button>
                </el-radio-group>
                <div class="spacer" />
                <el-button v-if="messageView === 'flow'" size="small" icon="FullScreen" @click="flowFullscreen = true">全屏放大</el-button>
              </div>
              <SipMessageList v-if="messageView === 'table'" :messages="messages" :empty-text="messageEmptyText" @call="byCall" />
              <SipMessageFlow v-if="messageView === 'flow' && !flowFullscreen" v-model:selected-seq="selectedSeq"
                              :messages="messages" :peers="flowPeers" :call-id="appliedFilter.callId" :keyword="appliedFilter.keyword"
                              :node-name="current.nodeName" :empty-text="messageEmptyText" />
            </el-tab-pane>
            <el-tab-pane label="按 Call-ID" name="calls">
              <el-table :data="calls" size="small" border max-height="calc(100vh - 380px)">
                <el-table-column label="Call-ID" min-width="220" show-overflow-tooltip>
                  <template #default="{ row }"><el-link type="primary" class="mono" @click="byCall(row.callId)">{{ row.callId }}</el-link></template>
                </el-table-column>
                <el-table-column prop="method" label="方法" width="100" />
                <el-table-column prop="messages" label="消息数" width="80" />
                <el-table-column label="最后响应" width="90">
                  <template #default="{ row }">{{ row.lastStatus ?? '-' }}</template>
                </el-table-column>
                <el-table-column label="From → To" min-width="220" show-overflow-tooltip>
                  <template #default="{ row }"><span class="mono">{{ row.from ?? '-' }} → {{ row.to ?? '-' }}</span></template>
                </el-table-column>
                <el-table-column label="最后时间" width="170">
                  <template #default="{ row }">{{ fmtTime(row.lastAt) }}</template>
                </el-table-column>
              </el-table>
            </el-tab-pane>
          </el-tabs>
        </template>
        <el-empty v-else description="选择左侧的会话查看 SIP 消息" />
      </el-card>
    </el-col>
  </el-row>
  <el-dialog v-model="flowFullscreen" title="SIP 信令时序图" fullscreen destroy-on-close class="sip-flow-dialog">
    <template v-if="current && flowFullscreen">
      <SipTraceNotices :session="current" :evicted="evicted" :limited="messages.length >= MAX_MESSAGES"
                       :max-messages="MAX_MESSAGES" :loading-more="hasMoreMessages" />
      <SipMessageFlow v-model:selected-seq="selectedSeq" :messages="messages" :peers="flowPeers"
                      :call-id="appliedFilter.callId" :keyword="appliedFilter.keyword" :node-name="current.nodeName"
                      :empty-text="messageEmptyText" fullscreen />
    </template>
  </el-dialog>
</template>

<script setup lang="ts">
import { computed, onMounted, onUnmounted, reactive, ref, watch } from 'vue'
import { useRoute } from 'vue-router'
import { ElMessage } from 'element-plus'
import { api } from '@/api/http'
import { useAuthStore } from '@/stores/auth'
import { useScopeStore } from '@/stores/scope'
import { download, fmtTime, newRequestId, sipSummary, sipTraceOffMeta } from '@/utils/format'
import type { PageResult, SipCallSummary, SipMessage, SipMessagePage, SipTraceNodeStatus, SipTraceSession } from '@/api/types'
import SipMessageList from '@/components/SipMessageList.vue'
import SipMessageFlow from '@/components/SipMessageFlow.vue'
import SipTraceNotices from '@/components/SipTraceNotices.vue'
import { updateSipFlowPeers, type SipFlowPeer } from '@/utils/sipTrace'

const MAX_MESSAGES = 2000
const RENEW_MS = 60_000

const route = useRoute()
const auth = useAuthStore()
const scope = useScopeStore()
const form = reactive({
  nodeId: route.query.nodeId ? Number(route.query.nodeId) : scope.nodeId as number | null,
  profile: (route.query.profile as string) ?? '',
  mode: 'MANAGED' as 'MANAGED' | 'CAPTURE_ONLY'
})
const status = ref<SipTraceNodeStatus | null>(null)
const starting = ref(false)
const sessions = ref<SipTraceSession[]>([])
const selectedId = ref<number | null>(null)
const sessionState = ref<SipTraceSession | null>(null)
const messages = ref<SipMessage[]>([])
const calls = ref<SipCallSummary[]>([])
const evicted = ref(false)
const filter = reactive({ callId: '', keyword: '' })
// Inputs are committed on change; polling must never mix uncommitted edits with the current cursor.
const appliedFilter = reactive({ callId: '', keyword: '' })
const tab = ref('messages')
const messageView = ref<'table' | 'flow'>('table')
const flowFullscreen = ref(false)
const selectedSeq = ref<number | null>(null)
const flowPeers = ref<SipFlowPeer[]>([])
const hasMoreMessages = ref(false)
let selectionInitialized = false
let queryVersion = 0
let pollInFlight = false
let callsRequest = 0
let disposed = false
let nextSeq = 0
let pollTimer: number | undefined
let listTimer: number | undefined
let renewTimer: number | undefined

const current = computed(() => sessionState.value)
const messageEmptyText = computed(() => appliedFilter.callId || appliedFilter.keyword
  ? (current.value?.active ? '等待匹配的 SIP 消息…' : '没有匹配的 SIP 消息')
  : (current.value?.active ? '等待 SIP 消息…' : '该会话没有捕获到消息'))

watch(messages, list => {
  flowPeers.value = updateSipFlowPeers(flowPeers.value, list)
  if (!selectionInitialized && list.length) {
    selectedSeq.value = list[0].seq
    selectionInitialized = true
  } else if (selectedSeq.value != null && !list.some(message => message.seq === selectedSeq.value)) {
    selectedSeq.value = null
  }
})

function statusLabel(s: SipTraceSession) {
  return s.active ? '进行中' : s.status === 'FAILED' ? '开启失败' : '已结束'
}

function statusType(s: SipTraceSession) {
  return s.active ? 'success' : s.status === 'FAILED' ? 'danger' : 'info'
}

async function loadStatus() {
  if (!form.nodeId) return
  status.value = await api.get<SipTraceNodeStatus>(`/sip-trace/nodes/${form.nodeId}/status`, undefined, true).catch(() => null)
  if (!form.profile) form.profile = status.value?.profiles.find(p => p.running)?.name ?? ''
}

async function loadSessions() {
  const page = await api.get<PageResult<SipTraceSession>>('/sip-trace/sessions', { page: 1, size: 30 }, true).catch(() => null)
  if (page) sessions.value = page.records
}

async function start() {
  if (!form.nodeId || !form.profile) return
  starting.value = true
  try {
    const s = await api.post<SipTraceSession>('/sip-trace/sessions', {
      nodeId: form.nodeId, profile: form.profile.trim(), mode: form.mode, requestId: newRequestId()
    })
    await Promise.all([loadSessions(), loadStatus()])
    select(s.id)
  } catch { /* 已提示或已取消 */ } finally {
    starting.value = false
  }
}

function select(id: number) {
  selectedId.value = id
  sessionState.value = sessions.value.find(s => s.id === id) ?? null
  resetMessages()
}

function applyFilters() {
  if (filter.callId.trim() !== appliedFilter.callId || filter.keyword.trim() !== appliedFilter.keyword) resetMessages()
}

function resetMessages() {
  queryVersion++
  appliedFilter.callId = filter.callId.trim()
  appliedFilter.keyword = filter.keyword.trim()
  messages.value = []
  calls.value = []
  evicted.value = false
  hasMoreMessages.value = false
  selectedSeq.value = null
  flowPeers.value = []
  selectionInitialized = false
  nextSeq = 0
  poll()
  if (tab.value === 'calls') loadCalls()
}

async function poll() {
  const id = selectedId.value
  if (id == null || pollInFlight || disposed) return
  const version = queryVersion
  const afterSeq = nextSeq
  pollInFlight = true
  try {
    const page = await api.get<SipMessagePage>(`/sip-trace/sessions/${id}/messages`, {
      afterSeq, limit: 500, callId: appliedFilter.callId, keyword: appliedFilter.keyword
    }, true).catch(() => null)
    if (!page || disposed || version !== queryVersion || id !== selectedId.value) return
    sessionState.value = page.session
    evicted.value ||= page.evictedBefore
    if (page.messages.length) {
      const bySeq = new Map(messages.value.map(message => [message.seq, message]))
      for (const message of page.messages) bySeq.set(message.seq, message)
      const merged = [...bySeq.values()].sort((a, b) => a.seq - b.seq)
      messages.value = merged.length > MAX_MESSAGES ? merged.slice(-MAX_MESSAGES) : merged
    }
    nextSeq = page.nextSeq
    hasMoreMessages.value = page.messages.length === 500 && page.nextSeq > afterSeq
    const idx = sessions.value.findIndex(s => s.id === id)
    if (idx >= 0) sessions.value[idx] = page.session
  } finally {
    pollInFlight = false
    // A reset during this request must run after it finishes, even for an ended session.
    if (!disposed && version !== queryVersion) void poll()
  }
}

async function loadCalls() {
  const id = selectedId.value
  if (id == null) return
  const version = queryVersion
  const request = ++callsRequest
  const result = await api.get<SipCallSummary[]>(`/sip-trace/sessions/${id}/calls`, undefined, true).catch(() => [])
  if (!disposed && id === selectedId.value && version === queryVersion && request === callsRequest) calls.value = result
}

function onTab(name: string | number) {
  if (name === 'calls') loadCalls()
}

function byCall(callId: string) {
  filter.callId = callId
  tab.value = 'messages'
  resetMessages()
}

async function stop() {
  try {
    sessionState.value = await api.post<SipTraceSession>(`/sip-trace/sessions/${selectedId.value}/stop`)
    const off = sessionState.value.offStatus
    ElMessage.success(off === 'DONE' ? '已停止并关闭 siptrace' : off === 'PENDING' ? '已停止，siptrace 待关闭（平台会自动补发）' : '已停止')
    loadSessions()
    loadStatus()
  } catch { /* 已提示 */ }
}

async function retryOff(s: SipTraceSession) {
  try {
    const r = await api.post<SipTraceSession>(`/sip-trace/sessions/${s.id}/retry-off`, {})
    ElMessage[r.offStatus === 'DONE' ? 'success' : 'warning'](r.offStatus === 'DONE' ? '已关闭 siptrace' : `仍未关闭：${r.offError ?? ''}`)
    loadSessions()
    loadStatus()
  } catch { /* 已提示或已取消 */ }
}

/** 页面打开期间为当前用户的进行中会话与正在查看的会话续期；离开页面后租约自然到期，平台自动关闭跟踪。 */
async function renew() {
  if (!auth.has('trace:control')) return
  const ids = new Set(sessions.value.filter(s => s.active && s.userId === auth.me?.id).map(s => s.id))
  if (current.value?.active) ids.add(current.value.id)
  for (const id of ids) {
    await api.post(`/sip-trace/sessions/${id}/renew`, {}, true).catch(() => null)
  }
}

function exportText() {
  const lines = messages.value.map(m => `${m.send ? 'send' : 'recv'} ${m.bytes} bytes ${m.send ? 'to' : 'from'} ${m.transport}/[${m.remoteAddress}]:${m.remotePort} at ${m.logTime}`
    + `  # ${sipSummary(m)}${m.profile ? ` profile=${m.profile}(推断)` : ''}${m.incomplete ? ' (不完整)' : ''}\n${m.text}\n`)
  download(`sip-trace-${selectedId.value}.txt`, lines.join('\n'))
}

onMounted(async () => {
  await scope.refresh()
  if (disposed) return
  if (!form.nodeId) form.nodeId = scope.scopedNodes.find(n => n.runtime.online)?.node.id ?? null
  await Promise.all([loadStatus(), loadSessions()])
  if (disposed) return
  const active = sessions.value.find(s => s.active && s.userId === auth.me?.id)
  if (active) select(active.id)
  pollTimer = window.setInterval(() => {
    if (sessionState.value?.active || hasMoreMessages.value) poll()
  }, 1500)
  listTimer = window.setInterval(loadSessions, 10_000)
  renewTimer = window.setInterval(renew, RENEW_MS)
})

onUnmounted(() => {
  disposed = true
  window.clearInterval(pollTimer)
  window.clearInterval(listTimer)
  window.clearInterval(renewTimer)
})
</script>

<style scoped>
.profiles { display: flex; flex-direction: column; gap: 4px; width: 100%; }
.notes { margin: 12px 0 0; padding-left: 18px; line-height: 1.7; }
.session { padding: 8px; border-radius: 6px; cursor: pointer; border: 1px solid transparent; }
.session:hover { background: #f5f7fa; }
.session.selected { border-color: #409eff; background: #ecf5ff; }
.ellipsis { overflow: hidden; text-overflow: ellipsis; white-space: nowrap; max-width: 220px; }
.message-view-toolbar { margin-bottom: 10px; }
</style>

<style>
.sip-flow-dialog.el-dialog { display: flex; flex-direction: column; }
.sip-flow-dialog .el-dialog__body { display: flex; flex: 1; flex-direction: column; min-height: 0; overflow: auto; }
.sip-flow-dialog .trace-notices { flex-shrink: 0; }
.sip-flow-dialog .sip-flow { flex: 1; min-height: 0; }
</style>
