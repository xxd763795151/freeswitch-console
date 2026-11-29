<template>
  <div>
    <div class="toolbar" style="margin-bottom: 8px">
      <el-tag :type="healthResultMeta[report.overall].type" disable-transitions>{{ healthResultMeta[report.overall].label }}</el-tag>
      <b>{{ report.nodeName }}</b>
      <span>{{ report.summary }}</span>
      <div class="spacer" />
      <span class="muted">耗时 {{ report.durationMs }} ms · 执行命令 {{ report.commandCount }} 条 · {{ fmtTime(report.checkedAt) }}</span>
    </div>
    <el-alert v-if="report.truncated" type="warning" :closable="false" title="部分查询结果被截断或超过诊断数据上限，结论可能不完整" style="margin-bottom: 8px" />
    <el-table :data="report.items" size="small" border>
      <el-table-column prop="name" label="检查项" width="170" />
      <el-table-column label="结果" width="80">
        <template #default="{ row }">
          <el-tag size="small" :type="healthResultMeta[row.result].type" disable-transitions>{{ healthResultMeta[row.result].label }}</el-tag>
        </template>
      </el-table-column>
      <el-table-column label="耗时" width="80"><template #default="{ row }">{{ row.durationMs }} ms</template></el-table-column>
      <el-table-column label="说明" min-width="220"><template #default="{ row }">{{ row.detail ?? '' }}</template></el-table-column>
      <el-table-column label="异常原因" min-width="200">
        <template #default="{ row }"><span :class="{ danger: row.result === 'FAIL' }">{{ row.reason ?? '' }}</span></template>
      </el-table-column>
      <el-table-column label="建议处理" min-width="200"><template #default="{ row }">{{ row.suggestion ?? '' }}</template></el-table-column>
    </el-table>
  </div>
</template>

<script setup lang="ts">
import { fmtTime, healthResultMeta } from '@/utils/format'
import type { HealthReport } from '@/api/types'

defineProps<{ report: HealthReport }>()
</script>

<style scoped>
.danger { color: #f56c6c; }
</style>
