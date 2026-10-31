<template>
  <div>
    <el-empty v-if="!messages.length" :description="emptyText ?? '尚未捕获到 SIP 消息'" :image-size="60" />
    <el-table v-else :data="messages" size="small" border max-height="calc(100vh - 380px)" row-key="seq">
      <el-table-column type="expand">
        <template #default="{ row }">
          <div class="raw-wrap">
            <SipMessageDetail :message="row as SipMessage" />
          </div>
        </template>
      </el-table-column>
      <el-table-column label="时间" width="110">
        <template #default="{ row }"><span class="mono" :title="`FreeSWITCH 时间 ${row.logTime}`">{{ sipClock(row.receivedAt) }}</span></template>
      </el-table-column>
      <el-table-column label="方向" width="76">
        <template #default="{ row }">
          <el-tag size="small" :type="row.send ? 'primary' : 'success'" disable-transitions>{{ row.send ? '发出 →' : '← 收到' }}</el-tag>
        </template>
      </el-table-column>
      <el-table-column label="对端" min-width="150">
        <template #default="{ row }"><span class="mono">{{ row.transport }}/{{ row.remoteAddress }}:{{ row.remotePort }}</span></template>
      </el-table-column>
      <el-table-column label="消息" min-width="260" show-overflow-tooltip>
        <template #default="{ row }">
          <span class="mono" :class="statusClass(row.statusCode)">{{ sipSummary(row as SipMessage) }}</span>
          <el-tag v-if="row.incomplete" size="small" type="warning" style="margin-left: 4px" disable-transitions>不完整</el-tag>
        </template>
      </el-table-column>
      <el-table-column label="Call-ID" min-width="170" show-overflow-tooltip>
        <template #default="{ row }">
          <el-link v-if="row.callId" type="primary" class="mono" @click="emit('call', row.callId)">{{ row.callId }}</el-link>
          <span v-else class="muted">-</span>
        </template>
      </el-table-column>
      <el-table-column label="CSeq" width="120" show-overflow-tooltip>
        <template #default="{ row }"><span class="mono">{{ row.cseq ?? '-' }}</span></template>
      </el-table-column>
      <el-table-column label="Profile" width="110">
        <template #default="{ row }">
          <span v-if="row.profile" :title="sipProfileSourceLabel(row.profileSource)">{{ row.profile }}<span class="muted">（推断）</span></span>
          <span v-else class="muted" title="无法从消息中判断所属 Profile">未知</span>
        </template>
      </el-table-column>
    </el-table>
  </div>
</template>

<script setup lang="ts">
import type { SipMessage } from '@/api/types'
import { sipSummary } from '@/utils/format'
import { sipClock, sipProfileSourceLabel } from '@/utils/sipTrace'
import SipMessageDetail from './SipMessageDetail.vue'

defineProps<{ messages: SipMessage[]; emptyText?: string }>()
const emit = defineEmits<{ call: [string] }>()

function statusClass(code: number | null) {
  if (code == null) return ''
  if (code >= 400) return 'st-err'
  if (code >= 200) return 'st-ok'
  return 'st-prov'
}
</script>

<style scoped>
.raw-wrap { padding: 0 16px; }
.st-ok { color: #67c23a; }
.st-err { color: #f56c6c; }
.st-prov { color: #909399; }
</style>
