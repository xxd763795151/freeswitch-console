<template>
  <div class="sip-detail" :class="{ fill }">
    <template v-if="metadata">
      <strong class="detail-title mono">{{ sipSummary(message) }}</strong>
      <dl class="metadata">
        <dt>Call-ID</dt><dd class="mono">{{ message.callId ?? '-' }}</dd>
        <dt>接收时间</dt><dd class="mono">{{ fmtTime(message.receivedAt).split(' ')[0] }} {{ sipClock(message.receivedAt) }}</dd>
        <dt>CSeq</dt><dd class="mono">{{ message.cseq ?? '-' }}</dd>
        <dt>Profile</dt>
        <dd :title="sipProfileSourceLabel(message.profileSource)">{{ message.profile ? `${message.profile}（推断）` : '未知' }}</dd>
      </dl>
    </template>
    <div class="toolbar raw-head">
      <span class="mono muted raw-meta">{{ message.send ? 'send' : 'recv' }} {{ message.bytes }} bytes {{ message.send ? 'to' : 'from' }}
        {{ message.transport }}/{{ sipPeerAddress(message) }} at {{ message.logTime }}</span>
      <div class="spacer" />
      <el-button link size="small" icon="DocumentCopy" @click="copy">复制</el-button>
    </div>
    <el-alert v-if="message.incomplete" type="warning" :closable="false" title="消息不完整（输出交错、日志被丢弃或连接中断）" />
    <el-alert v-if="message.truncated" type="info" :closable="false" title="消息超过保留长度，已截断" />
    <pre class="raw" tabindex="0" aria-label="SIP 报文正文">{{ message.text }}</pre>
  </div>
</template>

<script setup lang="ts">
import { ElMessage } from 'element-plus'
import type { SipMessage } from '@/api/types'
import { copyText, fmtTime, sipSummary } from '@/utils/format'
import { sipClock, sipPeerAddress, sipProfileSourceLabel } from '@/utils/sipTrace'

const props = defineProps<{ message: SipMessage; metadata?: boolean; fill?: boolean }>()

async function copy() {
  if (await copyText(props.message.text)) ElMessage.success('已复制')
}
</script>

<style scoped>
.sip-detail { min-width: 0; }
.detail-title { display: block; overflow-wrap: anywhere; margin-bottom: 10px; }
.metadata { display: grid; grid-template-columns: 64px minmax(0, 1fr); gap: 6px 10px; margin: 0 0 12px; font-size: 12px; }
.metadata dt { color: var(--el-text-color-secondary); }
.metadata dd { margin: 0; overflow-wrap: anywhere; }
.raw-head { margin-bottom: 6px; align-items: flex-start; }
.raw-meta { flex: 1; min-width: 0; overflow-wrap: anywhere; font-size: 12px; }
.el-alert { margin-bottom: 6px; flex-shrink: 0; }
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
.fill { height: 100%; display: flex; flex-direction: column; }
.fill .raw { flex: 1; min-height: 120px; max-height: none; }
</style>
