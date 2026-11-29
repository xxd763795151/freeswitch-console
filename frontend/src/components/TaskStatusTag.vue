<template>
  <el-tag size="small" :type="meta.type" disable-transitions>{{ meta.label }}</el-tag>
</template>

<script setup lang="ts">
import { computed } from 'vue'
import { taskStatusMeta } from '@/utils/format'

const props = defineProps<{ status: string }>()
const meta = computed(() => taskStatusMeta[props.status] ?? { label: props.status, type: 'info' as const })
</script>
