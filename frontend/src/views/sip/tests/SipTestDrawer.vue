<template>
  <el-drawer :model-value="modelValue" size="60%" title="终端测试" destroy-on-close
             @update:model-value="v => emit('update:modelValue', v)" @open="onOpen" @closed="stopPolling">
    <div class="toolbar">
      <el-radio-group v-model="scopeMode" size="small" @change="() => load()">
        <el-radio-button v-if="row" value="target">当前终端</el-radio-button>
        <el-radio-button value="node" :disabled="!row">当前节点</el-radio-button>
        <el-radio-button value="all">全部可见</el-radio-button>
      </el-radio-group>
      <el-checkbox v-model="activeOnly" size="small" @change="() => load()">只看进行中</el-checkbox>
      <div class="spacer" />
      <el-button size="small" icon="Refresh" :loading="loading" @click="() => load()">刷新</el-button>
    </div>
    <div v-if="row && scopeMode === 'target'" class="muted target">
      {{ row.nodeName }} · {{ row.registration.profile }} · {{ row.registration.user }} · <span class="mono">{{ row.registration.contact }}</span>
    </div>

    <el-table :data="page?.records ?? []" size="small" highlight-current-row v-loading="loading" max-height="300"
              :row-class-name="rowClass" @row-click="(r: SipTestTask) => (selectedId = r.id)">
      <el-table-column prop="id" label="#" width="60" />
      <el-table-column label="类型" width="90">
        <template #default="{ row: r }">{{ r.type === 'PLAYBACK' ? '播放音频' : '通话测试' }}</template>
      </el-table-column>
      <el-table-column label="目标" min-width="200" show-overflow-tooltip>
        <template #default="{ row: r }">{{ r.a.user }}<template v-if="r.b"> ⇄ {{ r.b.user }}</template></template>
      </el-table-column>
      <el-table-column label="状态" width="170">
        <template #default="{ row: r }"><TaskStatus :task="r as SipTestTask" /></template>
      </el-table-column>
      <el-table-column label="开始时间" width="160">
        <template #default="{ row: r }">{{ fmtTime(r.startedAt) }}</template>
      </el-table-column>
      <el-table-column prop="username" label="发起人" width="100" show-overflow-tooltip />
    </el-table>
    <el-pagination v-if="page && page.total > page.size" small layout="prev, pager, next" :total="page.total"
                   :page-size="page.size" v-model:current-page="pageNo" @current-change="() => load()" style="margin-top: 6px" />

    <el-card v-if="selected" shadow="never" class="detail">
      <div class="toolbar">
        <b>测试 #{{ selected.id }}</b>
        <TaskStatus :task="selected" />
        <el-tag size="small" effect="plain">{{ sipTestStageLabel[selected.stage] }}</el-tag>
        <div class="spacer" />
        <el-button v-if="selected.active" v-perm="'sip:test:stop'" type="danger" size="small" :loading="stopping" @click="stop(selected)">结束测试</el-button>
      </div>
      <el-alert v-if="selected.unconfirmed" type="warning" :closable="false" show-icon style="margin-bottom: 8px"
                :title="selected.active ? '状态待确认：节点连接中断或事件丢失，恢复后将按 UUID 核验实际通话（不会重新发起呼叫）' : '最终结果无法确认'" />
      <el-alert v-if="selected.resultMsg" :type="selected.result === 'COMPLETED' ? 'success' : selected.result === 'FAILED' ? 'error' : 'info'"
                :closable="false" :title="selected.resultMsg" style="margin-bottom: 8px" />
      <el-descriptions :column="2" border size="small">
        <el-descriptions-item label="节点">{{ selected.nodeName }}</el-descriptions-item>
        <el-descriptions-item label="发起人">{{ selected.username }}</el-descriptions-item>
        <el-descriptions-item label="开始时间">{{ fmtTime(selected.startedAt) }}</el-descriptions-item>
        <el-descriptions-item label="结束时间">{{ fmtTime(selected.endedAt) }}</el-descriptions-item>
        <el-descriptions-item label="持续时长">{{ selected.durationMs == null ? '-' : selected.durationMs < 10000 ? (selected.durationMs / 1000).toFixed(1) + '秒' : fmtDuration(selected.durationMs / 1000) }}</el-descriptions-item>
        <el-descriptions-item label="最大时长">{{ selected.maxDurationSec }} 秒</el-descriptions-item>
        <el-descriptions-item label="主叫">{{ selected.callerIdNumber }} {{ selected.callerIdName }}</el-descriptions-item>
        <el-descriptions-item label="Job UUID"><span class="mono">{{ selected.jobUuid ?? '-' }}</span></el-descriptions-item>
        <template v-if="selected.type === 'PLAYBACK'">
          <el-descriptions-item label="音频地址" :span="2"><span class="mono">{{ selected.audio }}</span></el-descriptions-item>
          <el-descriptions-item label="播放次数">{{ selected.loops }}</el-descriptions-item>
          <el-descriptions-item label="已完成次数">
            {{ selected.playedCount != null ? selected.playedCount : '未获取（节点未上报播放事件）' }}
          </el-descriptions-item>
        </template>
        <template v-else>
          <el-descriptions-item label="桥接时间" :span="2">{{ selected.bridgedAt ? fmtTime(selected.bridgedAt) : '未桥接' }}</el-descriptions-item>
        </template>
      </el-descriptions>

      <div class="legs">
        <div v-for="leg in legs" :key="leg.name" class="leg">
          <div class="leg-title">{{ leg.name }}</div>
          <el-descriptions :column="1" border size="small">
            <el-descriptions-item label="终端">{{ leg.data.profile }} / {{ leg.data.user }}</el-descriptions-item>
            <el-descriptions-item label="Contact"><span class="mono contact">{{ leg.data.contact }}</span></el-descriptions-item>
            <el-descriptions-item label="Channel UUID">
              <el-link v-if="selected.active && canViewCall" type="primary" class="mono" @click="openChannel(leg.data.uuid)">{{ leg.data.uuid }}</el-link>
              <span v-else class="mono">{{ leg.data.uuid }}</span>
            </el-descriptions-item>
            <el-descriptions-item label="呼叫结果">{{ leg.data.detail ?? '-' }}</el-descriptions-item>
            <el-descriptions-item label="应答时间">{{ fmtTime(leg.data.answeredAt) }}</el-descriptions-item>
            <el-descriptions-item label="挂断原因"><span class="mono">{{ leg.data.hangupCause ?? '-' }}</span></el-descriptions-item>
          </el-descriptions>
        </div>
      </div>
      <div class="muted note">
        <template v-if="selected.type === 'PLAYBACK'">“播放完成”表示 FreeSWITCH 已完成媒体播放流程，实际听感需由测试人员确认。</template>
        <template v-else>“已桥接”表示双方已建立桥接，不等同于已验证双向声音正常。</template>
        通话进行中可点击 UUID 查看 SIP、RTP、Codec 等详情。
      </div>
    </el-card>

    <ChannelDetail v-model="channelVisible" :node-id="selected?.nodeId ?? 0" :uuid="channelUuid" />
  </el-drawer>
