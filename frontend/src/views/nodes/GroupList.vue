<template>
  <div class="page">
    <el-card shadow="never">
      <div class="toolbar">
        <span class="muted">分组用于按业务或区域组织节点，也用于限定角色可访问的节点范围。</span>
        <div class="spacer" />
        <el-button v-perm="'group:manage'" type="primary" icon="Plus" @click="open(null)">新增分组</el-button>
      </div>
    </el-card>
    <el-card shadow="never">
      <el-table :data="scope.groups" size="small" v-loading="loading">
        <el-table-column prop="name" label="分组名称" width="200" />
        <el-table-column prop="description" label="描述" min-width="200" />
        <el-table-column label="节点" min-width="300">
          <template #default="{ row }">
            <el-tag v-for="n in row.nodeIds" :key="n" size="small" style="margin: 2px">{{ scope.nodeName(n) }}</el-tag>
            <span v-if="!row.nodeIds.length" class="muted">无</span>
          </template>
        </el-table-column>
        <el-table-column label="操作" width="200">
          <template #default="{ row }">
            <el-button link type="primary" size="small" @click="view(row as any)">查看节点</el-button>
            <el-button v-perm="'group:manage'" link type="primary" size="small" @click="open(row as any)">编辑</el-button>
            <el-button v-perm="'group:manage'" link type="danger" size="small" @click="remove(row as any)">删除</el-button>
          </template>
        </el-table-column>
      </el-table>
    </el-card>

    <el-dialog v-model="visible" :title="editing ? '编辑分组' : '新增分组'" width="520px">
      <el-form label-width="80px">
        <el-form-item label="名称"><el-input v-model="form.name" maxlength="64" /></el-form-item>
        <el-form-item label="描述"><el-input v-model="form.description" maxlength="255" /></el-form-item>
        <el-form-item label="节点">
          <el-select v-model="form.nodeIds" multiple filterable style="width: 100%">
            <el-option v-for="n in scope.nodes" :key="n.node.id" :label="n.node.name" :value="n.node.id" />
          </el-select>
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="visible = false">取消</el-button>
        <el-button type="primary" @click="save">保存</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup lang="ts">
import { onMounted, reactive, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import { api } from '@/api/http'
import { useScopeStore } from '@/stores/scope'
import type { NodeGroup } from '@/api/types'

const scope = useScopeStore()
const router = useRouter()
const loading = ref(false)
const visible = ref(false)
const editing = ref<NodeGroup | null>(null)
const form = reactive({ name: '', description: '', nodeIds: [] as number[] })

async function reload() {
  loading.value = true
  try {
    await scope.refresh(true)
  } finally {
    loading.value = false
  }
}

function open(g: NodeGroup | null) {
  editing.value = g
  Object.assign(form, { name: g?.name ?? '', description: g?.description ?? '', nodeIds: g ? [...g.nodeIds] : [] })
  visible.value = true
}

async function save() {
  if (editing.value) {
    await api.put(`/node-groups/${editing.value.id}`, form)
  } else {
    await api.post('/node-groups', form)
  }
  ElMessage.success('已保存')
  visible.value = false
  reload()
}

async function remove(g: NodeGroup) {
  await ElMessageBox.confirm(`删除分组「${g.name}」？节点本身不会被删除；以该分组限定节点范围的角色将失去这些节点的访问权。`, '删除分组', { type: 'warning' })
  await api.del(`/node-groups/${g.id}`)
  ElMessage.success('已删除')
  reload()
}

function view(g: NodeGroup) {
  scope.setScope(`g:${g.id}`)
  router.push('/nodes')
}

onMounted(reload)
</script>
