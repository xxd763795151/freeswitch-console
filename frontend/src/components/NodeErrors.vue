<template>
  <el-alert v-if="errors && errors.length" type="warning" :closable="false" show-icon>
    <template #title>部分节点查询失败（不影响其他节点数据）</template>
    <div v-for="e in errors" :key="e.nodeId + e.message" class="muted">
      <b>{{ e.nodeName }}</b>：{{ e.message }}
    </div>
  </el-alert>
</template>

<script setup lang="ts">
import type { NodeError } from '@/api/types'

defineProps<{ errors: NodeError[] | null | undefined }>()
</script>
