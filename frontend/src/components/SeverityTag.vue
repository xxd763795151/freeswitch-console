<template>
  <el-tag size="small" :type="severityMeta[severity]?.type ?? 'info'" :effect="severity === 'CRITICAL' ? 'dark' : 'light'" disable-transitions>
    {{ severityMeta[severity]?.label ?? severity }}
  </el-tag>
</template>

<script setup lang="ts">
import { severityMeta } from '@/utils/format'

defineProps<{ severity: string }>()
</script>
