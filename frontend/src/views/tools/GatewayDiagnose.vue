<template>
  <div class="page">
    <el-card shadow="never">
      <div class="toolbar">
        <el-select v-model="nodeId" placeholder="节点" filterable style="width: 200px">
          <el-option v-for="n in scope.scopedNodes" :key="n.node.id" :label="n.node.name" :value="n.node.id" />
        </el-select>
        <el-input v-model="profile" placeholder="Profile（建议填写）" clearable style="width: 180px" />
        <el-input v-model="name" placeholder="网关名称" clearable style="width: 200px" @keyup.enter="run" />
        <el-button type="primary" icon="Search" :loading="loading" :disabled="!nodeId || !name.trim()" @click="run">诊断</el-button>
      </div>
      <div class="muted" style="margin-top: 6px">
        按 节点 + Profile + 名称 定位网关，检查是否存在、运行与注册状态、所属 Profile，并列出平台收到的最近状态变化（含注册失败的 SIP 响应码）。
        NOREG 表示配置为不注册，不视为故障；网关是否必须注册应以实际配置和管理策略为准。
      </div>
    </el-card>

    <template v-if="result">
      <el-card shadow="never">
        <div class="toolbar" style="margin-bottom: 8px">
          <el-tag :type="overallType" disable-transitions>{{ overallLabel }}</el-tag>
          <b>{{ result.profile ?? '-' }}::{{ result.name }}</b>
          <span class="muted">{{ result.nodeName }} · {{ fmtTime(result.checkedAt) }}</span>
          <div class="spacer" />
          <el-button v-if="auth.has('log:view')" size="small" @click="logs">查看实时日志</el-button>
        </div>
        <el-table :data="result.findings" size="small" :show-header="false">
          <el-table-column width="80">
            <template #default="{ row }"><el-tag size="small" :type="levelType(row.level)" disable-transitions>{{ levelLabel(row.level) }}</el-tag></template>
          </el-table-column>
          <el-table-column prop="message" />
        </el-table>
        <el-descriptions v-if="result.exists" :column="3" border size="small" style="margin-top: 8px">
          <el-descriptions-item label="注册状态">{{ result.state }}</el-descriptions-item>
          <el-descriptions-item label="Ping 状态">{{ result.status }}</el-descriptions-item>
          <el-descriptions-item label="所属 Profile">{{ result.profile }}（{{ result.profileState ?? '-' }}）</el-descriptions-item>
        </el-descriptions>
      </el-card>
      <el-card shadow="never">
        <el-tabs>
          <el-tab-pane label="最近状态变化">
            <el-table :data="result.recentEvents" size="small" border>
              <el-table-column label="时间" width="170"><template #default="{ row }">{{ fmtTime(row.at) }}</template></el-table-column>
              <el-table-column prop="state" label="状态" width="120" />
              <el-table-column prop="pingStatus" label="Ping" width="90" />
              <el-table-column label="SIP 响应" min-width="160"><template #default="{ row }">{{ row.status ? row.status + ' ' + (row.phrase ?? '') : '-' }}</template></el-table-column>
            </el-table>
            <div class="muted" style="margin-top: 6px">状态变化事件仅保存在平台内存中，平台重启后清空。</div>
          </el-tab-pane>
          <el-tab-pane v-if="result.exists" label="运行信息"><KvTable :data="result.fields" /></el-tab-pane>
        </el-tabs>
      </el-card>
    </template>
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { api } from '@/api/http'
import { useAuthStore } from '@/stores/auth'
import { useScopeStore } from '@/stores/scope'
import { fmtTime } from '@/utils/format'
import KvTable from '@/components/KvTable.vue'

interface Finding { level: string; message: string }
interface GatewayEvent { at: string; gateway: string; state: string | null; pingStatus: string | null; status: string | null; phrase: string | null }
interface GatewayDiagnosis {
  nodeId: number; nodeName: string; profile: string | null; name: string; checkedAt: string; exists: boolean
  state: string | null; status: string | null; overall: string; fields: Record<string, string>; profileState: string | null
  recentEvents: GatewayEvent[]; findings: Finding[]
}

const route = useRoute()
const router = useRouter()
const auth = useAuthStore()
const scope = useScopeStore()
const nodeId = ref<number | null>(route.query.nodeId ? Number(route.query.nodeId) : scope.nodeId)
const profile = ref((route.query.profile as string) ?? '')
const name = ref((route.query.name as string) ?? '')
const loading = ref(false)
const result = ref<GatewayDiagnosis | null>(null)

const overallType = computed(() => ({ OK: 'success', WARN: 'warning', FAIL: 'danger' } as const)[result.value?.overall as 'OK' | 'WARN' | 'FAIL'] ?? 'info')
const overallLabel = computed(() => ({ OK: '正常', WARN: '需关注', FAIL: '异常' } as Record<string, string>)[result.value?.overall ?? ''] ?? '-')

function levelType(level: string) {
  return ({ OK: 'success', INFO: 'info', WARN: 'warning', FAIL: 'danger' } as Record<string, 'success' | 'info' | 'warning' | 'danger'>)[level] ?? 'info'
}

function levelLabel(level: string) {
  return ({ OK: '正常', INFO: '说明', WARN: '注意', FAIL: '异常' } as Record<string, string>)[level] ?? level
}

async function run() {
  loading.value = true
  try {
    result.value = await api.get<GatewayDiagnosis>('/diagnose/gateway', { nodeId: nodeId.value, profile: profile.value.trim(), name: name.value.trim() })
  } catch {
    /* 错误已提示 */
  } finally {
    loading.value = false
  }
}

function logs() {
  scope.setScope(`n:${nodeId.value}`)
  router.push('/logs')
}

onMounted(async () => {
  await scope.refresh()
  if (!nodeId.value) nodeId.value = scope.scopedNodes[0]?.node.id ?? null
  if (nodeId.value && name.value) run()
})
</script>
