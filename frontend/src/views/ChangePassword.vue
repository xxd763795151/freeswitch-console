<template>
  <div class="pwd-page">
    <el-card style="width: 420px; max-width: 100%">
      <template #header>
        <div class="card-title">修改密码</div>
      </template>
      <el-alert v-if="auth.me?.mustChangePassword" type="warning" :closable="false" show-icon
                title="首次登录或密码已被重置，请先修改密码" style="margin-bottom: 16px" />
      <el-form ref="formRef" :model="form" :rules="rules" label-width="90px">
        <el-form-item label="原密码" prop="oldPassword">
          <el-input v-model="form.oldPassword" type="password" show-password autocomplete="current-password" />
        </el-form-item>
        <el-form-item label="新密码" prop="newPassword">
          <el-input v-model="form.newPassword" type="password" show-password autocomplete="new-password" />
        </el-form-item>
        <el-form-item label="确认密码" prop="confirm">
          <el-input v-model="form.confirm" type="password" show-password autocomplete="new-password" />
        </el-form-item>
        <el-form-item>
          <el-button type="primary" :loading="loading" @click="submit">保存</el-button>
          <el-button v-if="!auth.me?.mustChangePassword" @click="router.back()">返回</el-button>
          <el-button v-else link @click="logout">退出登录</el-button>
        </el-form-item>
      </el-form>
      <div class="muted">密码长度 8-64 位，且必须同时包含字母和数字。</div>
    </el-card>
  </div>
</template>

<script setup lang="ts">
import { reactive, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage, type FormInstance, type FormRules } from 'element-plus'
import { api } from '@/api/http'
import { useAuthStore } from '@/stores/auth'
import { firstAllowedPath } from '@/router'

const auth = useAuthStore()
const router = useRouter()
const formRef = ref<FormInstance>()
const loading = ref(false)
const form = reactive({ oldPassword: '', newPassword: '', confirm: '' })
const rules: FormRules = {
  oldPassword: [{ required: true, message: '请输入原密码' }],
  newPassword: [
    { required: true, message: '请输入新密码' },
    { pattern: /^(?=.*[A-Za-z])(?=.*\d).{8,64}$/, message: '8-64 位，且同时包含字母和数字' }
  ],
  confirm: [{ validator: (_r, v, cb) => (v === form.newPassword ? cb() : cb(new Error('两次输入的密码不一致'))) }]
}

async function submit() {
  if (!(await formRef.value?.validate().catch(() => false))) return
  loading.value = true
  try {
    await api.post('/auth/password', { oldPassword: form.oldPassword, newPassword: form.newPassword })
    ElMessage.success('密码已修改')
    await auth.load()
    router.replace(firstAllowedPath())
  } finally {
    loading.value = false
  }
}

async function logout() {
  await auth.logout()
  router.replace('/login')
}
</script>

<style scoped>
.pwd-page { min-height: 100vh; display: flex; align-items: center; justify-content: center; padding: 16px; }
</style>
