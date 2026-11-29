<template>
  <div class="page">
    <el-card shadow="never">
      <div class="toolbar">
        <el-input v-model="q.user" placeholder="用户（由 FreeSWITCH 过滤，推荐）" clearable style="width: 220px" prefix-icon="Search" />
        <el-input v-model="q.domain" placeholder="域" clearable style="width: 160px" />
        <el-input v-model="q.profile" placeholder="Profile（默认全部）" clearable style="width: 160px" />
        <el-input v-model="q.contact" placeholder="Contact 包含" clearable style="width: 180px" />
        <el-button type="primary" icon="Search" @click="load(false)" :loading="loading">查询</el-button>
        <el-button icon="Refresh" @click="load(true)" :loading="loading">强制刷新</el-button>
        <el-button icon="FirstAidKit" @click="diagnose" :loading="diagnosing" :disabled="!q.user.trim()">注册诊断</el-button>
      </div>
      <div class="muted" style="margin-top: 6px">
        注册查询按需执行，不做后台全量扫描。未指定用户时会查询所选范围内每个 Profile 的全部注册，节点较多时请先选择节点。
      </div>
    </el-card>
    <el-card v-if="diagnosis" shadow="never">
      <div class="toolbar">
        <span class="card-title">注册诊断：{{ diagnosis.user }}</span>
        <el-tag :type="diagnosis.registered ? 'success' : 'danger'" disable-transitions>{{ diagnosis.registered ? '已注册' : '未查到注册' }}</el-tag>
        <span class="muted">{{ diagnosis.conclusion }}（检查 {{ diagnosis.nodeCount }} 个节点）</span>
        <div class="spacer" />
        <el-button link @click="diagnosis = null">关闭</el-button>
      </div>
      <NodeErrors :errors="diagnosis.errors" />
      <el-table v-if="diagnosis.entries.length" :data="diagnosis.entries" size="small" style="margin-top: 8px">
        <el-table-column prop="nodeName" label="节点" width="110" />
        <el-table-column prop="registration.profile" label="Profile" width="100" />
        <el-table-column label="Contact" min-width="240" show-overflow-tooltip>
          <template #default="{ row }"><span class="mono">{{ row.registration.contact }}</span></template>
        </el-table-column>
        <el-table-column label="剩余有效" width="110">
          <template #default="{ row }">{{ row.registration.expiresInSeconds != null ? fmtDuration(row.registration.expiresInSeconds) : '-' }}</template>
        </el-table-column>
        <el-table-column prop="registration.pingStatus" label="Ping" width="100" />
        <el-table-column label="提示" min-width="240">
          <template #default="{ row }">
            <div v-if="row.natHint" class="muted">{{ row.natHint }}</div>
            <div v-if="row.expiryHint" class="muted">{{ row.expiryHint }}</div>
          </template>
        </el-table-column>
      </el-table>
      <div class="muted" style="margin-top: 6px">剩余时间来自 FreeSWITCH 的 EXPSECS（含其宽限时间），按需查询，不做后台全量扫描。</div>
    </el-card>
    <NodeErrors :errors="data?.errors" />
    <el-alert v-if="data?.truncated" type="warning" :closable="false" title="部分结果过大已被截断，请缩小查询范围" />
    <el-card shadow="never" v-if="data">
      <div class="toolbar" style="margin-bottom: 8px">
        <span>共 {{ data.rows.length }} 条注册</span>
        <el-tag v-if="q.user && searched" :type="data.rows.length ? 'success' : 'danger'">
          用户 {{ q.user }} {{ data.rows.length ? `当前已注册（${[...new Set(data.rows.map(r => r.nodeName))].join('、')}）` : '当前无注册' }}
        </el-tag>
      </div>
      <el-table :data="data.rows" size="small" max-height="calc(100vh - 320px)">
        <el-table-column prop="nodeName" label="节点" width="110" />
        <el-table-column prop="registration.profile" label="Profile" width="100" />
        <el-table-column prop="registration.user" label="用户" min-width="160" show-overflow-tooltip />
        <el-table-column prop="registration.sipAuthRealm" label="域" width="140" show-overflow-tooltip />
        <el-table-column label="Contact" min-width="240" show-overflow-tooltip>
          <template #default="{ row }"><span class="mono">{{ row.registration.contact }}</span></template>
        </el-table-column>
        <el-table-column label="来源" width="160">
          <template #default="{ row }"><span class="mono">{{ row.registration.networkIp }}:{{ row.registration.networkPort }}</span></template>
        </el-table-column>
        <el-table-column label="到期时间" width="160" prop="registration.expires" />
        <el-table-column label="剩余" width="90">
          <template #default="{ row }">{{ row.registration.expiresInSeconds != null ? fmtDuration(row.registration.expiresInSeconds) : '-' }}</template>
        </el-table-column>
        <el-table-column prop="registration.agent" label="UA" min-width="160" show-overflow-tooltip />
        <el-table-column prop="registration.pingStatus" label="Ping" width="100" />
        <el-table-column label="操作" width="280" fixed="right">
          <template #default="{ row }">
            <el-button v-perm="'sip:test:playback'" link type="primary" size="small" @click="openPlayback(row as RegistrationRow)">播放音频</el-button>
            <el-button v-perm="'sip:test:bridge'" link type="primary" size="small" @click="openBridge(row as RegistrationRow)">通话测试</el-button>
            <el-button link size="small" @click="openTests(row as RegistrationRow)">查看测试</el-button>
            <el-button v-perm="'registration:control'" link type="danger" size="small" @click="flush(row as RegistrationRow)">清理</el-button>
          </template>
        </el-table-column>
      </el-table>
    </el-card>

    <PlaybackTestDialog v-model="playbackVisible" :row="current" @submitted="onSubmitted" />
    <BridgeTestDialog v-model="bridgeVisible" :row="current" @submitted="onSubmitted" />
    <SipTestDrawer v-model="testsVisible" :row="current" :focus-id="focusId" />
  </div>
