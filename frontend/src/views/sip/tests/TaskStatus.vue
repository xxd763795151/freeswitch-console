<template>
  <span class="status">
    <!-- 轮询刷新时状态频繁切换，关闭标签过渡动画避免新旧状态同时显示 -->
    <el-tag v-if="task.result" size="small" disable-transitions :type="sipTestResultMeta[task.result]?.type ?? 'info'">
      {{ sipTestResultMeta[task.result]?.label ?? task.result }}
    </el-tag>
    <el-tag v-else size="small" type="primary" effect="plain" disable-transitions>{{ sipTestPhaseLabel[task.phase] ?? task.phase }}</el-tag>
    <el-tag v-if="task.active && task.unconfirmed" size="small" type="warning" disable-transitions>状态待确认</el-tag>
  </span>
</template>

<script setup lang="ts">
import { sipTestPhaseLabel, sipTestResultMeta } from '@/utils/format'
import type { SipTestTask } from '@/api/types'

defineProps<{ task: SipTestTask }>()
</script>

<style scoped>
.status { display: inline-flex; gap: 4px; flex-wrap: wrap; }
</style>
