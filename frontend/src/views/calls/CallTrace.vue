<template>
  <el-row :gutter="12">
    <el-col :xs="24" :lg="8">
      <div class="page">
        <el-card v-if="auth.has('trace:control')" shadow="never">
          <template #header><span class="card-title">开始追踪</span></template>
          <el-form label-width="80px">
            <el-form-item label="节点">
              <el-select v-model="form.nodeId" filterable style="width: 100%">
                <el-option v-for="n in scope.scopedNodes" :key="n.node.id" :label="n.node.name" :value="n.node.id" :disabled="!n.runtime.online" />
              </el-select>
            </el-form-item>
            <el-form-item label="方式">
              <el-radio-group v-model="mode">
                <el-radio-button value="uuid">进行中的通话</el-radio-button>
                <el-radio-button value="number">按号码</el-radio-button>
              </el-radio-group>
            </el-form-item>
            <el-form-item v-if="mode === 'uuid'" label="UUID">
              <el-input v-model="form.uuid" class="mono" placeholder="Channel UUID" />
            </el-form-item>
            <template v-else>
              <el-form-item label="主叫"><el-input v-model="form.callerNumber" placeholder="主叫号码（可选）" /></el-form-item>
              <el-form-item label="被叫"><el-input v-model="form.destinationNumber" placeholder="被叫号码（可选）" /></el-form-item>
            </template>
            <el-form-item label="时长">
              <el-input-number v-model="form.durationMin" :min="1" :max="720" /> <span class="muted" style="margin-left: 6px">分钟</span>
            </el-form-item>
            <el-button type="primary" style="width: 100%" :loading="starting" @click="start">开始追踪</el-button>
          </el-form>
          <div class="muted" style="margin-top: 8px">
            只采集追踪开始后平台实际收到的 Channel 生命周期事件（创建、振铃、应答、桥接、保持、挂断、销毁），不能查询历史事件。
            按号码追踪会捕获之后匹配的新呼叫及其各条腿；同时填写主叫与被叫时须同时满足。事件只保存在内存，限时、限量。
          </div>
        </el-card>
        <el-card shadow="never">
          <template #header>
            <div class="toolbar"><span class="card-title">追踪会话</span><div class="spacer" /><el-button link icon="Refresh" @click="loadSessions" /></div>
          </template>
          <el-empty v-if="!sessions.length" description="暂无追踪会话" :image-size="50" />
          <div v-for="s in sessions" :key="s.id" class="session" :class="{ selected: s.id === selectedId }" @click="select(s.id)">
            <div class="toolbar">
              <b>#{{ s.id }}</b>
              <el-tag size="small" :type="s.active ? 'success' : 'info'" disable-transitions>{{ s.active ? '追踪中' : '已结束' }}</el-tag>
              <span>{{ s.nodeName }}</span>
              <div class="spacer" />
              <span class="muted">{{ s.eventCount }} 条</span>
            </div>
            <div class="mono muted">{{ s.uuid ?? `主叫 ${s.callerNumber ?? '*'} → 被叫 ${s.destinationNumber ?? '*'}` }}</div>
            <div class="muted">{{ s.username }} · {{ fmtTime(s.startedAt) }}{{ s.active ? ' · 至 ' + fmtTime(s.until) : ' · ' + (s.endReason ?? '') }}</div>
          </div>
        </el-card>
      </div>
    </el-col>
    <el-col :xs="24" :lg="16">
      <el-card shadow="never">
        <template #header>
          <div class="toolbar">
            <span class="card-title">事件</span>
            <template v-if="current">
              <el-tag size="small" :type="current.connected ? 'success' : 'warning'" disable-transitions>{{ current.connected ? '连接正常' : '连接未就绪' }}</el-tag>
              <span class="muted">跟随 Channel {{ current.followed.length }} 个</span>
            </template>
            <div class="spacer" />
            <template v-if="current">
              <el-button v-if="current.active && auth.has('trace:control')" size="small" @click="extend">延长 10 分钟</el-button>
              <el-button v-if="current.active && auth.has('trace:control')" size="small" type="danger" plain @click="stop">停止</el-button>
              <el-button size="small" :disabled="!events.length" @click="exportJson">导出</el-button>
            </template>
          </div>
        </template>
        <template v-if="current">
          <el-alert v-if="current.incomplete || current.evicted" type="warning" :closable="false" style="margin-bottom: 8px"
                    :title="`追踪结果不完整${current.evicted ? '：超过事件上限，已淘汰最早的 ' + current.evicted + ' 条' : ''}`"
                    :description="current.notes.join('；')" />
          <el-alert v-else-if="current.notes.length" type="info" :closable="false" :title="current.notes.join('；')" style="margin-bottom: 8px" />
          <TraceEventTimeline :events="events" :empty-text="current.active ? '等待匹配的通话事件…' : '该会话没有采集到事件'" />
        </template>
        <el-empty v-else description="选择左侧的追踪会话查看事件" />
      </el-card>
    </el-col>
  </el-row>
