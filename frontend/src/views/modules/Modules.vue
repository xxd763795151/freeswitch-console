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
        <el-button icon="Refresh" @click="load(true)" :loading="loading" :disabled="!nodeId">刷新</el-button>
      </div>
      <div class="muted" style="margin-top: 6px">模块加载 / 卸载 / 重载可在命令控制台中执行（load / unload / reload，受权限与高风险确认控制）。</div>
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
        <el-table-column prop="name" label="模块" width="200" />
        <el-table-column label="接口类型" min-width="240">
          <template #default="{ row }">
            <el-tag v-for="t in row.types" :key="t" size="small" style="margin: 2px">{{ t }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column prop="interfaceCount" label="接口数" width="90" align="center" />
        <el-table-column label="状态" width="90"><template #default><el-tag size="small" type="success">已加载</el-tag></template></el-table-column>
        <el-table-column prop="filename" label="文件" min-width="260" show-overflow-tooltip />
      </el-table>
    </el-card>
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue'
import { api } from '@/api/http'
import { useScopeStore } from '@/stores/scope'
import { fmtTime } from '@/utils/format'

interface ModuleInfo { name: string; filename: string; types: string[]; interfaceCount: number; interfaces: string[] }

const scope = useScopeStore()
const nodeId = ref<number | null>(scope.nodeId)
const data = ref<{ modules: ModuleInfo[]; fetchedAt: string; cached: boolean } | null>(null)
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