</template>

<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import { api } from '@/api/http'
import { useAuthStore } from '@/stores/auth'
import { fmtDuration, fmtTime, sipTestStageLabel } from '@/utils/format'
import type { PageResult, RegistrationRow, SipTestTask } from '@/api/types'
import ChannelDetail from '@/views/calls/ChannelDetail.vue'
import TaskStatus from './TaskStatus.vue'

const props = defineProps<{ modelValue: boolean; row: RegistrationRow | null; focusId?: number | null }>()
const emit = defineEmits<{ 'update:modelValue': [boolean] }>()

const auth = useAuthStore()
const canViewCall = computed(() => auth.has('call:view'))
const scopeMode = ref<'target' | 'node' | 'all'>('target')
const activeOnly = ref(false)
const page = ref<PageResult<SipTestTask> | null>(null)
const pageNo = ref(1)
const loading = ref(false)
const stopping = ref(false)
const selectedId = ref<number | null>(null)
const channelVisible = ref(false)
const channelUuid = ref('')
let timer: number | undefined

const selected = computed(() => page.value?.records.find(t => t.id === selectedId.value) ?? null)
const legs = computed(() => {
  const t = selected.value
  if (!t) return []
  return t.b ? [{ name: 'A 端', data: t.a }, { name: 'B 端', data: t.b }] : [{ name: '目标终端', data: t.a }]
})

function rowClass({ row }: { row: SipTestTask }) {
  return row.id === selectedId.value ? 'current-row' : ''
}

function onOpen() {
  scopeMode.value = props.row ? 'target' : 'all'
  activeOnly.value = false
  pageNo.value = 1
  selectedId.value = props.focusId ?? null
  load()
}

// 抽屉保持打开时切换终端或提交了新的测试，需要重新加载
watch(() => [props.row, props.focusId], () => {
  if (props.modelValue) onOpen()
})

async function load(silent = false) {
  const r = props.row
  const params: Record<string, unknown> = { page: pageNo.value, size: 20, activeOnly: activeOnly.value || undefined }
  if (r && scopeMode.value !== 'all') params.nodeId = r.nodeId
  if (r && scopeMode.value === 'target') {
    params.profile = r.registration.profile
    params.callId = r.registration.callId
  }
  if (!silent) loading.value = true
  try {
    page.value = await api.get<PageResult<SipTestTask>>('/sip/tests', params, silent)
    if (selectedId.value == null || !page.value.records.some(t => t.id === selectedId.value)) {
      selectedId.value = page.value.records[0]?.id ?? null
    }
  } catch {
    /* 已提示 */
  } finally {
    loading.value = false
  }
  schedule()
}

/** 有进行中的任务时每 2 秒刷新；页面关闭后测试仍在服务端继续执行 */
function schedule() {
  window.clearTimeout(timer)
  if (props.modelValue && page.value?.records.some(t => t.active)) {
    timer = window.setTimeout(() => load(true), 2000)
  }
}

function stopPolling() {
  window.clearTimeout(timer)
}

async function stop(task: SipTestTask) {
  stopping.value = true
  try {
    await api.post(`/sip/tests/${task.id}/stop`, {})
    ElMessage.success('已发送结束指令，正在挂断本次测试创建的通话')
    load(true)
  } catch {
    /* 已提示或已取消 */
  } finally {
    stopping.value = false
  }
}

function openChannel(uuid: string) {
  channelUuid.value = uuid
  channelVisible.value = true
}

defineExpose({ reload: () => load(true) })
</script>

<style scoped>
.target { margin: 6px 0; font-size: 12px; word-break: break-all; }
.detail { margin-top: 12px; }
.legs { display: grid; grid-template-columns: repeat(auto-fit, minmax(280px, 1fr)); gap: 12px; margin-top: 12px; }
.leg-title { font-weight: 600; margin-bottom: 6px; }
.contact { word-break: break-all; }
.note { margin-top: 10px; font-size: 12px; line-height: 1.6; }
</style>
