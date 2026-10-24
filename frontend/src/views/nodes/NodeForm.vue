<template>
  <el-dialog :model-value="visible" :title="editing ? '编辑节点' : '新增节点'" width="640px" @close="emit('close')"
             :close-on-click-modal="false" destroy-on-close>
    <el-form ref="formRef" :model="form" :rules="rules" label-width="110px">
      <el-form-item label="节点名称" prop="name"><el-input v-model="form.name" maxlength="64" /></el-form-item>
      <el-form-item label="节点描述"><el-input v-model="form.description" maxlength="255" /></el-form-item>
      <el-row :gutter="12">
        <el-col :span="16">
          <el-form-item label="主机地址" prop="host"><el-input v-model="form.host" placeholder="IP 或域名" /></el-form-item>
        </el-col>
        <el-col :span="8">
          <el-form-item label="ESL 端口" prop="port" label-width="80px">
            <el-input-number v-model="form.port" :min="1" :max="65535" controls-position="right" style="width: 100%" />
          </el-form-item>
        </el-col>
      </el-row>
      <el-form-item label="ESL 密码" prop="password">
        <el-input v-model="form.password" type="password" show-password autocomplete="new-password"
                  :placeholder="editing ? '留空表示不修改（已保存的密码不会回显）' : 'event_socket.conf.xml 中的 password'" />
      </el-form-item>
      <el-form-item label="节点分组">
        <el-select v-model="form.groupIds" multiple placeholder="可选" style="width: 100%">
          <el-option v-for="g in scope.groups" :key="g.id" :label="g.name" :value="g.id" />
        </el-select>
      </el-form-item>
      <el-form-item label="节点标签">
        <el-select v-model="form.tags" multiple filterable allow-create default-first-option placeholder="输入后回车创建" style="width: 100%">
          <el-option v-for="t in tags" :key="t" :label="t" :value="t" />
        </el-select>
      </el-form-item>
      <el-row :gutter="12">
        <el-col :span="12">
          <el-form-item label="连接超时(ms)">
            <el-input-number v-model="form.connectTimeoutMs" :min="500" :max="60000" :step="500" controls-position="right" style="width: 100%" />
          </el-form-item>
        </el-col>
        <el-col :span="12">
          <el-form-item label="命令超时(ms)">
            <el-input-number v-model="form.commandTimeoutMs" :min="1000" :max="120000" :step="1000" controls-position="right" style="width: 100%" />
          </el-form-item>
        </el-col>
      </el-row>
      <el-form-item label="启用"><el-switch v-model="form.enabled" /></el-form-item>
    </el-form>

    <div v-if="testResult" class="test-result">
      <el-alert :type="testResult.success ? 'success' : 'error'" :closable="false" show-icon
                :title="testResult.success ? '连接测试通过' : '连接测试失败'" />
      <el-steps direction="vertical" :space="36" style="margin-top: 8px">
        <el-step v-for="s in testResult.steps" :key="s.name" :title="`${s.name}（${s.durationMs}ms）`"
                 :description="s.message" :status="s.success ? 'success' : 'error'" />
      </el-steps>
    </div>

    <template #footer>
      <el-button @click="test" :loading="testing" icon="Connection">测试连接</el-button>
      <el-button @click="emit('close')">取消</el-button>
      <el-button type="primary" @click="save" :loading="saving">保存</el-button>
    </template>
  </el-dialog>
</template>

<script setup lang="ts">
import { computed, reactive, ref, watch } from 'vue'
import { ElMessage, type FormInstance, type FormRules } from 'element-plus'
import { api } from '@/api/http'
import { useScopeStore } from '@/stores/scope'
import type { NodeInfo } from '@/api/types'

const props = defineProps<{ visible: boolean; node: NodeInfo | null }>()
const emit = defineEmits<{ close: []; saved: [] }>()
const scope = useScopeStore()
const formRef = ref<FormInstance>()
const editing = computed(() => !!props.node)
const tags = ref<string[]>([])
const testing = ref(false)
const saving = ref(false)
const testResult = ref<{ success: boolean; steps: Array<{ name: string; success: boolean; durationMs: number; message: string }> } | null>(null)

const empty = () => ({
  name: '', description: '', host: '', port: 8021, password: '', enabled: true,
  connectTimeoutMs: 5000, commandTimeoutMs: 15000, groupIds: [] as number[], tags: [] as string[]
})
const form = reactive(empty())

const rules: FormRules = {
  name: [{ required: true, message: '请输入节点名称' }],
  host: [{ required: true, message: '请输入主机地址' }],
  port: [{ required: true, message: '请输入端口' }],
  password: [{ validator: (_r, v, cb) => (editing.value || v ? cb() : cb(new Error('请输入 ESL 密码'))) }]
}

watch(() => props.visible, v => {
  if (!v) return
  testResult.value = null
  Object.assign(form, empty())
  if (props.node) {
    const n = props.node
    Object.assign(form, {
      name: n.name, description: n.description ?? '', host: n.host, port: n.port, password: '', enabled: n.enabled,
      connectTimeoutMs: n.connectTimeoutMs, commandTimeoutMs: n.commandTimeoutMs, groupIds: [...n.groupIds], tags: [...n.tags]
    })
  }
  api.get<Array<{ name: string }>>('/nodes/tags', undefined, true).then(r => (tags.value = r.map(t => t.name))).catch(() => {})
})

async function test() {
  testing.value = true
  testResult.value = null
  try {
    testResult.value = await api.post('/nodes/test', {
      nodeId: props.node?.id, host: form.host, port: form.port, password: form.password,
      connectTimeoutMs: form.connectTimeoutMs, commandTimeoutMs: form.commandTimeoutMs
    })
  } finally {
    testing.value = false
  }
}

async function save() {
  if (!(await formRef.value?.validate().catch(() => false))) return
  saving.value = true
  try {
    const body = { ...form, password: form.password || null }
    if (props.node) {
      await api.put(`/nodes/${props.node.id}`, body)
    } else {
      await api.post('/nodes', body)
    }
    ElMessage.success('已保存，正在建立 ESL 连接')
    emit('saved')
  } finally {
    saving.value = false
  }
}
</script>

<style scoped>
.test-result { border-top: 1px solid #ebeef5; padding-top: 12px; }
</style>
