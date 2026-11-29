<template>
  <div class="sip-flow" :class="{ fullscreen }">
    <div class="toolbar flow-context">
      <span class="mono flow-call-id" :title="callId">Call-ID: {{ callId || '未选择' }}</span>
      <span class="muted">{{ orderedMessages.length }} 条消息 · 按捕获顺序</span>
    </div>
    <el-alert v-if="keyword" type="info" :closable="false" class="keyword-notice"
              :title="`仅展示匹配消息：${keyword}；当前时序图可能缺少其他请求或响应。`" />
    <el-empty v-if="!callId" description="请输入 Call-ID，或从“按 Call-ID”列表选择后查看时序图" :image-size="60" />
    <el-empty v-else-if="!orderedMessages.length" :description="emptyText" :image-size="60" />
    <div v-else class="flow-panels">
      <div ref="viewport" class="flow-viewport" tabindex="0" aria-label="SIP 信令时序图"
           @scroll="onScroll" @keydown.up.prevent="step(-1)" @keydown.down.prevent="step(1)">
        <div class="flow-canvas" :style="{ width: `${canvasWidth}px` }">
          <div class="participants" :style="{ height: `${HEADER_HEIGHT}px` }">
            <div class="time-heading" :style="{ width: `${TIME_WIDTH}px` }">平台接收时间<br><span class="muted">按 ↑ ↓ 选择消息</span></div>
            <div class="participant" :style="{ width: `${LANE_WIDTH}px` }">
              <strong :title="nodeName">{{ nodeName }}</strong>
              <span class="muted">FreeSWITCH · 本端地址未知</span>
            </div>
            <div v-for="peer in peers" :key="peer.key" class="participant" :style="{ width: `${LANE_WIDTH}px` }">
              <strong class="mono" :title="peer.address">{{ peer.address }}</strong>
              <span class="muted">{{ peer.transport }}</span>
            </div>
          </div>
          <div class="message-rows" :style="{ height: `${orderedMessages.length * ROW_HEIGHT}px` }">
            <div class="lifelines" :style="{ left: `${TIME_WIDTH}px` }" />
            <button v-for="row in visibleRows" :key="row.message.seq" type="button" class="message-row"
                    :class="[tone(row.message), { selected: row.message.seq === selectedSeq }]"
                    :style="{ top: `${row.index * ROW_HEIGHT}px`, height: `${ROW_HEIGHT}px` }"
                    :aria-pressed="row.message.seq === selectedSeq"
                    :aria-label="`消息 ${row.message.seq} ${row.message.send ? '发出' : '收到'} ${sipSummary(row.message)}`"
                    :title="`${sipSummary(row.message)} · CSeq: ${row.message.cseq ?? '-'} · FreeSWITCH 时间 ${row.message.logTime}`"
                    @click="emit('update:selectedSeq', row.message.seq)">
              <span class="message-time mono">{{ sipClock(row.message.receivedAt) }}<small class="muted">#{{ row.message.seq }}</small></span>
              <svg class="message-arrow" :width="canvasWidth" :height="ROW_HEIGHT" aria-hidden="true">
                <line :x1="row.from" y1="40" :x2="row.to" y2="40" />
                <polyline :points="`${row.to + (row.message.send ? -8 : 8)},35 ${row.to},40 ${row.to + (row.message.send ? -8 : 8)},45`" />
              </svg>
              <span class="message-label mono" :style="{ left: `${Math.min(row.from, row.to) + 10}px`, width: `${Math.abs(row.to - row.from) - 20}px` }">
                <span class="summary">{{ sipSummary(row.message) }}</span>
                <small>CSeq: {{ row.message.cseq ?? '-' }}<span v-if="row.message.incomplete"> · 不完整</span><span v-if="row.message.truncated"> · 已截断</span></small>
              </span>
            </button>
          </div>
        </div>
      </div>
      <div class="flow-detail">
        <SipMessageDetail v-if="selectedMessage" :message="selectedMessage" metadata fill />
        <el-empty v-else description="点击左侧消息查看报文；已淘汰的消息需重新选择" :image-size="50" />
      </div>
    </div>
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref, watch } from 'vue'
import type { SipMessage } from '@/api/types'
import { sipSummary } from '@/utils/format'
import { sipClock, sipPeerKey, type SipFlowPeer } from '@/utils/sipTrace'
import SipMessageDetail from './SipMessageDetail.vue'

