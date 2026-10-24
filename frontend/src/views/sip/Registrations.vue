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
      </div>
      <div class="muted" style="margin-top: 6px">
        注册查询按需执行，不做后台全量扫描。未指定用户时会查询所选范围内每个 Profile 的全部注册，节点较多时请先选择节点。
      </div>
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
        <el-table-column label="操作" width="230" fixed="right">
          <template #default="{ row }">
            <el-button v-perm="'sip:test:playback'" link type="primary" size="small" @click="openPlayback(row as RegistrationRow)">播放音频</el-button>
            <el-button v-perm="'sip:test:bridge'" link type="primary" size="small" @click="openBridge(row as RegistrationRow)">通话测试</el-button>
            <el-button link size="small" @click="openTests(row as RegistrationRow)">查看测试</el-button>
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
import { api } from '@/api/http'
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
