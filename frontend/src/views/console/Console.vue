<template>
  <el-row :gutter="12">
    <el-col :xs="24" :lg="16">
      <div class="page">
        <el-card shadow="never">
          <div class="toolbar">
            <el-select v-model="nodeId" placeholder="目标节点" filterable style="width: 200px">
              <el-option v-for="n in scope.scopedNodes" :key="n.node.id" :label="n.node.name" :value="n.node.id" :disabled="!n.runtime.online">
                <span>{{ n.node.name }}</span>
                <span class="muted" style="float: right">{{ n.runtime.online ? '' : '离线' }}</span>
              </el-option>
            </el-select>
            <el-radio-group v-model="mode">
              <el-radio-button value="API">api</el-radio-button>
              <el-radio-button value="BGAPI">bgapi</el-radio-button>
            </el-radio-group>
            <RiskTag v-if="risk" :level="risk.level" />
            <span v-if="risk" class="muted">{{ risk.reason }}</span>
          </div>
          <el-input v-model="command" class="cmd mono" placeholder="输入 FreeSWITCH API 命令，例如 status、show channels count、sofia status（Enter 执行，↑↓ 历史）"
                    @keydown="onKey" @input="classifyLater" style="margin-top: 10px" size="large">
            <template #prepend>{{ mode === 'API' ? 'api' : 'bgapi' }}</template>
            <template #append>
              <el-button type="primary" :loading="running" @click="execute" :disabled="!nodeId || !command.trim()">执行</el-button>
            </template>
          </el-input>
          <div class="muted" style="margin-top: 6px">
            命令按风险分级：只读查询直接执行；状态变更与高风险命令需要二次确认，高风险命令还需单独授权；
            可执行 Shell / 脚本或嵌套调用 API 的命令禁止执行。所有执行均记录命令历史与审计。
          </div>
        </el-card>

        <el-card shadow="never" v-for="r in results" :key="r.key">
          <div class="toolbar result-head">
            <el-tag size="small" :type="r.status === 'SUCCESS' ? 'success' : r.status === 'SUBMITTED' || r.status === 'RUNNING' ? 'primary' : 'danger'">{{ statusLabel[r.status] ?? r.status }}</el-tag>
            <b>{{ r.nodeName }}</b>
            <span class="mono">{{ r.mode === 'BGAPI' ? 'bgapi ' : '' }}{{ r.command }}</span>
            <RiskTag v-if="r.riskLevel" :level="r.riskLevel" />
            <div class="spacer" />
            <span class="muted">{{ r.durationMs }}ms · {{ fmtTime(r.executedAt) }}</span>
            <el-button link size="small" @click="copy(r.output)">复制</el-button>
            <el-button link size="small" @click="results.splice(results.indexOf(r), 1)">关闭</el-button>
          </div>
          <div v-if="r.jobUuid" class="muted job">
            Job-UUID: <span class="mono">{{ r.jobUuid }}</span>
            <span v-if="r.status === 'SUBMITTED'">（已提交，等待 BACKGROUND_JOB 结果…）</span>
            <span v-if="r.status === 'TIMEOUT'">（本地等待超时，FreeSWITCH 端可能仍在执行）</span>
          </div>
          <el-alert v-if="r.truncated" type="warning" :closable="false" title="结果超过最大长度，已截断显示" style="margin-bottom: 6px" />
          <pre class="pre">{{ r.output || '(空)' }}</pre>
        </el-card>
      </div>
    </el-col>

    <el-col :xs="24" :lg="8">
      <el-card shadow="never">
        <template #header>
          <div class="toolbar">
            <span class="card-title">常用命令</span>
            <div class="spacer" />
            <el-link v-if="auth.has('command:template')" type="primary" @click="router.push('/console/templates')">管理模板</el-link>
          </div>
        </template>
        <el-input v-model="catalogFilter" placeholder="搜索" size="small" clearable prefix-icon="Search" style="margin-bottom: 8px" />
        <el-collapse v-model="openCategories">
          <el-collapse-item v-for="(items, cat) in grouped" :key="cat" :name="cat" :title="String(cat)">
            <div v-for="e in items" :key="e.id" class="catalog-item" @click="pick(e)">
              <div class="toolbar">
                <b>{{ e.name }}</b>
                <RiskTag :level="e.risk" />
              </div>
              <div class="mono">{{ e.template }}</div>
              <div class="muted">{{ e.description }}{{ e.condition ? ' · ' + e.condition : '' }}</div>
            </div>
          </el-collapse-item>
        </el-collapse>
      </el-card>
    </el-col>
  </el-row>

  <el-dialog v-model="templateVisible" :title="picked?.name" width="480px">
    <div class="mono" style="margin-bottom: 12px">{{ picked?.template }}</div>
    <el-form label-width="100px">
      <el-form-item v-for="p in picked?.params ?? []" :key="p.name" :label="p.label" :required="p.required">
        <el-input v-model="params[p.name]" :placeholder="p.description" />
        <div class="muted">类型：{{ p.type }}</div>
      </el-form-item>
    </el-form>
    <template #footer>
      <el-button @click="templateVisible = false">取消</el-button>
      <el-button type="primary" @click="runTemplate" :disabled="!nodeId">执行</el-button>
    </template>
  </el-dialog>