const props = defineProps<{
  messages: SipMessage[]
  peers: SipFlowPeer[]
  callId: string
  keyword: string
  nodeName: string
  selectedSeq: number | null
  emptyText: string
  fullscreen?: boolean
}>()
const emit = defineEmits<{ 'update:selectedSeq': [number | null] }>()

const TIME_WIDTH = 124
const LANE_WIDTH = 200
const HEADER_HEIGHT = 80
const ROW_HEIGHT = 68
const viewport = ref<HTMLDivElement>()
const scrollTop = ref(0)
const viewportHeight = ref(500)
let observer: ResizeObserver | undefined

const orderedMessages = computed(() => props.messages.filter(message => message.callId === props.callId).sort((a, b) => a.seq - b.seq))
const canvasWidth = computed(() => TIME_WIDTH + (props.peers.length + 1) * LANE_WIDTH)
const peerLanes = computed(() => new Map(props.peers.map((peer, index) => [peer.key, index + 1])))
const selectedMessage = computed(() => orderedMessages.value.find(message => message.seq === props.selectedSeq))
const visibleRows = computed(() => {
  const start = Math.max(0, Math.floor((scrollTop.value - HEADER_HEIGHT) / ROW_HEIGHT) - 4)
  const count = Math.ceil(viewportHeight.value / ROW_HEIGHT) + 10
  return orderedMessages.value.slice(start, start + count).map((message, offset) => {
    const local = TIME_WIDTH + LANE_WIDTH / 2
    const remote = local + (peerLanes.value.get(sipPeerKey(message)) ?? 1) * LANE_WIDTH
    return { message, index: start + offset, from: message.send ? local : remote, to: message.send ? remote : local }
  })
})

function tone(message: SipMessage) {
  if (message.statusCode == null) return message.request ? 'request' : 'unknown'
  if (message.statusCode >= 400) return 'error'
  if (message.statusCode >= 300) return 'redirect'
  return message.statusCode >= 200 ? 'success' : 'provisional'
}

function onScroll() {
  scrollTop.value = viewport.value?.scrollTop ?? 0
}

function step(delta: number) {
  const messages = orderedMessages.value
  const index = messages.findIndex(message => message.seq === props.selectedSeq)
  const next = index < 0 ? 0 : Math.max(0, Math.min(messages.length - 1, index + delta))
  const message = messages[next]
  if (!message) return
  emit('update:selectedSeq', message.seq)
  const element = viewport.value
  if (!element) return
  const top = next * ROW_HEIGHT
  if (top < element.scrollTop) element.scrollTop = top
  else if (HEADER_HEIGHT + top + ROW_HEIGHT > element.scrollTop + element.clientHeight) {
    element.scrollTop = HEADER_HEIGHT + top + ROW_HEIGHT - element.clientHeight
  }
}

onMounted(() => {
  // The viewport may appear later, when the first matching message arrives.
  observer = new ResizeObserver(entries => {
    const entry = entries[0]
    if (entry) viewportHeight.value = entry.contentRect.height
  })
  if (viewport.value) {
    viewportHeight.value = viewport.value.clientHeight
    observer.observe(viewport.value)
  }
})

// Observe the actual element rather than the initial empty-state container.
watch(viewport, (element, previous) => {
  if (previous) observer?.unobserve(previous)
  scrollTop.value = element?.scrollTop ?? 0
  if (element) {
    viewportHeight.value = element.clientHeight
    observer?.observe(element)
  }
}, { flush: 'post' })

