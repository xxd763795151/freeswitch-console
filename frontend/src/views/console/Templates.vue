<template>
  <div class="page">
    <el-card shadow="never">
      <div class="toolbar">
        <el-input v-model="keyword" placeholder="名称 / 命令" clearable style="width: 220px" prefix-icon="Search" />
        <div class="spacer" />
        <span class="muted">模板只是带参数的命令；执行时按实际渲染出的命令重新分级授权，不能放宽任何权限。</span>
        <el-button v-perm="'command:template'" type="primary" icon="Plus" @click="openEdit(null)">新增模板</el-button>
      </div>
    </el-card>
    <el-card shadow="never">
      <el-table :data="rows" v-loading="loading" size="small">
        <el-table-column prop="name" label="名称" min-width="160" />
        <el-table-column prop="category" label="分类" width="100" />
        <el-table-column label="命令模板" min-width="240">
          <template #default="{ row }"><span class="mono">{{ row.template }}</span></template>
        </el-table-column>
        <el-table-column label="预估风险" width="100">
          <template #default="{ row }"><RiskTag :level="row.risk" /></template>
        </el-table-column>
        <el-table-column label="参数" min-width="160">
          <template #default="{ row }">
            <el-tag v-for="p in row.params" :key="p.name" size="small" style="margin: 2px" :type="p.required ? 'primary' : 'info'">{{ p.label }}:{{ p.type }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="启用" width="80">
          <template #default="{ row }">
            <el-switch :model-value="row.enabled" :disabled="!auth.has('command:template')" @change="toggle(row as Template)" />
          </template>
        </el-table-column>
        <el-table-column label="更新" width="150">
          <template #default="{ row }"><span class="muted">{{ row.updatedByName }} · {{ fmtTime(row.updatedAt) }}</span></template>
        </el-table-column>
        <el-table-column v-if="auth.has('command:template')" label="操作" width="120" fixed="right">
          <template #default="{ row }">
            <el-button link type="primary" size="small" @click="openEdit(row as Template)">编辑</el-button>
            <el-button link type="danger" size="small" @click="remove(row as Template)">删除</el-button>
          </template>
        </el-table-column>
      </el-table>
    </el-card>

    <el-dialog v-model="editVisible" :title="form.id ? '编辑模板' : '新增模板'" width="760px">
      <el-form label-width="90px">
        <el-form-item label="名称" required><el-input v-model="form.name" maxlength="64" /></el-form-item>
        <el-form-item label="分类"><el-input v-model="form.category" maxlength="32" placeholder="默认：自定义" /></el-form-item>
        <el-form-item label="命令模板" required>
          <el-input v-model="form.template" class="mono" placeholder="例如 sofia profile ${profile} killgw ${gateway}" />
          <div class="muted">第一个词必须是固定命令名；参数以 ${参数名} 表示，执行时按类型校验，不允许变量 / API 展开表达式。</div>
        </el-form-item>
        <el-form-item label="参数">
          <el-table :data="form.params" size="small" border style="width: 100%">
            <el-table-column label="参数名" width="130"><template #default="{ row }"><el-input v-model="row.name" size="small" /></template></el-table-column>
            <el-table-column label="显示名" width="130"><template #default="{ row }"><el-input v-model="row.label" size="small" /></template></el-table-column>
            <el-table-column label="类型" width="140">
              <template #default="{ row }">
                <el-select v-model="row.type" size="small">
                  <el-option v-for="t in paramTypes" :key="t.value" :label="t.label" :value="t.value" />
                </el-select>
              </template>
            </el-table-column>
            <el-table-column label="必填" width="60" align="center"><template #default="{ row }"><el-checkbox v-model="row.required" /></template></el-table-column>
            <el-table-column label="说明"><template #default="{ row }"><el-input v-model="row.description" size="small" /></template></el-table-column>
            <el-table-column width="50"><template #default="{ $index }"><el-button link type="danger" icon="Delete" @click="form.params.splice($index, 1)" /></template></el-table-column>
          </el-table>
          <el-button size="small" icon="Plus" style="margin-top: 6px" @click="addParam" :disabled="form.params.length >= 10">添加参数</el-button>
        </el-form-item>
        <el-form-item label="说明"><el-input v-model="form.description" type="textarea" :rows="2" maxlength="500" /></el-form-item>
        <el-form-item label="示例"><el-input v-model="form.example" class="mono" /></el-form-item>
        <el-form-item label="选项">
          <el-checkbox v-model="form.bgapiSuggested">建议以 bgapi 执行</el-checkbox>
          <el-checkbox v-model="form.enabled">启用</el-checkbox>
        </el-form-item>
        <el-form-item label="预览">
          <el-button size="small" @click="preview">按样例参数预估风险</el-button>
          <template v-if="previewResult">
            <span class="mono" style="margin: 0 8px">{{ previewResult.command }}</span>
            <RiskTag :level="previewResult.risk" />
            <span class="muted" style="margin-left: 6px">{{ previewResult.reason }}{{ previewResult.permissions.length ? '；需权限 ' + previewResult.permissions.join('、') : '' }}</span>
          </template>
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="editVisible = false">取消</el-button>
        <el-button type="primary" :loading="saving" @click="save">保存</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { api } from '@/api/http'
import { useAuthStore } from '@/stores/auth'
import { fmtTime } from '@/utils/format'
import RiskTag from '@/components/RiskTag.vue'

interface Param { name: string; label: string; type: string; required: boolean; description: string | null }
interface Template {
  id: number; name: string; category: string; description: string | null; template: string; params: Param[]
  example: string | null; bgapiSuggested: boolean; enabled: boolean; risk: string; riskReason: string
  createdByName: string; createdAt: string; updatedByName: string; updatedAt: string
}
interface Preview { command: string; risk: string; reason: string; permissions: string[] }

const paramTypes = [
  { value: 'UUID', label: 'UUID' },
  { value: 'IDENTIFIER', label: '标识符' },
  { value: 'NUMBER', label: '整数' },
  { value: 'SIP_TOKEN', label: 'SIP 用户/域' },
  { value: 'TEXT', label: '文本' }
]

const auth = useAuthStore()
const list = ref<Template[]>([])
const loading = ref(false)
const keyword = ref('')
const editVisible = ref(false)
const saving = ref(false)
const previewResult = ref<Preview | null>(null)
const form = reactive({
  id: null as number | null, name: '', category: '', description: '', template: '', params: [] as Param[],
  example: '', bgapiSuggested: false, enabled: true
})

const rows = computed(() => {
  const kw = keyword.value.trim().toLowerCase()
  return list.value.filter(t => !kw || (t.name + t.template).toLowerCase().includes(kw))
})

async function load() {
  loading.value = true
  try {
    list.value = await api.get<Template[]>('/console/templates', { all: auth.has('command:template') })
  } finally {
    loading.value = false
  }
}

function openEdit(t: Template | null) {
  previewResult.value = null
  Object.assign(form, t
    ? { id: t.id, name: t.name, category: t.category, description: t.description ?? '', template: t.template,
        params: t.params.map(p => ({ ...p })), example: t.example ?? '', bgapiSuggested: t.bgapiSuggested, enabled: t.enabled }
    : { id: null, name: '', category: '', description: '', template: '', params: [], example: '', bgapiSuggested: false, enabled: true })
  editVisible.value = true
}

function addParam() {
  form.params.push({ name: '', label: '', type: 'IDENTIFIER', required: true, description: '' })
}

function payload() {
  return { name: form.name, category: form.category, description: form.description, template: form.template,
    params: form.params, example: form.example, bgapiSuggested: form.bgapiSuggested, enabled: form.enabled }
}

async function preview() {
  previewResult.value = await api.post<Preview>('/console/templates/preview', { template: form.template, params: form.params })
}

async function save() {
  saving.value = true
  try {
    if (form.id) await api.put(`/console/templates/${form.id}`, payload())
    else await api.post('/console/templates', payload())
    ElMessage.success('已保存')
    editVisible.value = false
    load()
  } finally {
    saving.value = false
  }
}

async function toggle(t: Template) {
  await api.post(`/console/templates/${t.id}/${t.enabled ? 'disable' : 'enable'}`)
  load()
}

async function remove(t: Template) {
  await ElMessageBox.confirm(`删除模板「${t.name}」？`, '删除模板', { type: 'warning' })
  await api.del(`/console/templates/${t.id}`)
  ElMessage.success('已删除')
  load()
}

onMounted(load)
</script>
