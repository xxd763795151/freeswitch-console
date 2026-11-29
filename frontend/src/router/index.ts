import { createRouter, createWebHistory, type RouteRecordRaw } from 'vue-router'
import { useAuthStore } from '@/stores/auth'
import { onMustChangePassword, onUnauthorized } from '@/api/http'
import MainLayout from '@/layout/MainLayout.vue'

export interface MenuMeta {
  title: string
  icon?: string
  /** 具有其中任一权限即可访问 */
  perm?: string | string[]
  /** 还须同时具有的全部权限（接口要求多个权限时使用） */
  permAll?: string[]
  hidden?: boolean
}

/** 当前用户是否可访问该页面（只用于展示，接口权限由服务端校验）。 */
export function allowed(meta: MenuMeta): boolean {
  const auth = useAuthStore()
  return (!meta.perm || auth.has(meta.perm)) && (meta.permAll ?? []).every(p => auth.has(p))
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
  {
    path: '/calls', meta: { title: '实时通话', icon: 'PhoneFilled' }, children: [
      { path: '', name: 'calls', component: () => import('@/views/calls/Channels.vue'), meta: { title: '通话列表', perm: 'call:view' } },
      { path: 'trace', name: 'call-trace', component: () => import('@/views/calls/CallTrace.vue'), meta: { title: '通话追踪', perm: 'trace:view' } }
    ]
  },
  {
    path: '/sip', meta: { title: 'SIP 管理', icon: 'Connection' }, children: [
      { path: 'profiles', name: 'profiles', component: () => import('@/views/sip/Profiles.vue'), meta: { title: 'Sofia Profiles', perm: 'profile:view' } },
      { path: 'gateways', name: 'gateways', component: () => import('@/views/sip/Gateways.vue'), meta: { title: 'SIP 网关', perm: 'gateway:view' } },
      { path: 'registrations', name: 'registrations', component: () => import('@/views/sip/Registrations.vue'), meta: { title: 'SIP 注册', perm: 'registration:view' } },
      { path: 'trace', name: 'sip-trace', component: () => import('@/views/sip/SipTrace.vue'), meta: { title: 'SIP Trace', perm: 'trace:view' } }
    ]
  },
  { path: '/modules', name: 'modules', component: () => import('@/views/modules/Modules.vue'), meta: { title: '模块管理', icon: 'Box', perm: 'module:view' } },
  {
    path: '/console', meta: { title: '运维控制台', icon: 'Cpu' }, children: [
      { path: '', name: 'console', component: () => import('@/views/console/Console.vue'), meta: { title: '命令执行', perm: 'command:execute' } },
      { path: 'history', name: 'history', component: () => import('@/views/console/History.vue'), meta: { title: '命令历史', perm: 'command:execute' } },
      { path: 'templates', name: 'templates', component: () => import('@/views/console/Templates.vue'), meta: { title: '命令模板', perm: ['command:execute', 'command:template'] } }
    ]
  },
  {
    path: '/tools', meta: { title: '运维工具', icon: 'FirstAidKit' }, children: [
      { path: 'health', name: 'tool-health', component: () => import('@/views/tools/HealthCheck.vue'), meta: { title: '健康检查', perm: 'diagnose:run' } },
      { path: 'call', name: 'tool-call', component: () => import('@/views/tools/CallDiagnose.vue'), meta: { title: '通话诊断', perm: 'diagnose:run', permAll: ['call:view'] } },
      { path: 'gateway', name: 'tool-gateway', component: () => import('@/views/tools/GatewayDiagnose.vue'), meta: { title: '网关诊断', perm: 'diagnose:run', permAll: ['gateway:view'] } }
    ]
  },
  {
    path: '/tasks', meta: { title: '任务中心', icon: 'List' }, children: [
      { path: '', name: 'tasks', component: () => import('@/views/tasks/TaskList.vue'), meta: { title: '运维任务', perm: 'task:view' } },
      { path: ':id', name: 'task-detail', component: () => import('@/views/tasks/TaskDetail.vue'), meta: { title: '任务详情', perm: 'task:view', hidden: true } }
    ]
  },
  { path: '/logs', name: 'logs', component: () => import('@/views/logs/LiveLog.vue'), meta: { title: '实时日志', icon: 'Document', perm: 'log:view' } },
  {
    path: '/monitor', meta: { title: '监控告警', icon: 'TrendCharts' }, children: [
      { path: '', name: 'monitor', component: () => import('@/views/monitor/Monitor.vue'), meta: { title: '监控', perm: 'monitor:view' } },
      { path: 'alarms', name: 'alarms', component: () => import('@/views/monitor/Alarms.vue'), meta: { title: '告警', perm: 'alarm:view' } },
      { path: 'alarm-rules', name: 'alarm-rules', component: () => import('@/views/monitor/AlarmRules.vue'), meta: { title: '告警规则', perm: 'alarm:view' } }
    ]
  },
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
  for (const r of menuRoutes) {
    const children = r.children ?? [r]
    for (const c of children) {
      const meta = c.meta as unknown as MenuMeta
      if (!meta.hidden && allowed(meta)) {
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
  const meta = to.meta as unknown as MenuMeta
  if ((meta.perm || meta.permAll) && !allowed(meta)) {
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
