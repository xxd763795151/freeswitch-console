<template>
  <el-tag :type="meta.type" size="small" effect="light">{{ meta.label }}</el-tag>
</template>

<script setup lang="ts">
import { computed } from 'vue'
import { stateMeta } from '@/utils/format'
import type { ConnState } from '@/api/types'

const props = defineProps<{ state: ConnState }>()
const meta = computed(() => stateMeta[props.state] ?? { label: props.state, type: 'info' })
</script>
