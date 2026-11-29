<template>
  <div v-loading="loading">
    <div class="toolbar" style="margin-bottom: 8px">
      <span class="muted">
        连接就绪时执行一次只读能力探测（version、show modules），平台加载 / 卸载模块后重新探测。
        最近探测：{{ fmtAgo(view?.probedAt ?? null) }}；API 命令 {{ view?.apiCount ?? 0 }} 个。
      </span>
      <div class="spacer" />
      <el-button size="small" icon="Refresh" :loading="refreshing" @click="refresh">重新探测</el-button>
    </div>
    <el-alert v-if="view?.probeError" type="warning" :closable="false" show-icon :title="`最近一次探测失败：${view.probeError}`"
              description="能力显示为“未知”时，平台不会假定功能可用，相关操作以实际执行结果为准。" style="margin-bottom: 8px" />
    <el-table :data="view?.items ?? []" size="small" border>
      <el-table-column prop="label" label="功能" min-width="220" />
      <el-table-column label="状态" width="90">
        <template #default="{ row }">
          <el-tag size="small" :type="capabilityMeta[row.status].type" disable-transitions>{{ capabilityMeta[row.status].label }}</el-tag>
        </template>
      </el-table-column>
      <el-table-column label="依赖" min-width="220">
        <template #default="{ row }"><span class="mono">{{ row.requires.join('、') }}</span></template>
      </el-table-column>
      <el-table-column label="说明" min-width="200" show-overflow-tooltip>
        <template #default="{ row }">{{ row.detail ?? '' }}</template>
      </el-table-column>
    </el-table>
    <h4>已加载模块</h4>
    <el-tag v-for="m in view?.modules ?? []" :key="m" style="margin: 3px" :type="m === 'mod_sofia' ? 'success' : 'info'">{{ m }}</el-tag>
    <el-empty v-if="view && !view.modules" description="尚未探测（节点离线或探测失败）" :image-size="60" />
  </div>
</template>

<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { api } from '@/api/http'
import { capabilityMeta, fmtAgo } from '@/utils/format'
import type { CapabilityView } from '@/api/types'

const props = defineProps<{ nodeId: number }>()
const view = ref<CapabilityView | null>(null)
const loading = ref(false)
const refreshing = ref(false)

async function load() {
  loading.value = true
  try {
    view.value = await api.get<CapabilityView>(`/nodes/${props.nodeId}/capabilities`)
  } finally {
    loading.value = false
  }
}

async function refresh() {
  refreshing.value = true
  try {
    view.value = await api.post<CapabilityView>(`/nodes/${props.nodeId}/capabilities/refresh`)
  } catch { /* 已提示 */ } finally {
    refreshing.value = false
  }
}

onMounted(load)
defineExpose({ load })
</script>

<style scoped>
h4 { margin: 16px 0 8px; }
</style>
