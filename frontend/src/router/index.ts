/**
 * 企业 Agent 三工作域路由。
 *
 * meta 同时承担导航展示与前端体验权限；真正的数据和动作权限仍由后端 PEP/OPA
 * 决策。后端契约尚未冻结的模块统一进入可交互 Mock 工作台，不标记为已联调。
 */
import { createRouter, createWebHistory, type RouteRecordRaw } from 'vue-router'
import AppLayout from '@/layout/AppLayout.vue'
import { useAuthStore } from '@/store/auth'
import { useTenantStore } from '@/store/tenant'

const moduleView = () => import('@/views/shared/ModuleWorkbenchView.vue')

export const routes: RouteRecordRaw[] = [
  { path: '/login', name: 'Login', component: () => import('@/views/auth/LoginView.vue'), meta: { title: '安全登录', public: true } },
  {
    path: '/', component: AppLayout, redirect: '/admin/dashboard',
    children: [
      { path: 'app/chat', name: 'PassengerChat', component: () => import('@/views/passenger/PassengerChatView.vue'), meta: { title: '智能对话', icon: 'ChatLineRound', domain: 'passenger', group: '乘客服务' } },
      { path: 'app/chat/:threadId', name: 'PassengerThread', component: () => import('@/views/passenger/PassengerChatView.vue'), meta: { title: '智能对话', domain: 'passenger', hidden: true } },
      { path: 'app/orders', name: 'PassengerOrders', component: moduleView, meta: { title: '我的订单', icon: 'Tickets', domain: 'passenger', group: '乘客服务', moduleKey: 'orders' } },
      { path: 'app/memories', name: 'PassengerMemories', component: moduleView, meta: { title: '记忆与隐私', icon: 'Lock', domain: 'passenger', group: '账户安全', moduleKey: 'memories' } },

      { path: 'service/conversations', name: 'ServiceConversations', component: () => import('@/views/conversation/ConversationWorkspace.vue'), meta: { title: '会话工作台', icon: 'ChatDotRound', domain: 'service', group: '服务协同' } },
      { path: 'service/conversations/:id', name: 'ServiceConversationDetail', component: () => import('@/views/conversation/ConversationWorkspace.vue'), meta: { title: '会话详情', domain: 'service', hidden: true } },
      { path: 'service/tickets', name: 'ServiceTickets', component: () => import('@/views/ticket/TicketWorkspace.vue'), meta: { title: '工单看板', icon: 'Tickets', domain: 'service', group: '服务协同' } },
      { path: 'service/approvals', name: 'ServiceApprovals', component: () => import('@/views/approval/ApprovalCenterView.vue'), meta: { title: '审批中心', icon: 'Checked', domain: 'service', group: '风险处置' } },
      { path: 'service/agent-copilot', name: 'ServiceCopilot', component: () => import('@/views/agent/CustomerAgentChatView.vue'), meta: { title: 'Agent Copilot', icon: 'MagicStick', domain: 'service', group: '服务协同' } },

      { path: 'admin/dashboard', name: 'AdminDashboard', component: () => import('@/views/admin/AdminDashboardView.vue'), meta: { title: '运营总览', icon: 'DataLine', domain: 'admin', group: '总览' } },
      { path: 'admin/users', name: 'AdminUsers', component: moduleView, meta: { title: '用户管理', icon: 'User', domain: 'admin', group: '身份与权限', moduleKey: 'users' } },
      { path: 'admin/roles', name: 'AdminRoles', component: moduleView, meta: { title: '角色权限', icon: 'Key', domain: 'admin', group: '身份与权限', moduleKey: 'roles' } },
      { path: 'admin/departments', name: 'AdminDepartments', component: moduleView, meta: { title: '部门与范围', icon: 'OfficeBuilding', domain: 'admin', group: '身份与权限', moduleKey: 'departments' } },
      { path: 'admin/scenes', name: 'AdminScenes', component: moduleView, meta: { title: '业务场景', icon: 'Guide', domain: 'admin', group: 'Agent 控制面', moduleKey: 'scenes' } },
      { path: 'admin/agents', name: 'AdminAgents', component: moduleView, meta: { title: 'Agent 编排', icon: 'Connection', domain: 'admin', group: 'Agent 控制面', moduleKey: 'agents' } },
      { path: 'admin/prompts', name: 'AdminPrompts', component: moduleView, meta: { title: 'Prompt 版本', icon: 'EditPen', domain: 'admin', group: 'Agent 控制面', moduleKey: 'prompts' } },
      { path: 'admin/tools', name: 'AdminTools', component: moduleView, meta: { title: 'Tool 注册中心', icon: 'Tools', domain: 'admin', group: 'Agent 控制面', moduleKey: 'tools' } },
      { path: 'admin/knowledge-bases', name: 'AdminKnowledge', component: moduleView, meta: { title: '知识库', icon: 'Collection', domain: 'admin', group: '知识与 RAG', moduleKey: 'knowledge' } },
      { path: 'admin/rag-jobs', name: 'AdminRagJobs', component: moduleView, meta: { title: '文档与索引任务', icon: 'UploadFilled', domain: 'admin', group: '知识与 RAG', moduleKey: 'ragJobs' } },
      { path: 'admin/rag-debug', name: 'AdminRagDebug', component: () => import('@/views/rag/RagDebugView.vue'), meta: { title: '检索调试', icon: 'Search', domain: 'admin', group: '知识与 RAG' } },
      { path: 'admin/approvals', name: 'AdminApprovals', component: () => import('@/views/approval/ApprovalCenterView.vue'), meta: { title: '审批中心', icon: 'Checked', domain: 'admin', group: '治理与监控' } },
      { path: 'admin/token-usage', name: 'AdminToken', component: moduleView, meta: { title: 'Token 预算', icon: 'Coin', domain: 'admin', group: '治理与监控', moduleKey: 'token' } },
      { path: 'admin/audit-events', name: 'AdminAudit', component: moduleView, meta: { title: '审计事件', icon: 'DocumentChecked', domain: 'admin', group: '治理与监控', moduleKey: 'audit' } },
      { path: 'admin/system-health', name: 'AdminHealth', component: moduleView, meta: { title: '系统健康', icon: 'Odometer', domain: 'admin', group: '治理与监控', moduleKey: 'health' } },
      { path: 'admin/evaluation', name: 'AdminEvaluation', component: () => import('@/views/eval/AgentGraphEvalView.vue'), meta: { title: '链路评测', icon: 'TrendCharts', domain: 'admin', group: '治理与监控' } },
      { path: 'admin/intent-debug', name: 'AdminIntent', component: () => import('@/views/intent/IntentDebugView.vue'), meta: { title: '意图调试', icon: 'Aim', domain: 'admin', group: '开发工具' } },
      { path: 'admin/knowledge-legacy', name: 'AdminKnowledgeLegacy', component: () => import('@/views/knowledge/KnowledgeManageView.vue'), meta: { title: '知识管理联调', icon: 'FolderChecked', domain: 'admin', group: '开发工具' } },
    ],
  },
  // 兼容旧书签，避免已有学习阶段文档中的地址失效。
  { path: '/conversation', redirect: '/service/conversations' },
  { path: '/dashboard', redirect: '/admin/dashboard' },
  { path: '/approval', redirect: '/admin/approvals' },
  { path: '/agent-chat', redirect: '/service/agent-copilot' },
  { path: '/:pathMatch(.*)*', redirect: '/admin/dashboard' },
]

const router = createRouter({ history: createWebHistory(), routes })

router.beforeEach(async (to) => {
  const authStore = useAuthStore()
  if (!to.meta.public && !authStore.authenticated) return { path: '/login', query: { redirect: to.fullPath } }
  if (to.path === '/login' && authStore.authenticated) return authStore.workspaceHome

  // 乘客端原型不依赖租户列表；客服与管理端才初始化后端租户上下文。
  if (to.path.startsWith('/service/') || to.path.startsWith('/admin/')) {
    const tenantStore = useTenantStore()
    if (tenantStore.tenants.length === 0 && !tenantStore.loading) {
      try { await tenantStore.loadTenants() } catch { /* 统一错误拦截器负责展示；Mock 页面仍允许进入。 */ }
    }
  }
  return true
})

router.afterEach((to) => {
  const base = import.meta.env.VITE_APP_TITLE || '企业智能体平台'
  document.title = to.meta.title ? `${String(to.meta.title)} - ${base}` : base
})

export default router
