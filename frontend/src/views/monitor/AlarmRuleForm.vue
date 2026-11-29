<template>
  <el-dialog :model-value="modelValue" :title="rule ? `编辑规则 · ${rule.name}` : '新建告警规则'" width="620px"
             @update:model-value="v => emit('update:modelValue', v)" @open="onOpen">
    <el-form label-width="110px">
      <el-form-item label="名称"><el-input v-model="form.name" maxlength="64" /></el-form-item>
      <el-form-item label="类型">
        <el-select v-model="form.alarmType" style="width: 100%" :disabled="!!rule?.builtin" @change="onType">
          <el-option v-for="t in types" :key="t.type" :label="t.label" :value="t.type" />
        </el-select>
        <div v-if="type" class="muted hint">{{ type.description }}（对象：{{ type.objectKind }}）</div>
      </el-form-item>
      <el-form-item label="级别">
        <el-radio-group v-model="form.severity">
          <el-radio-button v-for="s in ['CRITICAL', 'WARNING', 'INFO']" :key="s" :value="s">{{ severityMeta[s].label }}</el-radio-button>
        </el-radio-group>
      </el-form-item>
      <el-form-item label="范围">
        <el-select v-model="form.scopeType" style="width: 130px">
          <el-option label="全部节点" value="ALL" /><el-option label="节点分组" value="GROUP" /><el-option label="指定节点" value="NODE" />
        </el-select>
        <el-select v-if="form.scopeType === 'GROUP'" v-model="form.scopeId" placeholder="选择分组" style="width: 240px; margin-left: 8px">
          <el-option v-for="g in scope.groups" :key="g.id" :label="g.name" :value="g.id" />
        </el-select>
        <el-select v-if="form.scopeType === 'NODE'" v-model="form.scopeId" placeholder="选择节点" filterable style="width: 240px; margin-left: 8px">
          <el-option v-for="n in scope.nodes" :key="n.node.id" :label="n.node.name" :value="n.node.id" />
        </el-select>
      </el-form-item>
      <el-form-item label="阈值模式">
        <el-select v-model="form.thresholdMode" style="width: 200px">
          <el-option v-for="m in type?.modes ?? []" :key="m" :label="thresholdModeLabel[m] ?? m" :value="m" />
        </el-select>
      </el-form-item>
      <template v-if="type?.numeric">
        <el-form-item label="触发阈值">
          <el-input-number v-model="form.thresholdValue" :min="0" :max="form.thresholdMode === 'PERCENT' ? 100 : 1000000" :precision="1" />
          <span class="muted unit">{{ unit }}，达到即触发</span>
        </el-form-item>
        <el-form-item label="恢复值">
          <el-input-number v-model="form.recoveryValue" :min="0" :max="form.thresholdValue ?? 1000000" :precision="1" />
          <span class="muted unit">{{ unit }}，低于该值才视为恢复（防抖）</span>
        </el-form-item>
      </template>
      <el-form-item label="持续时间">
        <el-input-number v-model="form.durationSec" :min="0" :max="86400" /> <span class="muted unit">秒，条件持续满足后触发</span>
      </el-form-item>
      <el-form-item label="恢复持续">
        <el-input-number v-model="form.recoverySec" :min="0" :max="86400" /> <span class="muted unit">秒，恢复条件持续满足后恢复</span>
      </el-form-item>
      <el-form-item label="冷却时间">
        <el-input-number v-model="form.cooldownMin" :min="0" :max="1440" /> <span class="muted unit">分钟，恢复后此时间内再次触发时重新打开原告警</span>
      </el-form-item>
      <el-form-item v-if="type?.objectFilterable" label="限定对象">
        <el-select v-model="form.objects" multiple filterable allow-create default-first-option placeholder="留空表示全部；网关可填 profile/名称 或名称"
                   style="width: 100%" />
      </el-form-item>
      <el-form-item label="说明"><el-input v-model="form.description" type="textarea" :rows="2" maxlength="500" /></el-form-item>
      <el-form-item label="启用"><el-switch v-model="form.enabled" /></el-form-item>
    </el-form>
    <template #footer>
      <el-button @click="emit('update:modelValue', false)">取消</el-button>
      <el-button type="primary" :loading="saving" @click="save">保存</el-button>
    </template>
  </el-dialog>
</template>

<script setup lang="ts">
import { computed, reactive, ref } from 'vue'
import { ElMessage } from 'element-plus'
import { api } from '@/api/http'
import { useScopeStore } from '@/stores/scope'
import { severityMeta, thresholdModeLabel } from '@/utils/format'
import type { AlarmRule, AlarmRuleType } from '@/api/types'

const props = defineProps<{ modelValue: boolean; rule: AlarmRule | null; types: AlarmRuleType[] }>()
const emit = defineEmits<{ 'update:modelValue': [boolean]; saved: [] }>()
const scope = useScopeStore()
const saving = ref(false)
const form = reactive({
  name: '', alarmType: '', severity: 'WARNING', enabled: true, scopeType: 'ALL', scopeId: null as number | null,
  thresholdMode: 'NONE', thresholdValue: null as number | null, recoveryValue: null as number | null,
  durationSec: 60, recoverySec: 0, cooldownMin: 5, objects: [] as string[], description: ''
})

const type = computed(() => props.types.find(t => t.type === form.alarmType))
const unit = computed(() => (form.thresholdMode === 'PERCENT' ? '%' : form.alarmType === 'SPS_THRESHOLD' ? '次/秒'
  : form.alarmType.endsWith('FAILED') || form.alarmType === 'COLLECT_FAILURE' ? '次' : '个'))

function onOpen() {
  const r = props.rule
  if (r) {
    Object.assign(form, {
      name: r.name, alarmType: r.alarmType, severity: r.severity, enabled: r.enabled, scopeType: r.scopeType, scopeId: r.scopeId,
      thresholdMode: r.thresholdMode, thresholdValue: r.thresholdValue, recoveryValue: r.recoveryValue, durationSec: r.durationSec,
      recoverySec: r.recoverySec, cooldownMin: r.cooldownMin, objects: [...r.objects], description: r.description ?? ''
    })
  } else {
    Object.assign(form, { name: '', severity: 'WARNING', enabled: true, scopeType: 'ALL', scopeId: null, recoverySec: 0, cooldownMin: 5,
      objects: [], description: '' })
    form.alarmType = props.types[0]?.type ?? ''
    onType()
  }
}

function onType() {
  const t = type.value
  if (!t) return
  form.thresholdMode = t.modes[0]
  form.thresholdValue = t.defaultThreshold
  form.recoveryValue = t.defaultRecovery
  form.durationSec = t.defaultDurationSec
  if (!t.objectFilterable) form.objects = []
}

async function save() {
  saving.value = true
  const body = { ...form, scopeId: form.scopeType === 'ALL' ? null : form.scopeId,
    thresholdValue: type.value?.numeric ? form.thresholdValue : null, recoveryValue: type.value?.numeric ? form.recoveryValue : null }
  try {
    if (props.rule) await api.put(`/alarms/rules/${props.rule.id}`, body)
    else await api.post('/alarms/rules', body)
    ElMessage.success('已保存')
    emit('update:modelValue', false)
    emit('saved')
  } catch { /* 已提示 */ } finally {
    saving.value = false
  }
}
</script>

<style scoped>
.hint { line-height: 1.5; margin-top: 4px; width: 100%; }
.unit { margin-left: 8px; }
</style>
