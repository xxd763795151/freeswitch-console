<template>
  <div class="page">
    <el-card shadow="never">
      <div class="toolbar">
        <span class="muted">权限在后端强制校验；角色权限或节点范围变更后，相关用户需要重新登录。</span>
        <div class="spacer" />
        <el-button type="primary" icon="Plus" @click="open(null)">新增角色</el-button>
      </div>
    </el-card>
    <el-card shadow="never">
      <el-table :data="roles" v-loading="loading" size="small">
        <el-table-column prop="code" label="编码" width="140" />
        <el-table-column prop="name" label="名称" width="130" />
        <el-table-column prop="description" label="说明" min-width="200" />
        <el-table-column label="节点范围" width="180">
          <template #default="{ row }">
            <span v-if="row.allNodes">全部节点</span>
            <template v-else>
              <el-tag v-for="g in row.groupIds" :key="g" size="small" style="margin: 2px">{{ groupName(g) }}</el-tag>
              <span v-if="!row.groupIds.length" class="muted">无</span>
            </template>
          </template>
        </el-table-column>
        <el-table-column label="权限数" width="80" align="center"><template #default="{ row }">{{ row.permissions.length }}</template></el-table-column>
        <el-table-column prop="userCount" label="用户数" width="80" align="center" />
        <el-table-column label="类型" width="80"><template #default="{ row }"><el-tag size="small" :type="row.builtin ? 'info' : 'primary'">{{ row.builtin ? '内置' : '自定义' }}</el-tag></template></el-table-column>
        <el-table-column label="操作" width="140">
          <template #default="{ row }">
            <el-button link type="primary" size="small" :disabled="row.code === 'SUPER_ADMIN'" @click="open(row as any)">编辑</el-button>
            <el-button link type="danger" size="small" :disabled="row.builtin || row.userCount > 0" @click="remove(row as any)">删除</el-button>
          </template>
        </el-table-column>
      </el-table>
    </el-card>

    <el-dialog v-model="visible" :title="editing ? '编辑角色' : '新增角色'" width="720px">
      <el-form label-width="90px">
        <el-row :gutter="12">
          <el-col :span="12"><el-form-item label="编码"><el-input v-model="form.code" :disabled="!!editing" placeholder="如 NOC_OPERATOR" /></el-form-item></el-col>
          <el-col :span="12"><el-form-item label="名称"><el-input v-model="form.name" /></el-form-item></el-col>
        </el-row>
        <el-form-item label="说明"><el-input v-model="form.description" /></el-form-item>
        <el-form-item label="节点范围">
          <el-radio-group v-model="form.allNodes">
            <el-radio :value="true">全部节点</el-radio>
            <el-radio :value="false">指定分组</el-radio>
          </el-radio-group>
          <el-select v-if="!form.allNodes" v-model="form.groupIds" multiple style="width: 100%; margin-top: 6px" placeholder="选择可访问的节点分组">
            <el-option v-for="g in groups" :key="g.id" :label="g.name" :value="g.id" />
          </el-select>
        </el-form-item>
        <el-form-item label="权限">
          <div class="perm-grid">
            <div v-for="(items, cat) in permGroups" :key="cat" class="perm-cat">
              <div class="perm-title">{{ cat }}</div>
              <el-checkbox-group v-model="form.permissions">
                <el-checkbox v-for="p in items" :key="p.code" :value="p.code">
                  {{ p.name }} <span class="muted">{{ p.code }}</span>
                  <el-tag v-if="dangerous.includes(p.code)" size="small" type="danger">高风险</el-tag>
                </el-checkbox>
              </el-checkbox-group>
            </div>
          </div>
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
import { computed, onMounted, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { api } from '@/api/http'
import type { NodeGroup } from '@/api/types'

interface Role { id: number; code: string; name: string; description: string; builtin: boolean; allNodes: boolean; permissions: string[]; groupIds: number[]; userCount: number }
interface Permission { id: number; code: string; name: string; category: string; sort: number }

const dangerous = ['command:dangerous', 'module:unload', 'user:manage', 'role:manage', 'setting:manage']
const roles = ref<Role[]>([])
const permissions = ref<Permission[]>([])
const groups = ref<NodeGroup[]>([])
const loading = ref(false)
const visible = ref(false)
const editing = ref<Role | null>(null)
const form = reactive({ code: '', name: '', description: '', allNodes: true, groupIds: [] as number[], permissions: [] as string[] })

const permGroups = computed(() => {
  const out: Record<string, Permission[]> = {}
  for (const p of permissions.value) (out[p.category] ??= []).push(p)
  return out
})

function groupName(id: number) {
  return groups.value.find(g => g.id === id)?.name ?? `#${id}`
}

async function load() {
  loading.value = true
  try {
    roles.value = await api.get<Role[]>('/roles')
  } finally {
    loading.value = false
  }
}

function open(r: Role | null) {
  editing.value = r
  Object.assign(form, {
    code: r?.code ?? '', name: r?.name ?? '', description: r?.description ?? '', allNodes: r?.allNodes ?? true,
    groupIds: r ? [...r.groupIds] : [], permissions: r ? [...r.permissions] : []
  })
  visible.value = true
}

async function save() {
  if (editing.value) await api.put(`/roles/${editing.value.id}`, form)
  else await api.post('/roles', form)
  ElMessage.success('已保存')
  visible.value = false
  load()
}

async function remove(r: Role) {
  await ElMessageBox.confirm(`删除角色「${r.name}」？`, '删除角色', { type: 'warning' })
  await api.del(`/roles/${r.id}`)
  load()
}

onMounted(async () => {
  ;[permissions.value, groups.value] = await Promise.all([
    api.get<Permission[]>('/permissions'), api.get<NodeGroup[]>('/node-groups')
  ])
  load()
})
</script>

<style scoped>
.perm-grid { display: grid; grid-template-columns: repeat(auto-fill, minmax(300px, 1fr)); gap: 8px 16px; width: 100%; }
.perm-title { font-weight: 600; margin-bottom: 2px; }
.perm-cat :deep(.el-checkbox) { display: flex; height: 26px; }
</style>
