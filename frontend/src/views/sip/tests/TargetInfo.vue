<template>
  <el-descriptions :column="2" border size="small" :title="title">
    <el-descriptions-item label="节点">{{ row.nodeName }}</el-descriptions-item>
    <el-descriptions-item label="Profile">{{ row.registration.profile }}</el-descriptions-item>
    <el-descriptions-item label="用户" :span="2">{{ row.registration.user }}</el-descriptions-item>
    <el-descriptions-item label="Contact" :span="2"><span class="mono contact">{{ row.registration.contact }}</span></el-descriptions-item>
    <el-descriptions-item label="来源">{{ row.registration.networkIp }}:{{ row.registration.networkPort }}</el-descriptions-item>
    <el-descriptions-item label="UA">{{ row.registration.agent || '-' }}</el-descriptions-item>
  </el-descriptions>
</template>

<script setup lang="ts">
import type { RegistrationRow } from '@/api/types'

defineProps<{ row: RegistrationRow; title?: string }>()
</script>

<style scoped>
.contact { word-break: break-all; }
</style>
