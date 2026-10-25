<template>
  <div v-loading="loading">
    <div class="toolbar" style="margin-bottom: 8px">
      <template v-if="current">
        <el-tag type="warning" disable-transitions>维护中</el-tag>
        <span>{{ current.reason }}</span>
        <span class="muted">至 {{ fmtTime(current.endsAt) }}（{{ current.createdBy }}）</span>
        <el-button v-if="auth.has('alarm:manage')" size="small" type="danger" plain @click="end">结束维护</el-button>
      </template>
      <template v-else-if="auth.has('alarm:manage')">
        <el-input v-model="reason" size="small" placeholder="维护原因" style="width: 220px" />
        <el-select v-model="hours" size="small" style="width: 110px">
          <el-option v-for="h in [1, 2, 4, 8, 24]" :key="h" :label="`${h} 小时`" :value="h" />
        </el-select>
        <el-button size="small" :disabled="!reason.trim()" @click="start">开始维护</el-button>
        <span class="muted">维护期间不产生该节点的新告警，不影响 FreeSWITCH。</span>
      </template>
      <span v-else class="muted">未处于维护期</span>
      <div class="spacer" />
      <el-link type="primary" @click="router.push({ path: '/monitor/alarms', query: { nodeId: String(nodeId), tab: 'records' } })">告警历史</el-link>
    </div>
    <el-table :data="alarms" size="small" border>
      <el-table-column label="级别" width="70"><template #default="{ row }"><SeverityTag :severity="row.severity" /></template></el-table-column>
      <el-table-column prop="ruleName" label="告警" width="150" />
      <el-table-column label="对象" width="140" show-overflow-tooltip><template #default="{ row }">{{ row.objectKey === '-' ? '节点' : row.objectKey }}</template></el-table-column>
      <el-table-column prop="message" label="说明" min-width="240" show-overflow-tooltip />
      <el-table-column label="触发时间" width="160"><template #default="{ row }">{{ fmtTime(row.firedAt) }}</template></el-table-column>
      <el-table-column label="确认" width="110"><template #default="{ row }">{{ row.acked ? row.ackedBy : '未确认' }}</template></el-table-column>
    </el-table>
    <el-empty v-if="!loading && !alarms.length" description="该节点当前没有告警" :image-size="50" />
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { api } from '@/api/http'
import { useAuthStore } from '@/stores/auth'
import { fmtTime } from '@/utils/format'
import type { AlarmRecord, MaintenanceWindow, PageResult } from '@/api/types'
import SeverityTag from '@/components/SeverityTag.vue'

const props = defineProps<{ nodeId: number }>()
const router = useRouter()
const auth = useAuthStore()
const loading = ref(false)
const alarms = ref<AlarmRecord[]>([])
const windows = ref<MaintenanceWindow[]>([])
const reason = ref('')
const hours = ref(2)
const current = computed(() => windows.value.find(w => w.active) ?? null)

async function load() {
  loading.value = true
  try {
    const [a, w] = await Promise.all([
      api.get<AlarmRecord[]>('/alarms/active', { nodeId: props.nodeId }, true),
      api.get<PageResult<MaintenanceWindow>>('/alarms/maintenance', { nodeId: props.nodeId, active: true, size: 5 }, true)
    ])
    alarms.value = a
    windows.value = w.records
  } catch { /* 保留上次结果 */ } finally {
    loading.value = false
  }
}

async function start() {
  try {
    await api.post('/alarms/maintenance', { nodeId: props.nodeId, reason: reason.value.trim(), durationMin: hours.value * 60 })
    ElMessage.success('已开始维护')
    reason.value = ''
    load()
  } catch { /* 已提示 */ }
}

async function end() {
  if (!current.value) return
  try {
    await api.post(`/alarms/maintenance/${current.value.id}/end`)
    ElMessage.success('维护已结束')
    load()
  } catch { /* 已提示 */ }
}

onMounted(load)
</script>
