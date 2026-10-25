<template>
  <div class="page">
    <el-card shadow="never">
      <div class="toolbar">
        <el-select v-model="nodeId" placeholder="选择节点" filterable style="width: 220px" @change="load(false)">
          <el-option v-for="n in scope.scopedNodes" :key="n.node.id" :label="n.node.name" :value="n.node.id" />
        </el-select>
        <el-input v-model="keyword" placeholder="模块名 / 接口" clearable style="width: 200px" prefix-icon="Search" />
        <el-select v-model="type" placeholder="接口类型" clearable style="width: 150px">
          <el-option v-for="t in types" :key="t" :label="t" :value="t" />
        </el-select>
        <div class="spacer" />
        <span class="muted" v-if="data">{{ data.modules.length }} 个模块 · {{ data.cached ? '缓存' : '实时' }} · {{ fmtTime(data.fetchedAt) }}</span>
        <el-button v-perm="'module:load'" icon="Plus" @click="openLoad" :disabled="!nodeId">加载模块</el-button>
        <el-button icon="Refresh" @click="load(true)" :loading="loading" :disabled="!nodeId">刷新</el-button>
      </div>
      <div class="muted" style="margin-top: 6px">
        加载为一般状态变更（module:load）；卸载 / 重载会影响正在使用该模块的业务，属于高风险操作（另需 command:dangerous）。
        受保护模块（{{ (data?.protectedModules ?? []).join('、') || '无' }}，以及始终受保护的 mod_event_socket、mod_commands）禁止卸载或重载。
      </div>
    </el-card>
    <el-card shadow="never">
      <el-empty v-if="!nodeId" description="请选择节点" />
      <el-table v-else :data="rows" v-loading="loading" size="small" max-height="calc(100vh - 260px)">
        <el-table-column type="expand">
          <template #default="{ row }">
            <div style="padding: 0 24px">
              <el-tag v-for="i in row.interfaces" :key="i" size="small" type="info" style="margin: 2px">{{ i }}</el-tag>
            </div>
          </template>
        </el-table-column>
        <el-table-column label="模块" width="220">
          <template #default="{ row }">
            {{ row.name }}
            <el-tag v-if="isProtected(row.name)" size="small" type="warning" disable-transitions>受保护</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="接口类型" min-width="240">
          <template #default="{ row }">
            <el-tag v-for="t in row.types" :key="t" size="small" style="margin: 2px">{{ t }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column prop="interfaceCount" label="接口数" width="90" align="center" />
        <el-table-column label="状态" width="90"><template #default><el-tag size="small" type="success">已加载</el-tag></template></el-table-column>
        <el-table-column prop="filename" label="文件" min-width="260" show-overflow-tooltip />
        <el-table-column v-if="auth.has(['module:load', 'module:unload'])" label="操作" width="130" fixed="right">
          <template #default="{ row }">
            <template v-if="!isProtected(row.name)">
              <el-button v-if="auth.has('module:load') && auth.has('module:unload')" link type="warning" size="small" @click="act(row.name, 'reload')">重载</el-button>
              <el-button v-if="auth.has('module:unload')" link type="danger" size="small" @click="act(row.name, 'unload')">卸载</el-button>
            </template>
          </template>
        </el-table-column>
      </el-table>
    </el-card>

    <el-dialog v-model="loadVisible" title="加载模块" width="420px">
      <el-input v-model="loadName" placeholder="模块名，例如 mod_xml_curl" />
      <div class="muted" style="margin-top: 6px">模块文件须已存在于 FreeSWITCH 主机的模块目录；平台不提供文件上传。</div>
      <template #footer>
        <el-button @click="loadVisible = false">取消</el-button>
        <el-button type="primary" :disabled="!loadName.trim()" @click="loadModule">加载</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue'
import { api } from '@/api/http'
import { useAuthStore } from '@/stores/auth'
import { useScopeStore } from '@/stores/scope'
import { fmtTime } from '@/utils/format'
import { runOp, type OpResult } from '@/utils/ops'

interface ModuleInfo { name: string; filename: string; types: string[]; interfaceCount: number; interfaces: string[] }
interface ModuleList { modules: ModuleInfo[]; fetchedAt: string; cached: boolean; protectedModules: string[] }
interface ModuleOpResult extends OpResult { modules: ModuleList | null }

const ALWAYS_PROTECTED = ['mod_event_socket', 'mod_commands']
const scope = useScopeStore()
const auth = useAuthStore()
const nodeId = ref<number | null>(scope.nodeId)
const data = ref<ModuleList | null>(null)
const loadVisible = ref(false)
const loadName = ref('')

function isProtected(name: string) {
  return ALWAYS_PROTECTED.includes(name) || (data.value?.protectedModules ?? []).includes(name)
}

async function act(module: string, action: 'load' | 'unload' | 'reload') {
  const r = await runOp<ModuleOpResult>(`/modules/${nodeId.value}/${encodeURIComponent(module)}/${action}`)
  if (r) {
    if (r.modules) data.value = r.modules
    else load(true)
  }
  return r
}

function openLoad() {
  loadName.value = ''
  loadVisible.value = true
}

async function loadModule() {
  if (await act(loadName.value.trim(), 'load')) loadVisible.value = false
}
const loading = ref(false)
const keyword = ref('')
const type = ref('')
const types = computed(() => [...new Set((data.value?.modules ?? []).flatMap(m => m.types))].sort())
const rows = computed(() => {
  const kw = keyword.value.trim().toLowerCase()
  return (data.value?.modules ?? []).filter(m =>
    (!type.value || m.types.includes(type.value)) &&
    (!kw || m.name.toLowerCase().includes(kw) || m.interfaces.some(i => i.toLowerCase().includes(kw))))
})

async function load(refresh: boolean) {
  if (!nodeId.value) return
  loading.value = true
  try {
    data.value = await api.get(`/modules/${nodeId.value}`, { refresh })
  } catch {
    data.value = null
  } finally {
    loading.value = false
  }
}

watch(() => scope.nodeId, v => {
  if (v) {
    nodeId.value = v
    load(false)
  }
})

onMounted(async () => {
  await scope.refresh()
  if (!nodeId.value) nodeId.value = scope.scopedNodes.find(n => n.runtime.online)?.node.id ?? scope.scopedNodes[0]?.node.id ?? null
  load(false)
})
</script>
