import { defineStore } from 'pinia'
import { api } from '@/api/http'
import type { NodeGroup, NodeView } from '@/api/types'

/** 全局节点范围（全部 / 分组 / 单节点）与节点、分组列表缓存。 */
export const useScopeStore = defineStore('scope', {
  state: () => ({
    groupId: null as number | null,
    nodeId: null as number | null,
    nodes: [] as NodeView[],
    groups: [] as NodeGroup[],
    loadedAt: 0
  }),
  getters: {
    params: s => ({ nodeId: s.nodeId ?? undefined, groupId: s.nodeId ? undefined : s.groupId ?? undefined }),
    nodeName: s => (id: number | null | undefined) => s.nodes.find(n => n.node.id === id)?.node.name ?? (id ? `#${id}` : ''),
    scopedNodes(s): NodeView[] {
      if (s.nodeId) return s.nodes.filter(n => n.node.id === s.nodeId)
      if (s.groupId) return s.nodes.filter(n => n.node.groupIds.includes(s.groupId!))
      return s.nodes
    }
  },
  actions: {
    async refresh(force = false) {
      if (!force && Date.now() - this.loadedAt < 5000) return
      const [nodes, groups] = await Promise.all([
        api.get<NodeView[]>('/nodes', undefined, true).catch(() => [] as NodeView[]),
        api.get<NodeGroup[]>('/node-groups', undefined, true).catch(() => [] as NodeGroup[])
      ])
      this.nodes = nodes
      this.groups = groups
      this.loadedAt = Date.now()
      if (this.nodeId && !nodes.some(n => n.node.id === this.nodeId)) this.nodeId = null
      if (this.groupId && !groups.some(g => g.id === this.groupId)) this.groupId = null
    },
    setScope(value: string) {
      if (value.startsWith('n:')) {
        this.nodeId = Number(value.slice(2))
        this.groupId = null
      } else if (value.startsWith('g:')) {
        this.groupId = Number(value.slice(2))
        this.nodeId = null
      } else {
        this.groupId = null
        this.nodeId = null
      }
    }
  }
})
