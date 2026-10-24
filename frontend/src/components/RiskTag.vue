<template>
  <el-tag :type="meta.type" size="small">{{ meta.label }}</el-tag>
</template>

<script setup lang="ts">
import { computed } from 'vue'
import { riskMeta } from '@/utils/format'

const props = defineProps<{ level: string }>()
const meta = computed(() => riskMeta[props.level] ?? { label: props.level, type: 'info' })
</script>
