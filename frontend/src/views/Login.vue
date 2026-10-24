<template>
  <div class="login-page">
    <el-card class="login-card" shadow="always">
      <div class="head">
        <span class="logo">FS</span>
        <div>
          <div class="name">FreeSWITCH Console</div>
          <div class="muted">多节点可视化运维管理平台</div>
        </div>
      </div>
      <el-form :model="form" @submit.prevent="submit">
        <el-form-item>
          <el-input v-model="form.username" placeholder="用户名" size="large" prefix-icon="User" autocomplete="username" />
        </el-form-item>
        <el-form-item>
          <el-input v-model="form.password" type="password" show-password placeholder="密码" size="large"
                    prefix-icon="Lock" autocomplete="current-password" @keyup.enter="submit" />
        </el-form-item>
        <el-button type="primary" size="large" style="width: 100%" :loading="loading" native-type="submit">登录</el-button>
      </el-form>
    </el-card>
  </div>
</template>

<script setup lang="ts">
import { reactive, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { useAuthStore } from '@/stores/auth'

const auth = useAuthStore()
const router = useRouter()
const route = useRoute()
const form = reactive({ username: '', password: '' })
const loading = ref(false)

async function submit() {
  if (!form.username || !form.password) return
  loading.value = true
  try {
    const me = await auth.login(form.username, form.password)
    if (me.mustChangePassword) {
      router.replace('/password')
    } else {
      router.replace((route.query.redirect as string) || '/')
    }
  } catch {
    /* 错误已提示 */
  } finally {
    loading.value = false
  }
}
</script>

<style scoped>
.login-page { height: 100vh; display: flex; align-items: center; justify-content: center; background: linear-gradient(135deg, #1f2d3d, #2b4a6f); padding: 16px; }
.login-card { width: 380px; max-width: 100%; }
.head { display: flex; align-items: center; gap: 12px; margin-bottom: 24px; }
.logo { background: #409eff; color: #fff; border-radius: 8px; width: 44px; height: 44px; display: inline-flex; align-items: center; justify-content: center; font-weight: 700; font-size: 18px; }
.name { font-size: 18px; font-weight: 600; }
</style>
