<template>
  <el-dialog :model-value="modelValue" title="双终端通话测试" width="760px" append-to-body
             @update:model-value="v => emit('update:modelValue', v)" @open="onOpen">
    <template v-if="row">
      <TargetInfo :row="row" title="A 端（先呼叫）" />
      <div class="section">
        <div class="toolbar">
          <b>B 端（A 接听后呼叫）</b>
          <span class="muted">仅限同一节点 {{ row.nodeName }} 下的终端，可跨 Profile</span>
          <div class="spacer" />
          <el-input v-model="search" placeholder="用户（由 FreeSWITCH 过滤）" clearable size="small" style="width: 200px" @change="loadCandidates" />
          <el-button size="small" icon="Refresh" :loading="loading" @click="loadCandidates">查询</el-button>
        </div>
        <NodeErrors :errors="errors" />
        <el-table :data="candidates" size="small" max-height="240" highlight-current-row v-loading="loading"
                  @current-change="(r: RegistrationRow | null) => (b = r)">
          <el-table-column width="40">
            <template #default="{ row: r }"><el-radio :model-value="b === r" @click.prevent="b = r as RegistrationRow" /></template>
          </el-table-column>
          <el-table-column prop="registration.profile" label="Profile" width="100" />
          <el-table-column prop="registration.user" label="用户" min-width="150" show-overflow-tooltip />
          <el-table-column label="Contact" min-width="240" show-overflow-tooltip>
            <template #default="{ row: r }"><span class="mono">{{ r.registration.contact }}</span></template>
          </el-table-column>
          <el-table-column prop="registration.agent" label="UA" width="140" show-overflow-tooltip />
        </el-table>
        <div class="muted hint">同一分机的不同 Contact 可分别作为 A、B 端；A、B 必须是不同的终端。</div>
      </div>
      <el-form label-width="110px" inline class="params">
        <el-form-item label="A 端振铃超时">
          <el-input-number v-model="form.ringTimeoutA" :min="5" :max="options?.maxRingTimeoutSec ?? 60" size="small" />
        </el-form-item>
        <el-form-item label="B 端振铃超时">
          <el-input-number v-model="form.ringTimeoutB" :min="5" :max="options?.maxRingTimeoutSec ?? 60" size="small" />
        </el-form-item>
        <el-form-item label="最大通话时长">
          <el-input-number v-model="form.maxDurationSec" :min="10" :max="options?.maxDurationSec ?? 600" size="small" />
        </el-form-item>
        <el-form-item label="主叫名称">
          <el-input v-model="form.callerIdName" :placeholder="options?.callerIdName" clearable size="small" style="width: 160px" />
        </el-form-item>
        <el-form-item label="主叫号码">
          <el-input v-model="form.callerIdNumber" :placeholder="options?.callerIdNumber" clearable size="small" style="width: 160px" />
        </el-form-item>
      </el-form>
    </template>
    <template #footer>
      <el-button @click="emit('update:modelValue', false)">取消</el-button>
      <el-button type="primary" :loading="submitting" :disabled="!b" @click="submit">发起测试</el-button>
    </template>
  </el-dialog>
</template>

<script setup lang="ts">
import { reactive, ref } from 'vue'
import { ElMessage } from 'element-plus'
import { api } from '@/api/http'
import { newRequestId } from '@/utils/format'
import type { NodeError, RegistrationRow, SipTestOptions, SipTestTask } from '@/api/types'
import NodeErrors from '@/components/NodeErrors.vue'
import TargetInfo from './TargetInfo.vue'
import { sameTarget, toTarget } from './target'

const props = defineProps<{ modelValue: boolean; row: RegistrationRow | null }>()
const emit = defineEmits<{ 'update:modelValue': [boolean]; submitted: [SipTestTask] }>()

const options = ref<SipTestOptions | null>(null)
const candidates = ref<RegistrationRow[]>([])
const errors = ref<NodeError[]>([])
const b = ref<RegistrationRow | null>(null)
const search = ref('')
const loading = ref(false)
const submitting = ref(false)
const form = reactive({ ringTimeoutA: 30, ringTimeoutB: 30, maxDurationSec: 300, callerIdName: '', callerIdNumber: '' })
let requestId = ''

async function onOpen() {
  requestId = newRequestId()
  b.value = null
  candidates.value = []
  search.value = ''
  if (!props.row) return
  loadCandidates()
  options.value = await api.get<SipTestOptions>('/sip/tests/options', { nodeId: props.row.nodeId })
  form.ringTimeoutA = form.ringTimeoutB = options.value.defaultRingTimeoutSec
  form.maxDurationSec = options.value.defaultMaxDurationSec
}

async function loadCandidates() {
  if (!props.row) return
  loading.value = true
  try {
    const data = await api.get<{ rows: RegistrationRow[]; errors: NodeError[] }>('/sip/registrations',
      { nodeId: props.row.nodeId, user: search.value.trim() })
    candidates.value = data.rows.filter(r => !sameTarget(r, props.row!))
    errors.value = data.errors
    if (b.value && !candidates.value.some(r => sameTarget(r, b.value!))) b.value = null
  } finally {
    loading.value = false
  }
}

async function submit() {
  if (!props.row || !b.value) return
  submitting.value = true
  try {
    const task = await api.post<SipTestTask>('/sip/tests/bridge', {
      a: toTarget(props.row), b: toTarget(b.value), ...form, requestId
    })
    ElMessage.success(`测试 #${task.id} 命令已提交，正在呼叫 A 端`)
    emit('submitted', task)
    emit('update:modelValue', false)
  } catch {
    /* 已提示或已取消 */
  } finally {
    submitting.value = false
  }
}
</script>

<style scoped>
.section { margin-top: 14px; }
.hint { font-size: 12px; margin-top: 4px; }
.params { margin-top: 12px; }
</style>
