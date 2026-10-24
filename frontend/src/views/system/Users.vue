<template>
  <div class="page">
    <el-card shadow="never">
      <div class="toolbar">
        <el-input v-model="keyword" placeholder="用户名 / 显示名" clearable style="width: 220px" prefix-icon="Search" @change="load(1)" />
        <div class="spacer" />
        <el-button type="primary" icon="Plus" @click="open(null)">新增用户</el-button>
      </div>
    </el-card>
    <el-card shadow="never">
      <el-table :data="page?.records ?? []" v-loading="loading" size="small">
        <el-table-column prop="username" label="用户名" width="140" />
        <el-table-column prop="displayName" label="显示名" width="140" />
        <el-table-column label="角色" min-width="200">
          <template #default="{ row }">
            <el-tag v-for="r in row.roleIds" :key="r" size="small" style="margin: 2px">{{ roleName(r) }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="状态" width="120">
          <template #default="{ row }">
            <el-tag size="small" :type="row.enabled ? 'success' : 'info'">{{ row.enabled ? '启用' : '禁用' }}</el-tag>
            <el-tag v-if="row.mustChangePassword" size="small" type="warning" style="margin-left: 4px">待改密</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="最后登录" width="220">
          <template #default="{ row }">{{ fmtTime(row.lastLoginAt) }} <span class="muted">{{ row.lastLoginIp }}</span></template>
        </el-table-column>
        <el-table-column label="创建时间" width="165"><template #default="{ row }">{{ fmtTime(row.createdAt) }}</template></el-table-column>
        <el-table-column label="操作" width="200">
          <template #default="{ row }">
            <el-button link type="primary" size="small" @click="open(row as any)">编辑</el-button>
            <el-button link size="small" @click="resetPwd(row as any)">重置密码</el-button>
            <el-button link size="small" :type="row.enabled ? 'danger' : 'success'" @click="toggle(row as any)">{{ row.enabled ? '禁用' : '启用' }}</el-button>
          </template>
        </el-table-column>
      </el-table>
      <el-pagination v-if="page" style="margin-top: 12px" layout="total, prev, pager, next" :total="page.total"
                     :current-page="page.page" :page-size="20" @current-change="load" />
    </el-card>

    <el-dialog v-model="visible" :title="editing ? '编辑用户' : '新增用户'" width="480px">
      <el-form label-width="90px">
        <el-form-item label="用户名"><el-input v-model="form.username" :disabled="!!editing" /></el-form-item>
        <el-form-item label="显示名"><el-input v-model="form.displayName" /></el-form-item>
        <el-form-item v-if="!editing" label="初始密码">
          <el-input v-model="form.password" type="password" show-password autocomplete="new-password" />
          <div class="muted">8-64 位且包含字母和数字，用户首次登录需修改</div>
        </el-form-item>
        <el-form-item label="角色">
          <el-select v-model="form.roleIds" multiple style="width: 100%">
            <el-option v-for="r in roles" :key="r.id" :label="r.name" :value="r.id" />
          </el-select>
        </el-form-item>
        <el-form-item label="启用"><el-switch v-model="form.enabled" /></el-form-item>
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
import { ElMessage, ElMessageBox } from 'element-plus'
import { api } from '@/api/http'
import { fmtTime } from '@/utils/format'
import type { PageResult } from '@/api/types'

interface User { id: number; username: string; displayName: string; enabled: boolean; mustChangePassword: boolean; lastLoginAt: string | null; lastLoginIp: string | null; createdAt: string; roleIds: number[] }
interface Role { id: number; code: string; name: string }

const page = ref<PageResult<User> | null>(null)
const roles = ref<Role[]>([])
const loading = ref(false)
const keyword = ref('')
const visible = ref(false)
const editing = ref<User | null>(null)
const form = reactive({ username: '', displayName: '', password: '', enabled: true, roleIds: [] as number[] })

function roleName(id: number) {
  return roles.value.find(r => r.id === id)?.name ?? `#${id}`
}

async function load(p = 1) {
  loading.value = true
  try {
    page.value = await api.get<PageResult<User>>('/users', { page: p, size: 20, keyword: keyword.value })
  } finally {
    loading.value = false
  }
}

function open(u: User | null) {
  editing.value = u
  Object.assign(form, { username: u?.username ?? '', displayName: u?.displayName ?? '', password: '', enabled: u?.enabled ?? true, roleIds: u ? [...u.roleIds] : [] })
  visible.value = true
}

async function save() {
  if (editing.value) {
    await api.put(`/users/${editing.value.id}`, { displayName: form.displayName, enabled: form.enabled, roleIds: form.roleIds })
  } else {
    await api.post('/users', form)
  }
  ElMessage.success('已保存（角色变更后该用户需重新登录）')
  visible.value = false
  load(page.value?.page ?? 1)
}

async function resetPwd(u: User) {
  const { value } = await ElMessageBox.prompt(`为「${u.username}」设置新密码（用户下次登录需修改）`, '重置密码', {
    inputType: 'password', inputPattern: /^(?=.*[A-Za-z])(?=.*\d).{8,64}$/, inputErrorMessage: '8-64 位且包含字母和数字'
  })
  await api.post(`/users/${u.id}/reset-password`, { password: value })
  ElMessage.success('密码已重置，该用户的现有会话已失效')
  load(page.value?.page ?? 1)
}

async function toggle(u: User) {
  if (u.enabled) {
    await ElMessageBox.confirm(`禁用「${u.username}」？其现有登录会话将立即失效。`, '禁用用户', { type: 'warning' })
  }
  await api.put(`/users/${u.id}`, { displayName: u.displayName, enabled: !u.enabled, roleIds: u.roleIds })
  load(page.value?.page ?? 1)
}

onMounted(async () => {
  roles.value = await api.get<Role[]>('/roles')
  load()
})
</script>
