import type { Directive } from 'vue'
import { useAuthStore } from '@/stores/auth'

/** v-perm="'call:hangup'" 或 v-perm="['a','b']"：无权限时移除元素（后端仍强制校验）。 */
export const permDirective: Directive<HTMLElement, string | string[]> = {
  mounted(el, binding) {
    if (!useAuthStore().has(binding.value)) {
      el.parentNode?.removeChild(el)
    }
  }
}