</template>

<script setup lang="ts">
import { computed, onMounted, onUnmounted, reactive, ref } from 'vue'
import { ElMessage } from 'element-plus'
import { useRouter } from 'vue-router'
import { api } from '@/api/http'
import { useAuthStore } from '@/stores/auth'
import { useScopeStore } from '@/stores/scope'
import { copyText, fmtTime } from '@/utils/format'
import RiskTag from '@/components/RiskTag.vue'

interface CatalogEntry {
  id: string; category: string; name: string; template: string; description: string
  params: Array<{ name: string; label: string; type: string; required: boolean; description: string }>
  risk: string; example: string; condition: string; bgapiSuggested: boolean
  /** 可管理模板的 id（内置命令库为空） */
  managedId?: number
}
interface ManagedTemplate {
  id: number; name: string; category: string; description: string | null; template: string
  params: CatalogEntry['params']; example: string | null; bgapiSuggested: boolean; risk: string
}
interface ExecResult {
  historyId: number | null; nodeId: number; nodeName: string; command: string; mode: string; riskLevel: string
  status: string; ok: boolean; output: string; truncated: boolean; durationMs: number; jobUuid: string | null; executedAt: string
}
interface Job { jobUuid: string; status: string; output: string | null; finishedAt: string | null }

const scope = useScopeStore()
const auth = useAuthStore()
const router = useRouter()
const nodeId = ref<number | null>(scope.nodeId)
const mode = ref<'API' | 'BGAPI'>('API')
const command = ref('')
const running = ref(false)
const risk = ref<{ level: string; reason: string } | null>(null)
const results = ref<Array<ExecResult & { key: number }>>([])
const catalog = ref<CatalogEntry[]>([])
const catalogFilter = ref('')
const openCategories = ref<string[]>(['基础', '通话'])
const templateVisible = ref(false)
const picked = ref<CatalogEntry | null>(null)
const params = reactive<Record<string, string>>({})
const history: string[] = []
let historyPos = -1
let seq = 0
let classifyTimer: number | undefined
const pollers = new Set<number>()
const statusLabel: Record<string, string> = { SUCCESS: '成功', FAILED: '失败', SUBMITTED: '已提交', TIMEOUT: '超时', ERROR: '错误' }

const grouped = computed(() => {
  const kw = catalogFilter.value.trim().toLowerCase()
  const out: Record<string, CatalogEntry[]> = {}
  for (const e of catalog.value) {
    if (kw && !(e.name + e.template + e.description).toLowerCase().includes(kw)) continue
    ;(out[e.category] ??= []).push(e)
  }
  return out
})

function classifyLater() {
  window.clearTimeout(classifyTimer)
  classifyTimer = window.setTimeout(async () => {
    const c = command.value.trim()
    risk.value = c ? await api.post<{ level: string; reason: string }>('/console/classify', { command: c.replace(/^(bg)?api\s+/i, '') }, true).catch(() => null) : null
  }, 300)
}