</template>

<script setup lang="ts">
import { reactive, ref } from 'vue'
import { ElMessageBox } from 'element-plus'
import { api } from '@/api/http'
import { runOp } from '@/utils/ops'
import { useScopeStore } from '@/stores/scope'
import { fmtDuration } from '@/utils/format'
import type { NodeError, RegistrationRow, SipTestTask } from '@/api/types'
import NodeErrors from '@/components/NodeErrors.vue'
import PlaybackTestDialog from './tests/PlaybackTestDialog.vue'
import BridgeTestDialog from './tests/BridgeTestDialog.vue'
import SipTestDrawer from './tests/SipTestDrawer.vue'

const scope = useScopeStore()
const q = reactive({ user: '', domain: '', profile: '', contact: '' })
const data = ref<{ rows: RegistrationRow[]; errors: NodeError[]; truncated: boolean } | null>(null)
const loading = ref(false)
const searched = ref(false)
const current = ref<RegistrationRow | null>(null)
const playbackVisible = ref(false)
const bridgeVisible = ref(false)
const testsVisible = ref(false)
const focusId = ref<number | null>(null)
const diagnosing = ref(false)
const diagnosis = ref<RegistrationDiagnosis | null>(null)

interface RegistrationCheck { nodeId: number; nodeName: string; registration: RegistrationRow['registration']; natHint: string | null; expiryHint: string | null }
interface RegistrationDiagnosis { user: string; registered: boolean; nodeCount: number; entries: RegistrationCheck[]; errors: NodeError[]; truncated: boolean; conclusion: string }

async function diagnose() {
  diagnosing.value = true
  try {
    diagnosis.value = await api.get<RegistrationDiagnosis>('/sip/registrations/diagnose', { ...scope.params, user: q.user.trim(), domain: q.domain })
  } finally {
    diagnosing.value = false
  }
}

/**
 * 清理 FreeSWITCH 中的注册记录（终端会按自身周期重新注册）。含 @ 的 Call-ID 会被 FreeSWITCH 当作 user@host，
 * 只能清理该用户在此 Profile 的全部注册，需先明确告知。
 */
async function flush(row: RegistrationRow) {
  const reg = row.registration
  let scopeType: 'CALL_ID' | 'USER' = 'CALL_ID'
  if (reg.callId.includes('@')) {
    try {
      await ElMessageBox.confirm(`该注册的 Call-ID 含 @，FreeSWITCH 无法按 Call-ID 精确清理。是否清理用户 ${reg.user} 在 Profile ${reg.profile} 上的全部注册？`,
        '清理注册', { type: 'warning' })
    } catch {
      return
    }
    scopeType = 'USER'
  }
  const r = await runOp(`/sip/registrations/${row.nodeId}/${encodeURIComponent(reg.profile)}/flush`,
    { user: reg.user, callId: reg.callId, scope: scopeType })
  if (r) load(true)
}

function openPlayback(row: RegistrationRow) {
  current.value = row
  playbackVisible.value = true
}

function openBridge(row: RegistrationRow) {
  current.value = row
  bridgeVisible.value = true
}

function openTests(row: RegistrationRow) {
  current.value = row
  focusId.value = null
  testsVisible.value = true
}

/** 提交后立即展示任务进度 */
function onSubmitted(task: SipTestTask) {
  focusId.value = task.id
  testsVisible.value = true
}

async function load(refresh: boolean) {
  loading.value = true
  try {
    data.value = await api.get('/sip/registrations', { ...scope.params, ...q, refresh })
    searched.value = true
  } finally {
    loading.value = false
  }
}
</script>
