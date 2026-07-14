/**
 * 前端会话与演示权限上下文。
 *
 * 当前 Python 后端尚处于 B00 契约阶段，因此这里不伪造 Keycloak/OIDC 联调：
 * 只保存演示用户、角色和权限，用来验证路由、菜单及按钮级权限的交互闭环。
 * 后续接入 Keycloak 时，应把 login() 替换成 Authorization Code + PKCE 跳转，
 * 并由后端会话或内存态承载短期 Access Token，不能把长期令牌写入 localStorage。
 */
import { computed, ref } from 'vue'
import { defineStore } from 'pinia'

export type WorkspaceRole = 'passenger' | 'customer_service' | 'tenant_admin'

const ROLE_PERMISSIONS: Record<WorkspaceRole, string[]> = {
  passenger: ['agent.run.create', 'order.self.read', 'memory.self.manage'],
  customer_service: ['conversation.read', 'conversation.claim', 'order.scope.read', 'approval.read'],
  tenant_admin: ['admin.dashboard.read', 'admin.config.manage', 'approval.decide', 'audit.read'],
}

export const useAuthStore = defineStore(
  'auth',
  () => {
    const authenticated = ref(false)
    const role = ref<WorkspaceRole>('tenant_admin')
    const displayName = ref('周主管')

    const permissions = computed(() => ROLE_PERMISSIONS[role.value])
    const workspaceHome = computed(() => {
      if (role.value === 'passenger') return '/app/chat'
      if (role.value === 'customer_service') return '/service/conversations'
      return '/admin/dashboard'
    })

    /** 完成 Mock 登录。手机号/密码只用于表单演示，不会持久化。 */
    function login(nextRole: WorkspaceRole): void {
      role.value = nextRole
      displayName.value = nextRole === 'passenger' ? '乘客 138****5201' : nextRole === 'customer_service' ? '客服小周' : '周主管'
      authenticated.value = true
    }

    /** 切换演示工作域，便于在后端未就绪时验收三端信息架构。 */
    function switchRole(nextRole: WorkspaceRole): void {
      login(nextRole)
    }

    function logout(): void {
      authenticated.value = false
    }

    function can(permission: string): boolean {
      return permissions.value.includes(permission)
    }

    return { authenticated, role, displayName, permissions, workspaceHome, login, switchRole, logout, can }
  },
  {
    persist: {
      key: 'enterprise-agent-demo-session',
      pick: ['authenticated', 'role', 'displayName'],
    },
  },
)
