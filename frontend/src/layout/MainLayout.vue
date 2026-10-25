<template>
  <el-container class="layout">
    <el-aside :width="collapsed ? '64px' : '208px'" class="aside">
      <div class="brand" @click="router.push('/')">
        <span class="logo">FS</span>
        <span v-if="!collapsed" class="brand-text">FreeSWITCH Console</span>
      </div>
      <el-menu :default-active="activePath" :collapse="collapsed" router background-color="#1f2d3d"
               text-color="#bfcbd9" active-text-color="#409eff" class="menu">
        <template v-for="item in menus" :key="item.path">
          <el-sub-menu v-if="item.children" :index="item.path">
            <template #title>
              <el-icon><component :is="item.icon" /></el-icon>
              <span>{{ item.title }}</span>
            </template>
            <el-menu-item v-for="c in item.children" :key="c.path" :index="c.path">{{ c.title }}</el-menu-item>
          </el-sub-menu>
          <el-menu-item v-else :index="item.path">
            <el-icon><component :is="item.icon" /></el-icon>
            <template #title>{{ item.title }}</template>
          </el-menu-item>
        </template>
      </el-menu>
    </el-aside>
    <el-container>
      <el-header class="header">
        <el-icon class="collapse" @click="collapsed = !collapsed"><component :is="collapsed ? 'Expand' : 'Fold'" /></el-icon>
        <span class="title">{{ route.meta.title }}</span>
        <div class="spacer" />
        <span class="muted scope-label">节点范围</span>
        <el-select :model-value="scopeValue" style="width: 240px" filterable @change="onScope">
          <el-option label="全部节点" value="all" />
          <el-option-group v-if="scope.groups.length" label="分组">
            <el-option v-for="g in scope.groups" :key="'g' + g.id" :label="`${g.name}（${g.nodeIds.length}）`" :value="'g:' + g.id" />
          </el-option-group>
          <el-option-group v-if="scope.nodes.length" label="节点">
            <el-option v-for="n in scope.nodes" :key="'n' + n.node.id" :label="n.node.name" :value="'n:' + n.node.id">
              <span>{{ n.node.name }}</span>
              <el-tag size="small" :type="stateMeta[n.runtime.connection.state].type" style="float: right; margin-top: 7px">
                {{ stateMeta[n.runtime.connection.state].label }}
              </el-tag>
            </el-option>
          </el-option-group>
        </el-select>
        <el-tooltip v-if="auth.has('alarm:view')" :content="alarmTip">
          <el-badge :value="alarmCount" :hidden="!alarmCount" :type="alarmCritical ? 'danger' : 'warning'" class="bell">
            <el-icon class="bell-icon" @click="router.push('/monitor/alarms')"><Bell /></el-icon>
          </el-badge>
        </el-tooltip>
        <el-tooltip :content="socketConnected ? '实时连接正常' : '实时连接已断开，正在重连'">
          <el-icon :color="socketConnected ? '#67c23a' : '#f56c6c'" class="ws-dot"><Connection /></el-icon>
        </el-tooltip>
        <el-dropdown @command="onUserCommand">
          <span class="user">
            <el-icon><User /></el-icon>
            {{ auth.me?.displayName || auth.me?.username }}
            <el-icon><ArrowDown /></el-icon>
          </span>
          <template #dropdown>
            <el-dropdown-menu>
              <el-dropdown-item disabled>{{ auth.me?.roles.join(', ') }}</el-dropdown-item>
              <el-dropdown-item command="password" divided>修改密码</el-dropdown-item>
              <el-dropdown-item command="logout">退出登录</el-dropdown-item>
            </el-dropdown-menu>
          </template>
        </el-dropdown>
      </el-header>
      <el-main class="main">
        <router-view v-slot="{ Component }">
          <component :is="Component" :key="route.path" />
        </router-view>
      </el-main>
    </el-container>
  </el-container>
</template>

<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElNotification } from 'element-plus'
import { useAuthStore } from '@/stores/auth'
import { useScopeStore } from '@/stores/scope'
import { allowed, menuRoutes, type MenuMeta } from '@/router'
import { api } from '@/api/http'
import { socket } from '@/utils/ws'
import { stateMeta } from '@/utils/format'
import type { AlarmSummary, ConnState } from '@/api/types'

const route = useRoute()
const router = useRouter()
const auth = useAuthStore()
const scope = useScopeStore()
const collapsed = ref(false)
const socketConnected = ref(false)

interface MenuItem { path: string; title: string; icon?: string; children?: MenuItem[] }