onUnmounted(() => observer?.disconnect())
</script>

<style scoped>
.sip-flow { min-width: 0; container-type: inline-size; }
.flow-context { margin-bottom: 8px; font-size: 12px; }
.flow-call-id { overflow-wrap: anywhere; }
.keyword-notice { margin-bottom: 8px; }
.flow-panels { display: grid; grid-template-columns: minmax(0, 3fr) minmax(0, 2fr); height: clamp(380px, calc(100vh - 440px), 680px); border: 1px solid var(--el-border-color); border-radius: 6px; overflow: hidden; }
.flow-viewport { min-width: 0; min-height: 0; overflow: auto; background: var(--el-bg-color); overflow-anchor: none; }
.flow-canvas { position: relative; min-height: 100%; }
.participants { display: flex; position: sticky; top: 0; z-index: 2; background: var(--el-fill-color-light); border-bottom: 1px solid var(--el-border-color); box-sizing: border-box; }
.time-heading { flex-shrink: 0; padding: 18px 10px; box-sizing: border-box; line-height: 1.8; font-size: 12px; }
.participant { display: flex; flex: 0 0 auto; flex-direction: column; justify-content: center; text-align: center; gap: 6px; padding: 6px 10px; box-sizing: border-box; font-size: 12px; }
.participant strong { overflow-wrap: anywhere; display: -webkit-box; -webkit-line-clamp: 2; -webkit-box-orient: vertical; overflow: hidden; }
.participant > span { font-size: 11px; }
.message-rows { position: relative; }
.lifelines { position: absolute; top: 0; right: 0; bottom: 0; background: repeating-linear-gradient(to right, transparent 0, transparent 99px, var(--el-border-color) 99px, var(--el-border-color) 100px, transparent 100px, transparent 200px); pointer-events: none; }
.message-row { position: absolute; left: 0; width: 100%; border: 0; border-bottom: 1px solid var(--el-border-color-extra-light); padding: 0; background: transparent; text-align: left; cursor: pointer; font: inherit; }
.message-row:hover { background: var(--el-fill-color-light); }
.message-row.selected { background: var(--el-color-primary-light-9); box-shadow: inset 3px 0 var(--el-color-primary); }
.message-row:focus-visible { outline: 2px solid var(--el-color-primary); outline-offset: -2px; }
.message-time { position: absolute; top: 15px; left: 10px; color: var(--el-text-color-regular); font-size: 12px; }
.message-time small { display: block; margin-top: 5px; font-size: 10px; }
.message-arrow { position: absolute; top: 0; left: 0; pointer-events: none; overflow: visible; }
.message-arrow line, .message-arrow polyline { fill: none; stroke: currentColor; stroke-width: 1.6; }
.message-label { position: absolute; top: 6px; display: flex; flex-direction: column; gap: 18px; font-size: 12px; line-height: 16px; }
.message-label .summary, .message-label small { white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
.message-label small { font-size: 10px; }
.request { color: var(--el-color-primary); }
.provisional, .unknown { color: var(--el-text-color-secondary); }
.success { color: var(--el-color-success-dark-2); }
.redirect { color: var(--el-color-warning-dark-2); }
.error { color: var(--el-color-danger); }
.flow-detail { min-width: 0; min-height: 0; overflow: auto; border-left: 1px solid var(--el-border-color); padding: 12px; }
.fullscreen { height: 100%; display: flex; flex-direction: column; }
.fullscreen .flow-context, .fullscreen .keyword-notice { flex-shrink: 0; }
.fullscreen .flow-panels { flex: 1; min-height: 0; height: auto; }
@container (max-width: 680px) {
  .flow-panels { grid-template-columns: minmax(0, 1fr); grid-template-rows: 340px 400px; height: auto; }
  .flow-detail { border-left: 0; border-top: 1px solid var(--el-border-color); }
  .fullscreen .flow-panels { flex: none; grid-template-rows: 340px 400px; min-height: 740px; }
}
</style>
