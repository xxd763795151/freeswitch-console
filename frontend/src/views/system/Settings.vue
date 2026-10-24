<template>
  <div class="page">
    <el-card shadow="never">
      <div class="toolbar">
        <span class="muted">修改后即时生效；标注「重连生效」的项需节点重连，「重启生效」的项需重启平台。</span>
        <div class="spacer" />
        <el-button @click="load">重置</el-button>
        <el-button type="primary" :disabled="!changedKeys.length" @click="save">保存（{{ changedKeys.length }} 项变更）</el-button>
      </div>
    </el-card>

    <el-card shadow="never" v-for="(items, cat) in grouped" :key="cat">
      <template #header><div class="card-title">{{ cat }}</div></template>
      <el-form label-width="260px" label-position="left">
        <el-form-item v-for="s in items" :key="s.key" :label="s.label">
          <el-switch v-if="s.type === 'BOOL'" v-model="values[s.key]" active-value="true" inactive-value="false" />
          <el-input-number v-else-if="s.type === 'INT'" :model-value="Number(values[s.key])" :min="s.min" :max="s.max"
                           @update:model-value="(v: number | undefined) => (values[s.key] = String(v ?? s.defaultValue))" controls-position="right" style="width: 200px" />
          <el-input v-else v-model="values[s.key]" :type="s.type === 'LIST' ? 'textarea' : 'text'" :autosize="{ minRows: 1, maxRows: 4 }" style="max-width: 560px" />
          <span class="muted hint">
            默认 {{ s.defaultValue.length > 40 ? s.defaultValue.slice(0, 40) + '…' : s.defaultValue }}
            <el-tag v-if="s.apply !== 'IMMEDIATE'" size="small" type="warning">{{ s.apply === 'RECONNECT' ? '重连生效' : '重启生效' }}</el-tag>
            <el-tag v-if="values[s.key] !== s.value" size="small" type="primary">已修改</el-tag>
          </span>
        </el-form-item>
      </el-form>
    </el-card>

    <el-card shadow="never">
      <template #header><div class="card-title">数据清理</div></template>
      <div class="toolbar">
        <span v-if="report">上次清理：{{ fmtTime(report.startedAt) }}，耗时 {{ report.durationMs }}ms，{{ report.completed ? '已完成' : '未全部完成' }}，删除 {{ JSON.stringify(report.deleted) }}</span>
        <span v-else class="muted">本次启动后尚未执行清理（每日按设定时间低峰自动执行）</span>
        <div class="spacer" />
        <el-button :loading="cleaning" @click="cleanup">立即执行清理</el-button>
      </div>
    </el-card>
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { api } from '@/api/http'
import { fmtTime } from '@/utils/format'

interface SettingView { key: string; category: string; label: string; type: string; value: string; defaultValue: string; min: number; max: number; apply: string }
interface Report { startedAt: string; durationMs: number; deleted: Record<string, number>; completed: boolean; error: string | null }

const settings = ref<SettingView[]>([])
const values = reactive<Record<string, string>>({})
const report = ref<Report | null>(null)
const cleaning = ref(false)

const grouped = computed(() => {
  const out: Record<string, SettingView[]> = {}
  for (const s of settings.value) (out[s.category] ??= []).push(s)
  return out
})
const changedKeys = computed(() => settings.value.filter(s => values[s.key] !== s.value).map(s => s.key))

async function load() {
  settings.value = await api.get<SettingView[]>('/settings')
  settings.value.forEach(s => (values[s.key] = s.value))
  report.value = await api.get<Report | null>('/retention/last', undefined, true).catch(() => null)
}

async function save() {
  const changes: Record<string, string> = {}
  changedKeys.value.forEach(k => (changes[k] = values[k]))
  await api.put('/settings', changes)
  ElMessage.success('已保存')
  load()
}

async function cleanup() {
  await ElMessageBox.confirm('立即按当前保留策略清理过期数据（小批量删除，最长运行 10 分钟）？', '数据清理', { type: 'warning' })
  cleaning.value = true
  try {
    report.value = await api.post<Report>('/retention/run')
    ElMessage.success('清理完成')
  } finally {
    cleaning.value = false
  }
}

onMounted(load)
</script>

<style scoped>
.hint { margin-left: 12px; display: inline-flex; gap: 6px; align-items: center; }
</style>
