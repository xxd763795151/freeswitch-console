<template>
  <div class="page">
    <el-card shadow="never">
      <div class="toolbar">
        <span class="card-title">告警规则</span>
        <span class="muted">预置规则可调整阈值、级别、范围与启停，不能删除；规则停用或删除后其活动告警自动恢复，历史记录保留。</span>
        <div class="spacer" />
        <el-button v-if="auth.has('alarm:manage')" type="primary" icon="Plus" @click="edit(null)">新建规则</el-button>
      </div>
      <el-table :data="rules" size="small" border v-loading="loading" style="margin-top: 8px">
        <el-table-column label="名称" min-width="150">
          <template #default="{ row }">
            {{ row.name }} <el-tag v-if="row.builtin" size="small" type="info" disable-transitions>预置</el-tag>
            <div class="muted">{{ row.typeLabel }}</div>
          </template>
        </el-table-column>
        <el-table-column label="级别" width="70"><template #default="{ row }"><SeverityTag :severity="row.severity" /></template></el-table-column>
        <el-table-column prop="scopeLabel" label="范围" width="140" show-overflow-tooltip />
        <el-table-column label="条件" min-width="230">
          <template #default="{ row }">{{ condition(row as AlarmRule) }}</template>
        </el-table-column>
        <el-table-column label="冷却" width="80"><template #default="{ row }">{{ row.cooldownMin }} 分钟</template></el-table-column>
        <el-table-column prop="description" label="说明" min-width="200" show-overflow-tooltip />
        <el-table-column label="启用" width="80">
          <template #default="{ row }">
            <el-switch :model-value="row.enabled" :disabled="!auth.has('alarm:manage')" @change="(v: string | number | boolean) => toggle(row as AlarmRule, !!v)" />
          </template>
        </el-table-column>
        <el-table-column v-if="auth.has('alarm:manage')" label="操作" width="120">
          <template #default="{ row }">
            <el-button link type="primary" size="small" @click="edit(row as AlarmRule)">编辑</el-button>
            <el-button v-if="!row.builtin" link type="danger" size="small" @click="remove(row as AlarmRule)">删除</el-button>
          </template>
        </el-table-column>
      </el-table>
    </el-card>
    <AlarmRuleForm v-model="formVisible" :rule="editing" :types="types" @saved="load" />
  </div>
</template>

<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { api } from '@/api/http'
import { useAuthStore } from '@/stores/auth'
import { useScopeStore } from '@/stores/scope'
import { thresholdModeLabel } from '@/utils/format'
import type { AlarmRule, AlarmRuleType } from '@/api/types'
import SeverityTag from '@/components/SeverityTag.vue'
import AlarmRuleForm from './AlarmRuleForm.vue'

const auth = useAuthStore()
const scope = useScopeStore()
const rules = ref<AlarmRule[]>([])
const types = ref<AlarmRuleType[]>([])
const loading = ref(false)
const formVisible = ref(false)
const editing = ref<AlarmRule | null>(null)

function condition(r: AlarmRule) {
  const parts: string[] = []
  if (r.thresholdValue != null) {
    const unit = r.thresholdMode === 'PERCENT' ? '%' : ''
    parts.push(`≥ ${r.thresholdValue}${unit} 触发`)
    if (r.recoveryValue != null) parts.push(`< ${r.recoveryValue}${unit} 恢复`)
  } else {
    parts.push(thresholdModeLabel[r.thresholdMode] ?? r.thresholdMode)
  }
  parts.push(`持续 ${r.durationSec}s`)
  if (r.recoverySec) parts.push(`恢复持续 ${r.recoverySec}s`)
  if (r.objects.length) parts.push(`限定 ${r.objects.join('、')}`)
  return parts.join('，')
}

async function load() {
  loading.value = true
  try {
    rules.value = await api.get<AlarmRule[]>('/alarms/rules')
  } catch { /* 已提示 */ } finally {
    loading.value = false
  }
}

function edit(r: AlarmRule | null) {
  editing.value = r
  formVisible.value = true
}

async function toggle(r: AlarmRule, enabled: boolean) {
  try {
    await api.post(`/alarms/rules/${r.id}/${enabled ? 'enable' : 'disable'}`)
    ElMessage.success(enabled ? '已启用' : '已停用')
    load()
  } catch { /* 已提示 */ }
}

async function remove(r: AlarmRule) {
  try {
    await ElMessageBox.confirm(`删除规则「${r.name}」？其活动告警将在下次评估时恢复，历史记录保留。`, '删除规则', { type: 'warning' })
  } catch {
    return
  }
  try {
    await api.del(`/alarms/rules/${r.id}`)
    ElMessage.success('已删除')
    load()
  } catch { /* 已提示 */ }
}

onMounted(async () => {
  await scope.refresh()
  types.value = await api.get<AlarmRuleType[]>('/alarms/rule-types', undefined, true).catch(() => [])
  load()
})
</script>
