<template>
  <div class="page log-page">
    <el-card shadow="never">
      <div class="toolbar">
        <el-select v-model="nodeId" placeholder="选择节点" filterable style="width: 200px" :disabled="active">
          <el-option v-for="n in scope.scopedNodes" :key="n.node.id" :label="n.node.name" :value="n.node.id" />
        </el-select>
        <el-select v-model="level" style="width: 130px" :disabled="active">
          <el-option v-for="l in levels" :key="l" :label="l" :value="l" />
        </el-select>
        <el-button v-if="!active" type="primary" icon="VideoPlay" :disabled="!nodeId" @click="start">开始查看</el-button>
        <el-button v-else type="danger" icon="VideoPause" @click="stop()">停止查看</el-button>
        <el-divider direction="vertical" />
        <el-select v-model="filterLevel" style="width: 120px" placeholder="显示级别">
          <el-option v-for="l in levels" :key="l" :label="'≤ ' + l" :value="l" />
        </el-select>
        <el-input v-model="keyword" placeholder="关键字过滤" clearable style="width: 200px" prefix-icon="Search" />
        <el-checkbox v-model="autoScroll">自动滚动</el-checkbox>
        <el-checkbox v-model="paused">暂停显示</el-checkbox>
        <div class="spacer" />
        <el-button @click="clear">清空</el-button>
        <el-button @click="exportLog" :disabled="!lines.length">导出</el-button>
      </div>
      <div class="status muted">
        <template v-if="active">
          <el-tag size="small" :type="connected ? 'success' : 'warning'">{{ connected ? '已连接' : '连接中' }}</el-tag>
          已接收 {{ lines.length }} 行（最多保留 {{ MAX_LINES }} 行）
          <span v-if="dropped" class="warn">· 因速率限制或积压丢弃 {{ dropped }} 行，日志可能不完整</span>
          <span v-if="autoStopAt"> · 将于 {{ fmtTime(autoStopAt) }} 自动停止</span>
        </template>
        <template v-else>
          日志仅在查看时采集，不持久化；多个用户查看同一节点时共享同一条订阅。离开页面或断开连接会自动释放。
        </template>
        <span v-if="stoppedReason" class="warn"> · {{ stoppedReason }}</span>
      </div>
      <el-alert v-if="active && coreLevel && coreLevel.num < levelNum[level]" type="warning" :closable="false" show-icon
                style="margin-top: 8px"
                :title="`该节点 FreeSWITCH 核心日志级别为 ${coreLevel.name}（fsctl loglevel），低于该级别的日志不会产生，因此可能看不到 ${level} 级别日志`"
                description="如需查看，可由管理员评估后在 fs_cli 中调整（例如 fsctl loglevel info），该设置对整个 FreeSWITCH 进程生效。" />
    </el-card>
    <div ref="box" class="log-box" @scroll="onScroll">
      <div v-for="l in visible" :key="l.seq" class="line" :class="'lv-' + l.level">
        <span class="t">{{ fmtClock(l.time) }}</span>
        <span class="lv">[{{ l.level }}]</span>
        <span class="src" v-if="l.file">{{ l.file }}:{{ l.line }}</span>
        <span class="txt">{{ l.text }}</span>
      </div>
      <div v-if="!visible.length" class="empty">{{ active ? '等待日志…' : '选择节点和日志级别后点击「开始查看」' }}</div>
    </div>
  </div>
</template>

