import { createRouter, createWebHistory, type RouteRecordRaw } from 'vue-router'
import { useAuthStore } from '@/stores/auth'
import { onMustChangePassword, onUnauthorized } from '@/api/http'
import MainLayout from '@/layout/MainLayout.vue'

export interface MenuMeta {
  title: string
  icon?: string
  perm?: string | string[]
  hidden?: boolean
}

export const menuRoutes: RouteRecordRaw[] = [
  { path: '/dashboard', name: 'dashboard', component: () => import('@/views/Dashboard.vue'), meta: { title: '工作台', icon: 'Odometer', perm: 'dashboard:view' } },
  {
    path: '/nodes', meta: { title: '节点管理', icon: 'Monitor' }, children: [
      { path: '', name: 'nodes', component: () => import('@/views/nodes/NodeList.vue'), meta: { title: '节点列表', perm: 'node:view' } },
      { path: 'groups', name: 'groups', component: () => import('@/views/nodes/GroupList.vue'), meta: { title: '节点分组', perm: 'node:view' } },
      { path: ':id', name: 'node-detail', component: () => import('@/views/nodes/NodeDetail.vue'), meta: { title: '节点详情', perm: 'node:view', hidden: true } }
    ]
  },
  { path: '/calls', name: 'calls', component: () => import('@/views/calls/Channels.vue'), meta: { title: '实时通话', icon: 'PhoneFilled', perm: 'call:view' } },
  {
    path: '/sip', meta: { title: 'SIP 管理', icon: 'Connection' }, children: [
      { path: 'profiles', name: 'profiles', component: () => import('@/views/sip/Profiles.vue'), meta: { title: 'Sofia Profiles', perm: 'profile:view' } },
      { path: 'gateways', name: 'gateways', component: () => import('@/views/sip/Gateways.vue'), meta: { title: 'SIP 网关', perm: 'gateway:view' } },
      { path: 'registrations', name: 'registrations', component: () => import('@/views/sip/Registrations.vue'), meta: { title: 'SIP 注册', perm: 'registration:view' } }
    ]
  },
  { path: '/modules', name: 'modules', component: () => import('@/views/modules/Modules.vue'), meta: { title: '模块管理', icon: 'Box', perm: 'module:view' } },
  {
    path: '/console', meta: { title: '运维控制台', icon: 'Cpu' }, children: [
      { path: '', name: 'console', component: () => import('@/views/console/Console.vue'), meta: { title: '命令执行', perm: 'command:execute' } },
      { path: 'history', name: 'history', component: () => import('@/views/console/History.vue'), meta: { title: '命令历史', perm: 'command:execute' } }
    ]
  },
  { path: '/logs', name: 'logs', component: () => import('@/views/logs/LiveLog.vue'), meta: { title: '实时日志', icon: 'Document', perm: 'log:view' } },
  { path: '/monitor', name: 'monitor', component: () => import('@/views/monitor/Monitor.vue'), meta: { title: '监控', icon: 'TrendCharts', perm: 'monitor:view' } },
  {
    path: '/system', meta: { title: '系统管理', icon: 'Setting' }, children: [
      { path: 'users', name: 'users', component: () => import('@/views/system/Users.vue'), meta: { title: '用户管理', perm: 'user:manage' } },
      { path: 'roles', name: 'roles', component: () => import('@/views/system/Roles.vue'), meta: { title: '角色权限', perm: 'role:manage' } },
      { path: 'audits', name: 'audits', component: () => import('@/views/system/Audit.vue'), meta: { title: '操作审计', perm: 'audit:view' } },
      { path: 'settings', name: 'settings', component: () => import('@/views/system/Settings.vue'), meta: { title: '系统设置', perm: 'setting:manage' } }
    ]
  }
]

const routes: RouteRecordRaw[] = [
  { path: '/login', name: 'login', component: () => import('@/views/Login.vue'), meta: { public: true } },
  { path: '/password', name: 'password', component: () => import('@/views/ChangePassword.vue') },
  { path: '/', component: MainLayout, children: [{ path: '', name: 'home', redirect: '/dashboard' }, ...menuRoutes] },
  { path: '/:pathMatch(.*)*', redirect: '/' }
]

export const router = createRouter({ history: createWebHistory(), routes })

/** 第一个有权限的菜单页面 */
export function firstAllowedPath(): string {
  const auth = useAuthStore()
  for (const r of menuRoutes) {
    const children = r.children ?? [r]
    for (const c of children) {
      const meta = c.meta as unknown as MenuMeta
      if (!meta.hidden && (!meta.perm || auth.has(meta.perm))) {
        return r.children && c.path ? `${r.path}/${c.path}` : r.path
      }
    }
  }
  return '/password'
}

router.beforeEach(async to => {
  const auth = useAuthStore()
  if (!auth.loaded) await auth.load()
  if (to.meta.public) {
    return auth.loggedIn && to.name === 'login' ? '/' : true
  }
  if (!auth.loggedIn) {
    return { name: 'login', query: { redirect: to.fullPath } }
  }
  if (auth.me!.mustChangePassword && to.name !== 'password') {
    return { name: 'password' }
  }
  if (to.name === 'home' || to.path === '/dashboard' && !auth.has('dashboard:view')) {
    return firstAllowedPath()
  }
  const perm = (to.meta as unknown as MenuMeta).perm
  if (perm && !auth.has(perm)) {
    return firstAllowedPath()
  }
  return true
})

onUnauthorized(() => {
  const auth = useAuthStore()
  auth.me = null
  if (router.currentRoute.value.name !== 'login') {
    router.push({ name: 'login', query: { redirect: router.currentRoute.value.fullPath } })
  }
})

onMustChangePassword(() => {
  router.push({ name: 'password' })
})
