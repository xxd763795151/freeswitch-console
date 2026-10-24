<template>
  <div class="kv">
    <div class="toolbar" v-if="filterable">
      <el-input v-model="keyword" placeholder="按名称或值过滤" clearable size="small" style="width: 260px" prefix-icon="Search" />
      <span class="muted">{{ rows.length }} 项</span>
      <div class="spacer" />
      <el-button size="small" @click="copyAll">复制全部</el-button>
    </div>
    <el-table :data="rows" size="small" border :max-height="maxHeight" empty-text="无数据">
      <el-table-column prop="key" label="名称" min-width="220" show-overflow-tooltip>
        <template #default="{ row }"><span class="mono">{{ row.key }}</span></template>
      </el-table-column>
      <el-table-column prop="value" label="值" min-width="300">
        <template #default="{ row }"><span class="mono value">{{ row.value }}</span></template>
      </el-table-column>
      <el-table-column label="" width="70" align="center">
        <template #default="{ row }">
          <el-button link size="small" @click="copy(row as any)">复制</el-button>
        </template>
      </el-table-column>
    </el-table>
  </div>
</template>

<script setup lang="ts">
import { computed, ref } from 'vue'
import { ElMessage } from 'element-plus'
import { copyText } from '@/utils/format'

const props = withDefaults(defineProps<{ data: Record<string, unknown> | null | undefined; filterable?: boolean; maxHeight?: number }>(), {
  filterable: true,
  maxHeight: 520
})
const keyword = ref('')

const rows = computed(() => {
  const kw = keyword.value.trim().toLowerCase()
  return Object.entries(props.data ?? {})
    .map(([key, value]) => ({ key, value: value === null || value === undefined ? '' : String(value) }))
    .filter(r => !kw || r.key.toLowerCase().includes(kw) || r.value.toLowerCase().includes(kw))
})

async function copy(row: { key: string; value: string }) {
  if (await copyText(row.value)) ElMessage.success('已复制')
}

async function copyAll() {
  if (await copyText(rows.value.map(r => `${r.key}: ${r.value}`).join('\n'))) ElMessage.success('已复制')
}
</script>

<style scoped>
.kv { display: flex; flex-direction: column; gap: 8px; }
.value { word-break: break-all; white-space: pre-wrap; }
</style>
