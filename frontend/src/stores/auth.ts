import { defineStore } from 'pinia'
import { api } from '@/api/http'
import type { Me } from '@/api/types'

export const useAuthStore = defineStore('auth', {
  state: () => ({
    me: null as Me | null,
    loaded: false
  }),
  getters: {
    loggedIn: s => s.me !== null
  },
  actions: {
    has(permission: string | string[]) {
      if (!this.me) return false
      const list = Array.isArray(permission) ? permission : [permission]
      return list.some(p => this.me!.permissions.includes(p))
    },
    async load() {
      try {
        this.me = await api.get<Me>('/auth/me', undefined, true)
      } catch {
        this.me = null
      } finally {
        this.loaded = true
      }
      return this.me
    },
    async login(username: string, password: string) {
      await api.get('/auth/csrf', undefined, true)
      this.me = await api.post<Me>('/auth/login', { username, password })
      this.loaded = true
      return this.me
    },
    async logout() {
      try {
        await api.post('/auth/logout', {}, true)
      } finally {
        this.me = null
      }
    }
  }
})