function onKey(e: Event | KeyboardEvent) {
  const ev = e as KeyboardEvent
  if (ev.key === 'Enter' && (ev.ctrlKey || ev.metaKey || !ev.shiftKey)) {
    ev.preventDefault()
    execute()
  } else if (ev.key === 'ArrowUp' && history.length) {
    historyPos = Math.min(history.length - 1, historyPos + 1)
    command.value = history[historyPos]
    classifyLater()
  } else if (ev.key === 'ArrowDown' && history.length) {
    historyPos = Math.max(-1, historyPos - 1)
    command.value = historyPos >= 0 ? history[historyPos] : ''
    classifyLater()
  }
}

function push(r: ExecResult) {
  const item = { ...r, key: ++seq }
  results.value.unshift(item)
  if (results.value.length > 20) results.value.pop()
  if (r.jobUuid && r.status === 'SUBMITTED') poll(item)
}

function poll(item: ExecResult & { key: number }) {
  const started = Date.now()
  const id = window.setInterval(async () => {
    try {
      const job = await api.get<Job>(`/console/jobs/${item.jobUuid}`, undefined, true)
      if (job.status !== 'SUBMITTED') {
        const target = results.value.find(r => r.key === item.key)
        if (target) {
          target.status = job.status
          target.output = `${target.output}\n----- BACKGROUND_JOB 结果 -----\n${job.output ?? ''}`
        }
        window.clearInterval(id)
        pollers.delete(id)
      }
    } catch {
      if (Date.now() - started > 10 * 60_000) {
        window.clearInterval(id)
        pollers.delete(id)
      }
    }
  }, 1500)
  pollers.add(id)
}

async function execute() {
  const c = command.value.trim()
  if (!nodeId.value || !c || running.value) return
  running.value = true
  try {
    const r = await api.post<ExecResult>('/console/execute', { nodeId: nodeId.value, command: c, mode: mode.value })
    push(r)
    if (history[0] !== c) history.unshift(c)
    historyPos = -1
  } catch {
    /* 错误已提示或已取消 */
  } finally {
    running.value = false
  }
}

function pick(e: CatalogEntry) {
  picked.value = e
  if (!e.params.length) {
    command.value = e.template
    classifyLater()
    if (e.bgapiSuggested) mode.value = 'BGAPI'
    return
  }
  Object.keys(params).forEach(k => delete params[k])
  templateVisible.value = true
}

async function runTemplate() {
  if (!picked.value || !nodeId.value) return
  try {
    const r = picked.value.managedId
      ? await api.post<ExecResult>(`/console/templates/${picked.value.managedId}/execute`, { nodeId: nodeId.value, params, mode: mode.value })
      : await api.post<ExecResult>('/console/template', { nodeId: nodeId.value, templateId: picked.value.id, params, mode: mode.value })
    templateVisible.value = false
    push(r)
  } catch {
    /* 错误已提示 */
  }
}

async function copy(text: string) {
  if (await copyText(text)) ElMessage.success('已复制')
}

onMounted(async () => {
  const [builtin, managed] = await Promise.all([
    api.get<CatalogEntry[]>('/console/catalog'),
    api.get<ManagedTemplate[]>('/console/templates', undefined, true).catch(() => [] as ManagedTemplate[])
  ])
  // 可管理模板与内置命令库并列展示；执行时服务端按实际渲染出的命令重新分级授权
  catalog.value = [...builtin, ...managed.map(t => ({
    id: `t-${t.id}`, managedId: t.id, category: `模板 · ${t.category}`, name: t.name, template: t.template,
    description: t.description ?? '', params: t.params, risk: t.risk, example: t.example ?? '', condition: '',
    bgapiSuggested: t.bgapiSuggested
  }))]
  await scope.refresh()
  if (!nodeId.value) nodeId.value = scope.scopedNodes.find(n => n.runtime.online)?.node.id ?? scope.scopedNodes[0]?.node.id ?? null
})
onUnmounted(() => pollers.forEach(id => window.clearInterval(id)))
</script>

<style scoped>
.cmd :deep(input) { font-family: Consolas, Menlo, monospace; }
.result-head { margin-bottom: 8px; }
.job { margin-bottom: 6px; }
.catalog-item { padding: 6px 8px; border-radius: 6px; cursor: pointer; }
.catalog-item:hover { background: #f5f7fa; }
.catalog-item .mono { color: #409eff; }
</style>
