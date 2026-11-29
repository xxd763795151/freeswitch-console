<template>
  <div>
    <el-empty v-if="!events.length" :description="emptyText ?? '尚未采集到事件'" :image-size="60" />
    <el-table v-else :data="events" size="small" border max-height="calc(100vh - 360px)" row-key="seq">
      <el-table-column type="expand">
        <template #default="{ row }">
          <div style="padding: 0 16px">
            <el-alert v-if="row.headersTruncated" type="info" :closable="false" title="事件内容超过单条上限，部分字段未保留" style="margin-bottom: 6px" />
            <KvTable :data="row.headers" :max-height="360" />
          </div>
        </template>
      </el-table-column>
      <el-table-column label="时间" width="110">
        <template #default="{ row }"><span class="mono">{{ time(row.eventTime ?? row.receivedAt) }}</span></template>
      </el-table-column>
      <el-table-column label="事件" width="200">
        <template #default="{ row }"><el-tag size="small" :type="eventType(row.eventName)" disable-transitions>{{ row.eventName }}</el-tag></template>
      </el-table-column>
      <el-table-column label="Channel" min-width="150">
        <template #default="{ row }">
          <span class="mono" :title="row.uniqueId ?? ''">{{ leg(row.uniqueId) }}</span>
          <span class="muted"> {{ row.direction ?? '' }}</span>
        </template>
      </el-table-column>
      <el-table-column label="主叫 → 被叫" min-width="160">
        <template #default="{ row }">{{ row.callerNumber ?? '-' }} → {{ row.destinationNumber ?? '-' }}</template>
      </el-table-column>
      <el-table-column label="说明" min-width="200" show-overflow-tooltip>
        <template #default="{ row }">
          <span v-if="row.hangupCause">挂断原因 {{ row.hangupCause }}</span>
          <span v-else-if="row.otherLegUuid">对端 {{ row.otherLegUuid.slice(0, 8) }}</span>
          <span v-else-if="row.answerState">{{ row.answerState }}</span>
          <span class="muted"> {{ row.channelName ?? '' }}</span>
        </template>
      </el-table-column>
    </el-table>
  </div>
</template>

<script setup lang="ts">
import { computed } from 'vue'
import type { TraceEvent } from '@/api/types'
import KvTable from '@/components/KvTable.vue'

const props = defineProps<{ events: TraceEvent[]; emptyText?: string }>()

/** Channel 首次出现的顺序，用于给各条腿编号。 */
const legOrder = computed(() => {
  const order = new Map<string, number>()
  for (const e of props.events) {
    if (e.uniqueId && !order.has(e.uniqueId)) order.set(e.uniqueId, order.size)
  }
  return order
})

/** 同一通话的各条腿用短编号区分：A 为最先出现的 Channel。 */
function leg(uniqueId: string | null) {
  if (!uniqueId) return '-'
  const i = legOrder.value.get(uniqueId) ?? 0
  return `${String.fromCharCode(65 + (i % 26))} · ${uniqueId.slice(0, 8)}`
}

function time(v: string) {
  const d = new Date(v)
  if (isNaN(d.getTime())) return v
  const p = (n: number, l = 2) => String(n).padStart(l, '0')
  return `${p(d.getHours())}:${p(d.getMinutes())}:${p(d.getSeconds())}.${p(d.getMilliseconds(), 3)}`
}

function eventType(name: string) {
  if (name.includes('HANGUP') || name === 'CHANNEL_DESTROY') return 'danger'
  if (name === 'CHANNEL_ANSWER' || name === 'CHANNEL_BRIDGE') return 'success'
  if (name.includes('PROGRESS')) return 'warning'
  return 'info'
}
</script>
