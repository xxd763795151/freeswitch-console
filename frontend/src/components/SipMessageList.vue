<template>
  <div>
    <el-empty v-if="!messages.length" :description="emptyText ?? '尚未捕获到 SIP 消息'" :image-size="60" />
    <el-table v-else :data="messages" size="small" border max-height="calc(100vh - 380px)" row-key="seq">
      <el-table-column type="expand">
        <template #default="{ row }">
          <div class="raw-wrap">
            <div class="toolbar raw-head">
              <span class="mono muted">{{ row.send ? 'send' : 'recv' }} {{ row.bytes }} bytes {{ row.send ? 'to' : 'from' }}
                {{ row.transport }}/[{{ row.remoteAddress }}]:{{ row.remotePort }} at {{ row.logTime }}</span>
              <div class="spacer" />
              <el-button link size="small" icon="DocumentCopy" @click="copy(row.text)">复制</el-button>
            </div>
            <el-alert v-if="row.incomplete" type="warning" :closable="false" title="消息不完整（输出交错、日志被丢弃或连接中断）" style="margin-bottom: 6px" />
            <el-alert v-if="row.truncated" type="info" :closable="false" title="消息超过保留长度，已截断" style="margin-bottom: 6px" />
            <pre class="raw">{{ row.text }}</pre>
          </div>
        </template>
      </el-table-column>
      <el-table-column label="时间" width="110">
        <template #default="{ row }"><span class="mono" :title="`FreeSWITCH 时间 ${row.logTime}`">{{ clock(row.receivedAt) }}</span></template>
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
          <span v-if="row.profile" :title="sourceLabel(row.profileSource)">{{ row.profile }}<span class="muted">（推断）</span></span>
          <span v-else class="muted" title="无法从消息中判断所属 Profile">未知</span>
        </template>
      </el-table-column>
    </el-table>
  </div>
</template>

<script setup lang="ts">
import { ElMessage } from 'element-plus'
import type { SipMessage } from '@/api/types'
import { copyText, sipSummary } from '@/utils/format'

defineProps<{ messages: SipMessage[]; emptyText?: string }>()
const emit = defineEmits<{ call: [string] }>()

function clock(v: string) {
  const d = new Date(v)
  if (isNaN(d.getTime())) return v
  const p = (n: number, l = 2) => String(n).padStart(l, '0')
  return `${p(d.getHours())}:${p(d.getMinutes())}:${p(d.getSeconds())}.${p(d.getMilliseconds(), 3)}`
}

function statusClass(code: number | null) {
  if (code == null) return ''
  if (code >= 400) return 'st-err'
  if (code >= 200) return 'st-ok'
  return 'st-prov'
}

function sourceLabel(source: string | null) {
  return ({
    ENDPOINT: '按消息中的本端地址（Profile IP:端口）推断',
    CALL_ID: '同一 Call-ID 的其他消息已推断出 Profile',
    ONLY_TRACED: '该节点只有这一个 Profile 在追踪'
  } as Record<string, string>)[source ?? ''] ?? ''
}

async function copy(text: string) {
  if (await copyText(text)) ElMessage.success('已复制')
}
</script>

<style scoped>
.raw-wrap { padding: 0 16px; }
.raw-head { margin-bottom: 6px; }
.raw {
  margin: 0;
  max-height: 420px;
  overflow: auto;
  background: #1e1e1e;
  color: #d4d4d4;
  border-radius: 6px;
  padding: 8px 12px;
  font-family: Consolas, Menlo, monospace;
  font-size: 12px;
  line-height: 1.5;
  white-space: pre-wrap;
  word-break: break-all;
}
.st-ok { color: #67c23a; }
.st-err { color: #f56c6c; }
.st-prov { color: #909399; }
</style>
