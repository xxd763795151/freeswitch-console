<template>
  <div class="page">
    <el-card shadow="never">
      <div class="toolbar">
        <el-date-picker v-model="rangeValue" type="datetimerange" start-placeholder="开始时间" end-placeholder="结束时间"
                        value-format="YYYY-MM-DDTHH:mm:ss" style="width: 360px" @change="load(1)" />
        <el-select v-model="q.opType" placeholder="操作类型" clearable filterable style="width: 180px" @change="load(1)">
          <el-option v-for="t in types" :key="t" :label="t" :value="t" />
        </el-select>
        <el-select v-model="q.nodeId" placeholder="节点" clearable filterable style="width: 160px" @change="load(1)">
          <el-option v-for="n in scope.nodes" :key="n.node.id" :label="n.node.name" :value="n.node.id" />
        </el-select>
        <el-select v-model="q.success" placeholder="结果" clearable style="width: 110px" @change="load(1)">
          <el-option label="成功" :value="true" />
          <el-option label="失败" :value="false" />
        </el-select>
        <el-input v-model="q.username" placeholder="用户" clearable style="width: 120px" @change="load(1)" />
        <el-input v-model="q.keyword" placeholder="操作对象" clearable style="width: 160px" @change="load(1)" />
        <div class="spacer" />
        <el-button icon="Refresh" @click="load()">刷新</el-button>
      </div>
    </el-card>
    <el-card shadow="never">
      <el-table :data="page?.records ?? []" v-loading="loading" size="small">
        <el-table-column label="时间" width="165"><template #default="{ row }">{{ fmtTime(row.createdAt) }}</template></el-table-column>
        <el-table-column prop="username" label="用户" width="110" />
        <el-table-column prop="clientIp" label="来源 IP" width="130" />
        <el-table-column prop="opType" label="操作类型" width="160" />
        <el-table-column prop="nodeName" label="节点" width="120" />
        <el-table-column prop="target" label="操作对象" min-width="180" show-overflow-tooltip />
        <el-table-column prop="detail" label="参数摘要" min-width="200" show-overflow-tooltip />
        <el-table-column label="结果" width="80">
          <template #default="{ row }"><el-tag size="small" :type="row.success ? 'success' : 'danger'">{{ row.success ? '成功' : '失败' }}</el-tag></template>
        </el-table-column>
        <el-table-column prop="resultMsg" label="结果说明" min-width="180" show-overflow-tooltip />
        <el-table-column label="耗时" width="80"><template #default="{ row }">{{ row.durationMs ?? '-' }}ms</template></el-table-column>
      </el-table>
      <el-pagination v-if="page" style="margin-top: 12px" layout="total, prev, pager, next, sizes" :total="page.total"
                     :current-page="page.page" :page-size="size" :page-sizes="[20, 50, 100]"
                     @current-change="load" @size-change="(s: number) => { size = s; load(1) }" />
    </el-card>
  </div>
</template>

<script setup lang="ts">
import { onMounted, reactive, ref } from 'vue'
import { api } from '@/api/http'
import { useScopeStore } from '@/stores/scope'
import { fmtTime } from '@/utils/format'
import type { AuditEntry, PageResult } from '@/api/types'

const scope = useScopeStore()
const page = ref<PageResult<AuditEntry> | null>(null)
const types = ref<string[]>([])
const loading = ref(false)
const size = ref(20)
const rangeValue = ref<[string, string] | null>(null)
const q = reactive({ opType: '', nodeId: undefined as number | undefined, success: undefined as boolean | undefined, username: '', keyword: '' })

async function load(p?: number) {
  loading.value = true
  try {
    page.value = await api.get<PageResult<AuditEntry>>('/audits', {
      ...q, page: p ?? page.value?.page ?? 1, size: size.value,
      from: rangeValue.value?.[0], to: rangeValue.value?.[1]
    })
  } finally {
    loading.value = false
  }
}

onMounted(async () => {
  scope.refresh()
  types.value = await api.get<string[]>('/audits/types', undefined, true).catch(() => [])
  load(1)
})
</script>
