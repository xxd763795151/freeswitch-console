<template>
  <div class="trace-notices">
    <el-alert v-if="!session.live" type="info" :closable="false"
              title="该会话的消息已从平台内存中释放（会话结束后只保留一段时间），只保留会话记录" />
    <el-alert v-if="session.incomplete || evicted" type="warning" :closable="false"
              :title="`捕获结果不完整${evicted ? '：超过缓冲上限，早期消息已被淘汰' : ''}`" :description="session.notes.join('；')" />
    <el-alert v-else-if="session.notes.length" type="info" :closable="false" :title="session.notes.join('；')" />
    <el-alert v-if="limited" type="warning" :closable="false"
              :title="`页面最多显示最近 ${maxMessages} 条已加载消息，早期消息可能不在当前结果中；导出仅包含当前显示结果。`" />
    <p v-if="loadingMore" class="muted">正在加载后续消息，当前展示已加载的结果…</p>
  </div>
</template>

<script setup lang="ts">
import type { SipTraceSession } from '@/api/types'

defineProps<{ session: SipTraceSession; evicted: boolean; limited: boolean; maxMessages: number; loadingMore: boolean }>()
</script>

<style scoped>
.trace-notices .el-alert { margin-bottom: 8px; }
.trace-notices p { margin: 0 0 8px; font-size: 12px; }
</style>
