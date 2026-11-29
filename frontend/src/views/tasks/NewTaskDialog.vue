<template>
  <el-dialog :model-value="modelValue" title="新建批量任务" width="620px" @update:model-value="emit('update:modelValue', $event)" @open="reset">
    <el-form label-width="100px">
      <el-form-item label="操作" required>
        <el-select v-model="form.op" style="width: 100%">
          <el-option v-for="t in allowedTypes" :key="t.op" :label="t.label" :value="t.op" />
        </el-select>
      </el-form-item>
      <el-form-item v-if="form.op === 'COMMAND'" label="命令" required>
        <el-input v-model="form.command" class="mono" placeholder="FreeSWITCH API 命令（批量任务只支持 api 方式）" @input="classifyLater" />
        <div v-if="risk" class="toolbar" style="margin-top: 4px">
          <RiskTag :level="risk.level" /><span class="muted">{{ risk.reason }}</span>
        </div>
      </el-form-item>
      <el-form-item label="目标" required>
        <el-radio-group v-model="targetMode" style="margin-bottom: 6px">
          <el-radio-button value="nodes">选择节点</el-radio-button>
          <el-radio-button value="group">节点分组</el-radio-button>
        </el-radio-group>
        <el-select v-if="targetMode === 'nodes'" v-model="form.nodeIds" multiple filterable collapse-tags collapse-tags-tooltip
                   style="width: 100%" placeholder="选择节点">
          <el-option v-for="n in scope.scopedNodes" :key="n.node.id" :label="n.node.name" :value="n.node.id">
            <span>{{ n.node.name }}</span><span class="muted" style="float: right">{{ n.runtime.online ? '' : '离线' }}</span>
          </el-option>
        </el-select>
        <el-select v-else v-model="form.groupId" filterable style="width: 100%" placeholder="选择分组（仅包含有权限的节点）">
          <el-option v-for="g in scope.groups" :key="g.id" :label="g.name" :value="g.id" />
        </el-select>
      </el-form-item>
      <el-form-item label="执行控制">
        <span class="muted">最大并发节点</span>
        <el-input-number v-model="form.maxConcurrency" :min="1" :max="50" size="small" style="margin: 0 12px 0 6px" />
        <el-checkbox v-model="form.stopOnFailure">失败即停</el-checkbox>
      </el-form-item>
      <el-alert type="info" :closable="false"
                title="任务按并发上限分批下发，同一节点同一时间只执行一个任务项；高风险命令强制逐节点串行并失败即停。取消只影响尚未下发的节点，已下发的命令不能撤回。" />
    </el-form>
    <template #footer>
      <el-button @click="emit('update:modelValue', false)">取消</el-button>
      <el-button type="primary" :loading="submitting" :disabled="!canSubmit" @click="submit">创建任务</el-button>
    </template>
  </el-dialog>
</template>

<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import { api } from '@/api/http'
import { useAuthStore } from '@/stores/auth'
import { useScopeStore } from '@/stores/scope'
import { newRequestId } from '@/utils/format'
import type { OpsTask } from '@/api/types'
import RiskTag from '@/components/RiskTag.vue'

interface OpType { op: string; label: string; permissions: string[] }

const props = defineProps<{ modelValue: boolean; presetOp?: string; presetNodeIds?: number[] }>()
const emit = defineEmits<{ (e: 'update:modelValue', v: boolean): void; (e: 'created', task: OpsTask): void }>()

const auth = useAuthStore()
const scope = useScopeStore()
const types = ref<OpType[]>([])
const targetMode = ref<'nodes' | 'group'>('nodes')
const submitting = ref(false)
const risk = ref<{ level: string; reason: string } | null>(null)
let classifyTimer: number | undefined
let requestId = newRequestId()
const form = reactive({ op: 'STATUS', command: '', nodeIds: [] as number[], groupId: null as number | null,
  maxConcurrency: 5, stopOnFailure: false })

const allowedTypes = computed(() => types.value.filter(t => t.permissions.every(p => auth.has(p))))
const canSubmit = computed(() => form.op && (form.op !== 'COMMAND' || form.command.trim())
  && (targetMode.value === 'nodes' ? form.nodeIds.length > 0 : form.groupId != null))

function reset() {
  requestId = newRequestId()
  form.op = props.presetOp ?? 'STATUS'
  form.command = ''
  form.nodeIds = props.presetNodeIds ?? (scope.nodeId ? [scope.nodeId] : [])
  form.groupId = scope.groupId
  targetMode.value = form.nodeIds.length || !scope.groupId ? 'nodes' : 'group'
  risk.value = null
}

function classifyLater() {
  window.clearTimeout(classifyTimer)
  classifyTimer = window.setTimeout(async () => {
    const c = form.command.trim()
    risk.value = c ? await api.post<{ level: string; reason: string }>('/console/classify', { command: c.replace(/^api\s+/i, '') }, true).catch(() => null) : null
  }, 300)
}

async function submit() {
  submitting.value = true
  try {
    const task = await api.post<OpsTask>('/tasks', {
      op: form.op, command: form.op === 'COMMAND' ? form.command.trim() : undefined, requestId,
      nodeIds: targetMode.value === 'nodes' ? form.nodeIds : undefined,
      groupId: targetMode.value === 'group' ? form.groupId : undefined,
      maxConcurrency: form.maxConcurrency, stopOnFailure: form.stopOnFailure
    })
    emit('update:modelValue', false)
    emit('created', task)
  } catch { /* 已提示或已取消 */ } finally {
    submitting.value = false
  }
}

onMounted(async () => {
  await scope.refresh()
  types.value = await api.get<OpType[]>('/tasks/ops')
})
</script>