const menus = computed<MenuItem[]>(() => {
  const result: MenuItem[] = []
  for (const r of menuRoutes) {
    const meta = r.meta as unknown as MenuMeta
    if (r.children) {
      const children = r.children
        .filter(c => !(c.meta as unknown as MenuMeta).hidden && allowed(c.meta as unknown as MenuMeta))
        .map(c => ({ path: c.path ? `${r.path}/${c.path}` : r.path, title: (c.meta as unknown as MenuMeta).title }))
      if (children.length) result.push({ path: r.path, title: meta.title, icon: meta.icon, children })
    } else if (allowed(meta)) {
      result.push({ path: r.path, title: meta.title, icon: meta.icon })
    }
  }
  return result
})

const activePath = computed(() => (route.name === 'node-detail' ? '/nodes' : route.name === 'task-detail' ? '/tasks' : route.path))
const scopeValue = computed(() => (scope.nodeId ? `n:${scope.nodeId}` : scope.groupId ? `g:${scope.groupId}` : 'all'))

function onScope(v: string) {
  scope.setScope(v)
}

async function onUserCommand(cmd: string) {
  if (cmd === 'password') router.push('/password')
  if (cmd === 'logout') {
    socket.close()
    await auth.logout()
    router.push('/login')
  }
}

const offs: Array<() => void> = []
let timer: number | undefined
let alarmTimer: number | undefined
const alarmSummary = ref<AlarmSummary | null>(null)
const alarmCount = computed(() => alarmSummary.value?.unacked ?? 0)
const alarmCritical = computed(() => (alarmSummary.value?.bySeverity.CRITICAL ?? 0) > 0)
const alarmTip = computed(() => {
  const s = alarmSummary.value
  if (!s) return '告警'
  return s.firing ? `告警中 ${s.firing} 条（严重 ${s.bySeverity.CRITICAL}，未确认 ${s.unacked}）` : '当前没有告警'
})

/** 告警角标每 30 秒刷新一次（只读平台数据库，不访问 FreeSWITCH）。 */
async function loadAlarms() {
  if (!auth.has('alarm:view')) return
  alarmSummary.value = await api.get<AlarmSummary>('/alarms/summary', undefined, true).catch(() => alarmSummary.value)
}

onMounted(() => {
  scope.refresh(true)
  socket.connect()
  socketConnected.value = socket.connected
  offs.push(socket.on('open', () => (socketConnected.value = true)))
  offs.push(socket.on('close', () => (socketConnected.value = false)))
  offs.push(socket.on('node-state', (msg: { nodeId: number; nodeName: string; state: ConnState; from: ConnState | null; message: string }) => {
    const node = scope.nodes.find(n => n.node.id === msg.nodeId)
    if (node) {
      node.runtime.connection.state = msg.state
      node.runtime.online = msg.state === 'ONLINE'
    }
    if (msg.state === 'OFFLINE' || msg.state === 'AUTH_FAILED' || (msg.from === 'ONLINE' && msg.state === 'RECONNECTING')) {
      ElNotification({ type: 'warning', title: `节点 ${msg.nodeName} ${stateMeta[msg.state].label}`, message: msg.message ?? '', duration: 6000 })
    } else if (msg.state === 'ONLINE' && msg.from === 'RECONNECTING') {
      ElNotification({ type: 'success', title: `节点 ${msg.nodeName} 已恢复连接`, message: '', duration: 4000 })
    }
  }))
  timer = window.setInterval(() => scope.refresh(), 30_000)
  loadAlarms()
  alarmTimer = window.setInterval(loadAlarms, 30_000)
})

onUnmounted(() => {
  offs.forEach(f => f())
  window.clearInterval(timer)
  window.clearInterval(alarmTimer)
})
</script>

<style scoped>
.layout { height: 100vh; }
.aside { background: #1f2d3d; transition: width 0.2s; overflow-x: hidden; }
.brand { height: 56px; display: flex; align-items: center; gap: 10px; padding: 0 16px; cursor: pointer; color: #fff; }
.logo { background: #409eff; border-radius: 6px; width: 32px; height: 32px; display: inline-flex; align-items: center; justify-content: center; font-weight: 700; flex-shrink: 0; }
.brand-text { font-weight: 600; white-space: nowrap; }
.menu { border-right: none; }
.header { background: #fff; display: flex; align-items: center; gap: 12px; border-bottom: 1px solid #ebeef5; height: 56px; }
.collapse { cursor: pointer; font-size: 18px; }
.title { font-weight: 600; }
.spacer { flex: 1; }
.user { display: inline-flex; align-items: center; gap: 4px; cursor: pointer; outline: none; }
.ws-dot { font-size: 16px; }
.bell { display: inline-flex; margin-right: 6px; }
.bell-icon { font-size: 18px; cursor: pointer; color: #606266; }
.main { padding: 16px; overflow: auto; }
@media (max-width: 760px) { .scope-label { display: none; } }
</style>
