<template>
  <div class="page">
    <el-card shadow="never">
      <div class="toolbar">
        <el-input v-model="query.keyword" placeholder="名称 / 地址 / 描述" clearable style="width: 220px" prefix-icon="Search" @change="load" />
        <el-select v-model="query.groupId" placeholder="分组" clearable style="width: 160px" @change="load">
          <el-option v-for="g in scope.groups" :key="g.id" :label="g.name" :value="g.id" />
        </el-select>
        <el-select v-model="query.status" placeholder="状态" clearable style="width: 140px" @change="load">
          <el-option label="在线" value="ONLINE_ONLY" />
          <el-option label="离线/异常" value="OFFLINE_ONLY" />
          <el-option label="认证失败" value="AUTH_FAILED" />
          <el-option label="重连中" value="RECONNECTING" />
          <el-option label="已禁用" value="DISABLED" />
        </el-select>
        <el-select v-model="query.tag" placeholder="标签" clearable filterable style="width: 140px" @change="load">
          <el-option v-for="t in allTags" :key="t" :label="t" :value="t" />
        </el-select>
        <div class="spacer" />
        <el-button icon="Refresh" @click="load" :loading="loading">刷新</el-button>
        <el-button v-perm="'node:create'" type="primary" icon="Plus" @click="openForm(null)">新增节点</el-button>
      </div>
    </el-card>

    <el-card shadow="never">
      <el-table :data="rows" v-loading="loading" @sort-change="onSort" size="small">
        <el-table-column prop="name" label="节点名称" min-width="150" sortable="custom">
          <template #default="{ row }">
            <el-link type="primary" @click="router.push('/nodes/' + row.node.id)">{{ row.node.name }}</el-link>
            <div class="muted">{{ row.node.description }}</div>
          </template>
        </el-table-column>
        <el-table-column prop="host" label="地址" min-width="150" sortable="custom">
          <template #default="{ row }"><span class="mono">{{ row.node.host }}:{{ row.node.port }}</span></template>
        </el-table-column>
        <el-table-column label="分组 / 标签" min-width="150">
          <template #default="{ row }">
            <el-tag v-for="g in row.node.groupIds" :key="'g' + g" size="small" style="margin: 2px">{{ groupName(g) }}</el-tag>
            <el-tag v-for="t in row.node.tags" :key="'t' + t" size="small" type="info" style="margin: 2px">{{ t }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column prop="state" label="状态" width="100" sortable="custom">
          <template #default="{ row }"><StateTag :state="row.runtime.connection.state" /></template>
        </el-table-column>
        <el-table-column label="版本" min-width="150" show-overflow-tooltip>
          <template #default="{ row }">{{ row.runtime.status?.version ?? row.runtime.version ?? '-' }}</template>
        </el-table-column>
        <el-table-column prop="uptime" label="运行时长" width="130" sortable="custom">
          <template #default="{ row }">{{ fmtDuration(row.runtime.status?.uptimeSeconds) }}</template>
        </el-table-column>
        <el-table-column prop="channels" label="Channel" width="95" sortable="custom" align="center">
          <template #default="{ row }">{{ row.runtime.channels ?? '-' }}</template>
        </el-table-column>
        <el-table-column prop="calls" label="Call" width="80" sortable="custom" align="center">
          <template #default="{ row }">{{ row.runtime.calls ?? '-' }}</template>
        </el-table-column>
        <el-table-column label="最后连接" width="150">
          <template #default="{ row }"><span class="muted">{{ fmtTime(row.runtime.connection.lastConnectedAt) }}</span></template>
        </el-table-column>
        <el-table-column label="最近异常" min-width="180" show-overflow-tooltip>
          <template #default="{ row }"><span class="muted">{{ row.runtime.connection.lastError ?? '' }}</span></template>
        </el-table-column>
        <el-table-column label="操作" width="210" fixed="right">
          <template #default="{ row }">
            <el-button link type="primary" size="small" @click="router.push('/nodes/' + row.node.id)">详情</el-button>
            <el-button v-perm="'node:update'" link type="primary" size="small" @click="openForm(row.node)">编辑</el-button>
            <el-button v-perm="'node:connect'" link size="small" @click="reconnect(row.node)" :disabled="!row.node.enabled">重连</el-button>
            <el-button v-perm="'node:delete'" link type="danger" size="small" @click="remove(row.node)">删除</el-button>
          </template>
        </el-table-column>
      </el-table>
    </el-card>

    <NodeForm :visible="formVisible" :node="editing" @close="formVisible = false" @saved="onSaved" />
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, onUnmounted, reactive, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import { api } from '@/api/http'
import { useScopeStore } from '@/stores/scope'
import { fmtDuration, fmtTime } from '@/utils/format'
import type { NodeInfo, NodeView } from '@/api/types'
import StateTag from '@/components/StateTag.vue'
import NodeForm from './NodeForm.vue'

const router = useRouter()
const route = useRoute()
const scope = useScopeStore()
const rows = ref<NodeView[]>([])
const loading = ref(false)
const formVisible = ref(false)
const editing = ref<NodeInfo | null>(null)
const query = reactive({
  keyword: '', groupId: (scope.groupId ?? undefined) as number | undefined, status: (route.query.status as string) || '',
  tag: '', sort: 'id', order: 'asc'
})
const allTags = computed(() => [...new Set(scope.nodes.flatMap(n => n.node.tags))].sort())
let timer: number | undefined

function groupName(id: number) {
  return scope.groups.find(g => g.id === id)?.name ?? `#${id}`
}

async function load() {
  loading.value = true
  try {
    rows.value = await api.get<NodeView[]>('/nodes', { ...query })
  } finally {
    loading.value = false
  }
}

function onSort({ prop, order }: { prop: string | null; order: 'ascending' | 'descending' | null }) {
  query.sort = order && prop ? prop : 'id'
  query.order = order === 'descending' ? 'desc' : 'asc'
  load()
}

function openForm(node: NodeInfo | null) {
  editing.value = node
  formVisible.value = true
}

function onSaved() {
  formVisible.value = false
  load()
  scope.refresh(true)
  setTimeout(load, 2000)
}

async function reconnect(node: NodeInfo) {
  await api.post(`/nodes/${node.id}/reconnect`)
  ElMessage.success('已发起重连')
  setTimeout(load, 1500)
}

async function remove(node: NodeInfo) {
  await ElMessageBox.confirm(
    `删除节点「${node.name}」将关闭其 ESL 连接、停止后台采集并清理运行态缓存。历史审计记录会保留。确定删除？`,
    '删除节点', { type: 'warning', confirmButtonText: '删除', confirmButtonClass: 'el-button--danger' })
  await api.del(`/nodes/${node.id}`)
  ElMessage.success('已删除')
  load()
  scope.refresh(true)
}

onMounted(() => {
  load()
  timer = window.setInterval(load, 30_000)
})
onUnmounted(() => window.clearInterval(timer))
</script>
