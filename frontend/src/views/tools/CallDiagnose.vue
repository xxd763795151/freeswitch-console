<template>
  <div class="page">
    <el-card shadow="never">
      <div class="toolbar">
        <el-select v-model="nodeId" placeholder="节点" filterable style="width: 200px">
          <el-option v-for="n in scope.scopedNodes" :key="n.node.id" :label="n.node.name" :value="n.node.id" />
        </el-select>
        <el-input v-model="uuid" class="mono" placeholder="Channel UUID" clearable style="width: 360px" @keyup.enter="run" />
        <el-button type="primary" icon="Search" :loading="loading" :disabled="!nodeId || !uuid.trim()" @click="run">诊断</el-button>
        <el-button v-if="result && result.exists && auth.has('trace:control')" @click="trace">追踪此通话</el-button>
      </div>
      <div class="muted" style="margin-top: 6px">
        查询 Channel 是否存在、状态、SIP / Codec / 媒体变量与关联 Channel；挂断原因与 RTP 统计通常只在挂断事件中提供，
        只有通话追踪会话运行期间采集到的事件才能用于诊断。
      </div>
    </el-card>

    <template v-if="result">
      <el-card shadow="never">
        <div class="toolbar" style="margin-bottom: 8px">
          <el-tag :type="result.exists ? 'success' : 'info'" disable-transitions>{{ result.exists ? 'Channel 存在' : 'Channel 不存在 / 已结束' }}</el-tag>
          <span class="mono">{{ result.uuid }}</span>
          <span class="muted">{{ result.nodeName }} · {{ fmtTime(result.checkedAt) }}</span>
        </div>
        <ul class="findings"><li v-for="(f, i) in result.findings" :key="i">{{ f }}</li></ul>
        <el-descriptions v-if="d" :column="3" border size="small" style="margin-top: 8px">
          <el-descriptions-item label="状态">{{ d.state }} / {{ d.callState }}</el-descriptions-item>
          <el-descriptions-item label="方向">{{ d.direction }}</el-descriptions-item>
          <el-descriptions-item label="主叫 → 被叫">{{ d.callerNumber }} → {{ d.destination }}</el-descriptions-item>
          <el-descriptions-item label="创建时间">{{ fmtTime(d.createdAt) }}</el-descriptions-item>
          <el-descriptions-item label="应答时间">{{ fmtTime(d.answeredAt) }}</el-descriptions-item>
          <el-descriptions-item label="Codec">{{ d.readCodec ?? '-' }} / {{ d.writeCodec ?? '-' }}</el-descriptions-item>
        </el-descriptions>
        <div v-if="result.related.length" style="margin-top: 8px">
          关联 Channel：
          <el-link v-for="r in result.related" :key="r" type="primary" class="mono" style="margin-right: 8px" @click="uuid = r; run()">{{ r }}</el-link>
        </div>
      </el-card>

      <el-card shadow="never">
        <el-tabs>
          <el-tab-pane label="已采集事件">
            <el-alert v-if="result.events === null" type="info" :closable="false" title="缺少 trace:view 权限，未展示事件明细" />
            <TraceEventTimeline v-else :events="result.events" empty-text="平台没有采集到该 Channel 的事件（需在通话进行时开启追踪）" />
          </el-tab-pane>
          <el-tab-pane label="挂断 / RTP 统计">
            <h4>挂断信息</h4>
            <KvTable :data="result.hangup" :filterable="false" />
            <h4>RTP 统计</h4>
            <KvTable :data="result.rtpStats" />
          </el-tab-pane>
          <el-tab-pane v-if="d" label="SIP"><KvTable :data="d.sip" /></el-tab-pane>
          <el-tab-pane v-if="d" label="媒体 / RTP"><KvTable :data="d.rtp" /></el-tab-pane>
          <el-tab-pane v-if="d" label="Codec"><KvTable :data="d.codec" /></el-tab-pane>
          <el-tab-pane v-if="d" label="关联"><KvTable :data="d.legs" /></el-tab-pane>
        </el-tabs>
      </el-card>
    </template>
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { api } from '@/api/http'
import { useAuthStore } from '@/stores/auth'
import { useScopeStore } from '@/stores/scope'
import { fmtTime } from '@/utils/format'
import type { TraceEvent } from '@/api/types'
import KvTable from '@/components/KvTable.vue'
import TraceEventTimeline from '@/components/TraceEventTimeline.vue'

interface ChannelDetail {
  state: string; callState: string; direction: string; callerNumber: string; destination: string
  createdAt: string | null; answeredAt: string | null; readCodec: string | null; writeCodec: string | null
  sip: Record<string, unknown>; rtp: Record<string, unknown>; codec: Record<string, unknown>; legs: Record<string, unknown>
}
interface CallDiagnosis {
  nodeId: number; nodeName: string; uuid: string; checkedAt: string; exists: boolean; detail: ChannelDetail | null
  events: TraceEvent[] | null; hangup: Record<string, string>; rtpStats: Record<string, string>; related: string[]; findings: string[]
}

const route = useRoute()
const router = useRouter()
const auth = useAuthStore()
const scope = useScopeStore()
const nodeId = ref<number | null>(route.query.nodeId ? Number(route.query.nodeId) : scope.nodeId)
const uuid = ref((route.query.uuid as string) ?? '')
const loading = ref(false)
const result = ref<CallDiagnosis | null>(null)
const d = computed(() => result.value?.detail ?? null)

async function run() {
  loading.value = true
  try {
    result.value = await api.get<CallDiagnosis>('/diagnose/call', { nodeId: nodeId.value, uuid: uuid.value.trim() })
  } catch {
    /* 错误已提示 */
  } finally {
    loading.value = false
  }
}

function trace() {
  router.push({ path: '/calls/trace', query: { nodeId: String(nodeId.value), uuid: uuid.value.trim() } })
}

onMounted(async () => {
  await scope.refresh()
  if (!nodeId.value) nodeId.value = scope.scopedNodes[0]?.node.id ?? null
  if (nodeId.value && uuid.value) run()
})
</script>

<style scoped>
.findings { margin: 0; padding-left: 20px; line-height: 1.8; }
h4 { margin: 12px 0 6px; }
</style>