</template>

<script setup lang="ts">
import { computed, onMounted, onUnmounted, reactive, ref } from 'vue'
import { useRoute } from 'vue-router'
import { ElMessage } from 'element-plus'
import { api } from '@/api/http'
import { useAuthStore } from '@/stores/auth'
import { useScopeStore } from '@/stores/scope'
import { download, fmtTime } from '@/utils/format'
import type { TraceEvent, TraceSession } from '@/api/types'
import TraceEventTimeline from '@/components/TraceEventTimeline.vue'

interface EventPage { session: TraceSession; events: TraceEvent[]; nextSeq: number }

const route = useRoute()
const auth = useAuthStore()
const scope = useScopeStore()
const mode = ref<'uuid' | 'number'>(route.query.uuid ? 'uuid' : 'number')
const form = reactive({
  nodeId: route.query.nodeId ? Number(route.query.nodeId) : scope.nodeId as number | null,
  uuid: (route.query.uuid as string) ?? '', callerNumber: '', destinationNumber: '', durationMin: 10
})
const starting = ref(false)
const sessions = ref<TraceSession[]>([])
const selectedId = ref<number | null>(null)
const events = ref<TraceEvent[]>([])
const sessionState = ref<TraceSession | null>(null)
let nextSeq = 0
let timer: number | undefined

const current = computed(() => sessionState.value)

async function loadSessions() {
  sessions.value = await api.get<TraceSession[]>('/traces/channel')
}

async function start() {
  if (!form.nodeId) return
  starting.value = true
  try {
    const s = await api.post<TraceSession>('/traces/channel', mode.value === 'uuid'
      ? { nodeId: form.nodeId, uuid: form.uuid.trim(), durationMin: form.durationMin }
      : { nodeId: form.nodeId, callerNumber: form.callerNumber.trim(), destinationNumber: form.destinationNumber.trim(), durationMin: form.durationMin })
    await loadSessions()
    select(s.id)
  } catch { /* 已提示 */ } finally {
    starting.value = false
  }
}

function select(id: number) {
  selectedId.value = id
  events.value = []
  sessionState.value = sessions.value.find(s => s.id === id) ?? null
  nextSeq = 0
  poll()
}

async function poll() {
  const id = selectedId.value
  if (id == null) return
  const page = await api.get<EventPage>(`/traces/channel/${id}/events`, { afterSeq: nextSeq, limit: 500 }, true).catch(() => null)
  if (!page || id !== selectedId.value) return
  sessionState.value = page.session
  if (page.events.length) {
    events.value = [...events.value, ...page.events]
    nextSeq = page.nextSeq
  }
  const idx = sessions.value.findIndex(s => s.id === id)
  if (idx >= 0) sessions.value[idx] = page.session
}

async function extend() {
  try {
    sessionState.value = await api.post<TraceSession>(`/traces/channel/${selectedId.value}/extend`, { minutes: 10 })
    ElMessage.success('已延长')
  } catch { /* 已提示 */ }
}

async function stop() {
  try {
    sessionState.value = await api.post<TraceSession>(`/traces/channel/${selectedId.value}/stop`)
    loadSessions()
  } catch { /* 已提示 */ }
}

function exportJson() {
  download(`call-trace-${selectedId.value}.json`, JSON.stringify({ session: sessionState.value, events: events.value }, null, 2),
    'application/json;charset=utf-8')
}

onMounted(async () => {
  await scope.refresh()
  if (!form.nodeId) form.nodeId = scope.scopedNodes.find(n => n.runtime.online)?.node.id ?? null
  await loadSessions()
  timer = window.setInterval(() => {
    if (sessionState.value?.active) poll()
  }, 1500)
})
onUnmounted(() => window.clearInterval(timer))
</script>

<style scoped>
.session { padding: 8px; border-radius: 6px; cursor: pointer; border: 1px solid transparent; }
.session:hover { background: #f5f7fa; }
.session.selected { border-color: #409eff; background: #ecf5ff; }
</style>