<script setup lang="ts">
import { computed, nextTick, onMounted, onUnmounted, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import { useScopeStore } from '@/stores/scope'
import { socket } from '@/utils/ws'
import { download, fmtTime } from '@/utils/format'

interface LogEntry { seq: number; time: string; level: string; levelNum: number; file: string; function: string; line: number; uuid: string; text: string }

const MAX_LINES = 5000
const levels = ['CONSOLE', 'ALERT', 'CRIT', 'ERR', 'WARNING', 'NOTICE', 'INFO', 'DEBUG']
const levelNum: Record<string, number> = Object.fromEntries(levels.map((l, i) => [l, i]))
const scope = useScopeStore()
const nodeId = ref<number | null>(scope.nodeId)
const level = ref('INFO')
const filterLevel = ref('DEBUG')
const keyword = ref('')
const autoScroll = ref(true)
const paused = ref(false)
const active = ref(false)
const connected = ref(false)
const dropped = ref(0)
const autoStopAt = ref<string | null>(null)
const stoppedReason = ref('')
const coreLevel = ref<{ name: string; num: number } | null>(null)
const lines = ref<LogEntry[]>([])
const frozen = ref<LogEntry[] | null>(null)
const box = ref<HTMLDivElement>()
const offs: Array<() => void> = []

const visible = computed(() => {
  const src = paused.value ? frozen.value ?? lines.value : lines.value
  const kw = keyword.value.trim().toLowerCase()
  const max = levelNum[filterLevel.value]
  return src.filter(l => l.levelNum <= max && (!kw || l.text.toLowerCase().includes(kw) || (l.uuid ?? '').includes(kw)))
})

function fmtClock(t: string) {
  const d = new Date(t)
  return `${String(d.getHours()).padStart(2, '0')}:${String(d.getMinutes()).padStart(2, '0')}:${String(d.getSeconds()).padStart(2, '0')}.${String(d.getMilliseconds()).padStart(3, '0')}`
}

function append(newLines: LogEntry[]) {
  if (!newLines.length) return
  const merged = lines.value.concat(newLines)
  lines.value = merged.length > MAX_LINES ? merged.slice(merged.length - MAX_LINES) : merged
  if (autoScroll.value && !paused.value) nextTick(() => box.value && (box.value.scrollTop = box.value.scrollHeight))
}

function key() {
  return `log:${nodeId.value}`
}

function start() {
  if (!nodeId.value) return
  stoppedReason.value = ''
  dropped.value = 0
  active.value = true
  socket.connect()
  socket.subscribe(key(), { type: 'subscribe-log', nodeId: nodeId.value, level: level.value })
}

function stop(reason = '') {
  if (nodeId.value) socket.unsubscribe(key(), { type: 'unsubscribe-log', nodeId: nodeId.value })
  active.value = false
  connected.value = false
  autoStopAt.value = null
  if (reason) stoppedReason.value = reason
}

function clear() {
  lines.value = []
  frozen.value = null
}

function exportLog() {
  const text = lines.value.map(l => `${l.time} [${l.level}] ${l.file ?? ''}:${l.line ?? ''} ${l.text}`).join('\n')
  download(`fs-log-${scope.nodeName(nodeId.value)}-${Date.now()}.log`, text)
}

function onScroll() {
  const el = box.value
  if (!el) return
  const atBottom = el.scrollHeight - el.scrollTop - el.clientHeight < 40
  if (!atBottom && autoScroll.value) autoScroll.value = false
}

onMounted(async () => {
  await scope.refresh()
  if (!nodeId.value) nodeId.value = scope.scopedNodes.find(n => n.runtime.online)?.node.id ?? scope.scopedNodes[0]?.node.id ?? null
  offs.push(socket.on('log-subscribed', (m: { nodeId: number; connected: boolean; autoStopAt: string; backlog: LogEntry[]; coreLogLevel?: string; coreLogLevelNum?: number }) => {
    if (m.nodeId !== nodeId.value || !active.value) return
    connected.value = m.connected
    coreLevel.value = m.coreLogLevel !== undefined ? { name: m.coreLogLevel, num: m.coreLogLevelNum ?? -1 } : null
    autoStopAt.value = m.autoStopAt
    const known = new Set(lines.value.map(l => l.seq))
    append(m.backlog.filter(l => !known.has(l.seq)))
  }))
  offs.push(socket.on('log', (m: { nodeId: number; connected: boolean; lines: LogEntry[]; dropped: number }) => {
    if (m.nodeId !== nodeId.value || !active.value) return
    connected.value = m.connected
    dropped.value += m.dropped
    append(m.lines)
  }))
  offs.push(socket.on('log-stopped', (m: { nodeId: number; reason: string }) => {
    if (m.nodeId !== nodeId.value) return
    stop(m.reason)
    ElMessage.info(m.reason)
  }))
  offs.push(socket.on('error', (m: { message: string }) => {
    if (active.value) {
      ElMessage.error(m.message)
      stop(m.message)
    }
  }))
})

onUnmounted(() => {
  if (active.value) stop()
  offs.forEach(f => f())
})

// 暂停时冻结当前视图
watch(paused, v => (frozen.value = v ? [...lines.value] : null))
</script>

<style scoped>
.log-page { height: calc(100vh - 88px); }
.status { margin-top: 8px; }
.warn { color: #e6a23c; }
.log-box {
  flex: 1;
  min-height: 300px;
  background: #1e1e1e;
  color: #d4d4d4;
  border-radius: 8px;
  padding: 8px 12px;
  overflow: auto;
  font-family: Consolas, Menlo, monospace;
  font-size: 12px;
  line-height: 1.55;
}
.line { white-space: pre-wrap; word-break: break-all; }
.t { color: #808080; margin-right: 6px; }
.lv { margin-right: 6px; }
.src { color: #6a9955; margin-right: 6px; }
.lv-ERR .lv, .lv-CRIT .lv, .lv-ALERT .lv { color: #f48771; }
.lv-ERR .txt, .lv-CRIT .txt, .lv-ALERT .txt { color: #f48771; }
.lv-WARNING .lv, .lv-WARNING .txt { color: #dcdcaa; }
.lv-NOTICE .lv { color: #4fc1ff; }
.lv-INFO .lv { color: #4ec9b0; }
.lv-DEBUG .lv, .lv-DEBUG .txt { color: #9d9d9d; }
.empty { color: #808080; padding: 24px; text-align: center; }
</style>
