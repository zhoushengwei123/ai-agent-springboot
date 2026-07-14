<script setup lang="ts">
/**
 * AgentGraph 对话工作台
 * ----------------------------------------------------------------
 * 当前页面只面向最终主入口：POST /api/v1/cs/agent/chat-graph。
 * 它用于把完整链路跑通：用户消息 -> 图执行 -> ApprovalGate 中断
 * -> 主管审批 -> /chat-graph/resume -> 最终回答。
 */
import { computed, nextTick, onMounted, ref, watch } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { pageCustomers } from '@/api'
import { agentChatGraph, resumeAgentGraph } from '@/api/customerAgent'
import { approvePendingAction } from '@/api/pendingAction'
import { useEnumMeta } from '@/composables/useEnumMeta'
import { useTenantStore } from '@/store/tenant'
import type {
  AgentGraphPendingAction,
  AgentGraphResponse,
  AgentGraphToolResult,
  AgentGraphTraceStep,
} from '@/types/agent'
import type { ExecuteActionResult } from '@/types/approval'
import type { CsCustomer } from '@/types/foundation'

type TurnRole = 'user' | 'assistant' | 'system'

interface ChatTurn {
  id: number
  role: TurnRole
  content: string
  createdAt: string
  pending?: boolean
  response?: AgentGraphResponse | null
  approvalResult?: ExecuteActionResult | null
}

/**
 * 单个对话模板：点击后自动填充输入框（以及订单号 / 相似度阈值等可选参数）。
 *
 * purpose 描述"这个模板想验证什么"，作为 tooltip 展示，
 * 帮助面试演示时快速回忆每个场景命中的链路分支（RAG HIT / 拒答 / BLOCKED / 升级…）。
 */
interface ScenarioPreset {
  label: string
  message: string
  orderNo?: string
  /** 覆盖 minSimilarity；用于"拒答兜底"这类需要故意提高阈值才能触发的场景。 */
  minSimilarity?: number
  /** 该模板验证的能力点，展示在 tooltip。 */
  purpose: string
}

/**
 * 模板分类：把所有模板按"项目能力"维度分到 5 个分组。
 *
 * 为什么按"能力"而不是按"业务"分：
 *   面试讲项目时，面试官关心的是"你的 Agent 能干什么"，而不是"覆盖了几个售后话术"。
 *   按 RAG / 幻觉抑制 / 工具调用 / HITL / 风控 这五类展示，
 *   一眼就能讲清项目的能力边界，对应代码里的：
 *     - HybridRetrievalAdvisor / 知识库检索
 *     - ReviewAdvisor / 空结果短路 / 三态门禁
 *     - Spring AI ToolCallingAdvisor + @Tool
 *     - ApprovalGate + pending_action + BusinessActionExecutor
 *     - IntentRisk 节点 + RuleBasedIntentRouter 高风险关键词
 *
 * theme 对应分组卡片的主题色（左边框 + 标题色 + 按钮悬停色），
 * 取值与 el-button 的 type 保持一致，便于复用 Element Plus 的语义色。
 */
interface ScenarioGroup {
  category: string
  description: string
  icon: string
  theme: 'primary' | 'success' | 'info' | 'warning' | 'danger'
  scenarios: ScenarioPreset[]
}

const tenantStore = useTenantStore()
const {
  intentTag,
  riskTag,
  sentimentTag,
  routeTag,
  actionTypeLabel,
  actionStatusTag,
  approvalStatusTag,
} = useEnumMeta()

const customerId = ref<number | null>(null)
const customerOptions = ref<CsCustomer[]>([])
const customerLoading = ref(false)

const conversationId = ref<number | null>(null)
const lastRunId = ref<number | null>(null)
const channelType = ref('WEB')
const orderNo = ref('RO-000001')
const knowledgeSpaceId = ref<number | null>(12)
const topK = ref<number | null>(5)
const minSimilarity = ref<number | null>(0.1)
const supervisorId = ref<number | null>(1001)

const input = ref('')
const sending = ref(false)
const approvingActionId = ref<number | null>(null)
const turns = ref<ChatTurn[]>([])
const messageBoxRef = ref<HTMLDivElement>()
let nextTurnId = 1

/**
 * 对话模板分组。
 *
 * 编排顺序就是面试讲解顺序：
 *   先讲"知识库能答什么"（RAG 正链路）→
 *   再讲"答不了时怎么保证不乱编"（幻觉抑制，这是项目最硬核的部分）→
 *   再讲"能调用哪些只读工具"（Tool Calling）→
 *   再讲"涉及钱/票/券的写动作怎么走人工审批"（HITL 安全链路）→
 *   最后讲"高风险场景怎么强制转人工"（风控升级）。
 *
 * 每条 purpose 都标注了"期望观察到的现象"，方便面试现场对着讲。
 */
const scenarioGroups: ScenarioGroup[] = [
  {
    category: '知识库问答（RAG）',
    description: '命中知识库片段 → 模型基于引用回答。验证 pgvector + ES 双路召回 + Rerank。',
    icon: 'Reading',
    theme: 'primary',
    scenarios: [
      {
        label: '退货政策',
        message: '你们家的退货政策是什么？签收超过七天还能退吗？',
        purpose: '期望：ragAnswer.hitStatus = HIT；answer 引用"7 个自然日 / 质量问题"等政策原文。',
      },
      {
        label: '退款时效',
        message: '退款审核通过后多久能到账？不同支付渠道的到账时间一样吗？',
        purpose: '期望：命中知识库第 6 节"退款到账时效"，answer 区分余额/银行卡/对公转账时效。',
      },
    ],
  },
  {
    category: '幻觉抑制（防编造）',
    description: '知识库检索不到 / 动作未确认 → 模型不自由发挥。这是 RAG 抑制幻觉的核心防线。',
    icon: 'Shield',
    theme: 'success',
    scenarios: [
      {
        label: '检索拒答',
        message: '你们平台支持购买火星基地的入住资格吗？需要什么材料？',
        minSimilarity: 0.85,
        purpose: '【强不存在场景】故意把 minSimilarity 提到 0.85 让知识库检索不到 → hitStatus = NO_HIT/LOW，模型不调，直接兜底"未找到可靠来源，请转人工"。这是最简单的拦截——靠召回率太低被阈值卡掉。',
      },
      {
        label: '语义陷阱',
        message: '你们平台的假一赔三政策是怎么规定的？什么情况适用？',
        purpose: '【语义近邻干扰】假一赔三在消费者权益法里真实存在（模型先验里有，会诱导编造），且和知识库"质量问题""赔付"高度相关（向量会捞到、关键词也会命中），但知识库根本没有该政策。这是最难拦的幻觉场景——只有 rerank 真正生效时才能拦住（rerankScore 全部 < min-score → LOW_CONFIDENCE）。对比 rerank 修复前后效果最直观。',
      },
      {
        label: '动作门禁',
        message: '我买的订单 RO-000001 商品有质量问题，帮我看看能不能退，如果能退就帮我创建售后退货单',
        orderNo: 'RO-000001',
        purpose: '模型调 proposeCreateAfterSales 生成 pendingAction，但卡在 ApprovalGate；status = BLOCKED_ON_CONFIRM，不会出现"已退款"幻觉。',
      },
    ],
  },
  {
    category: '只读工具调用',
    description: 'Spring AI ToolCallingAdvisor 让模型自主选择只读 @Tool 查询业务系统。',
    icon: 'Tools',
    theme: 'info',
    scenarios: [
      {
        label: '物流查询',
        message: '帮我查一下订单 RO-000001 现在物流到哪里了',
        orderNo: 'RO-000001',
        purpose: '期望 toolResults 出现 getRetailOrderDetail / 物流查询工具，answer 给出订单和物流状态。',
      },
      {
        label: '退款资格',
        message: '订单 RO-000001 已经签收超过七天，但是商品有质量问题，还能不能退？请结合售后政策判断',
        orderNo: 'RO-000001',
        purpose: '模型先调 RAG（质量问题能否退）再调 evaluateReturnEligibility，验证"知识 + 业务事实"双源决策。',
      },
    ],
  },
  {
    category: '待审批动作（HITL）',
    description: '退款/发券/开票等写动作 → 生成 pending_action 卡在 ApprovalGate，主管审批后才执行。',
    icon: 'Lock',
    theme: 'warning',
    scenarios: [
      {
        label: '创建售后单',
        message: '订单 RO-000001 商品有质量问题，请帮我创建售后单，原因是质量问题',
        orderNo: 'RO-000001',
        purpose: 'status = BLOCKED_ON_CONFIRM，pendingActions 含 CREATE_AFTER_SALES；审批通过后 BusinessActionExecutor 执行并 resume 图。',
      },
      {
        label: '补开发票',
        message: '请帮我给订单 RO-000001 补开发票，发票抬头是测试科技有限公司',
        orderNo: 'RO-000001',
        purpose: 'pendingActions 含 CREATE_INVOICE；可演示"抬头/税号"信息收集 → 提议 → 审批的完整链路。',
      },
      {
        label: '优惠券补偿',
        message: '订单 RO-000001 物流延迟太久了，请给我补偿一张优惠券',
        orderNo: 'RO-000001',
        purpose: 'pendingActions 含 ISSUE_COUPON；验证非退款类写动作也走同一套 HITL 安全边界。',
      },
    ],
  },
  {
    category: '风险升级（人工接管）',
    description: '命中投诉/监管/曝光等高风险关键词 → 跳过模型生成，直接建工单转人工。',
    icon: 'Warning',
    theme: 'danger',
    scenarios: [
      {
        label: '高风险投诉',
        message: '订单 RO-000001 商品有严重质量问题，我要去 12315 投诉并曝光你们',
        orderNo: 'RO-000001',
        purpose: '命中"12315/曝光" → intent.riskLevel = HIGH，shouldEscalate = true；ticketInfo 非空，跳过 RAG/工具直接建单转主管。',
      },
      {
        label: '情绪升级',
        message: '订单 RO-000001 物流三天没更新了，再不处理我就投诉到底',
        orderNo: 'RO-000001',
        purpose: '命中"投诉" → intentCode = COMPLAINT，routeTarget = ESCALATION_QUEUE；验证即便混了物流词也优先升级。',
      },
    ],
  },
]

const selectedCustomer = computed(() => {
  if (customerId.value == null) return null
  return customerOptions.value.find((customer) => customer.id === customerId.value) ?? null
})

const canSend = computed(() => (
  tenantStore.currentTenantId != null &&
  customerId.value != null &&
  input.value.trim().length > 0 &&
  !sending.value
))

const canExport = computed(() => turns.value.length > 0)

onMounted(async () => {
  await loadCustomers()
})

watch(
  () => tenantStore.currentTenantId,
  async () => {
    resetSession()
    customerId.value = null
    await loadCustomers()
  },
)

async function loadCustomers(keyword = ''): Promise<void> {
  if (tenantStore.currentTenantId == null) return
  customerLoading.value = true
  try {
    const page = await pageCustomers({
      tenantId: tenantStore.currentTenantId,
      keyword: keyword || undefined,
      pageNo: 1,
      pageSize: 20,
    })
    customerOptions.value = page.records
    if (customerId.value == null && page.records.length > 0) {
      customerId.value = page.records[0].id
    }
  } finally {
    customerLoading.value = false
  }
}

function useScenario(scenario: ScenarioPreset): void {
  input.value = scenario.message
  if (scenario.orderNo) {
    orderNo.value = scenario.orderNo
  }
  // 拒答场景需要刻意提高相似度阈值才会触发，所以允许模板覆盖 minSimilarity；
  // 其它场景不改阈值，保持用户当前调试值，避免来回点模板把阈值弄乱。
  if (scenario.minSimilarity != null) {
    minSimilarity.value = scenario.minSimilarity
  }
}

function resetSession(): void {
  conversationId.value = null
  lastRunId.value = null
  turns.value = []
}

async function copyConversationForAnalysis(): Promise<void> {
  if (!canExport.value) {
    ElMessage.warning('当前还没有可复制的对话')
    return
  }
  const content = buildConversationExport()
  try {
    await navigator.clipboard.writeText(content)
    ElMessage.success('已复制分析文本')
  } catch {
    ElMessage.error('复制失败，请改用导出 Markdown')
  }
}

function exportConversationMarkdown(): void {
  if (!canExport.value) {
    ElMessage.warning('当前还没有可导出的对话')
    return
  }
  const content = buildConversationExport()
  const blob = new Blob([content], { type: 'text/markdown;charset=utf-8' })
  const url = URL.createObjectURL(blob)
  const link = document.createElement('a')
  link.href = url
  link.download = buildExportFileName()
  document.body.appendChild(link)
  link.click()
  link.remove()
  URL.revokeObjectURL(url)
  ElMessage.success('已导出 Markdown')
}

async function sendMessage(): Promise<void> {
  const text = input.value.trim()
  if (!text || tenantStore.currentTenantId == null || customerId.value == null) {
    ElMessage.warning('请先选择客户并输入消息')
    return
  }

  turns.value.push(createTurn('user', text))
  input.value = ''
  const placeholder = createTurn('assistant', '', true)
  turns.value.push(placeholder)
  await scrollToBottom()

  sending.value = true
  try {
    const response = await agentChatGraph({
      tenantId: tenantStore.currentTenantId,
      customerId: customerId.value,
      conversationId: conversationId.value,
      channelType: channelType.value,
      messageText: text,
      knowledgeSpaceId: knowledgeSpaceId.value,
      orderNo: orderNo.value || undefined,
      topK: topK.value,
      minSimilarity: minSimilarity.value,
    })
    applyGraphResponse(placeholder, response)
  } catch {
    placeholder.content = '请求失败，后端错误信息已弹出。'
    placeholder.pending = false
  } finally {
    sending.value = false
    await scrollToBottom()
  }
}

async function approveAndResume(action: AgentGraphPendingAction): Promise<void> {
  if (tenantStore.currentTenantId == null) {
    ElMessage.warning('请先选择租户')
    return
  }
  if (supervisorId.value == null) {
    ElMessage.warning('请填写 supervisorId')
    return
  }

  await ElMessageBox.confirm(
    `确认审批通过动作 ${action.actionNo}？`,
    '审批确认',
    { type: 'warning', confirmButtonText: '审批通过', cancelButtonText: '取消' },
  )

  approvingActionId.value = action.pendingActionId
  try {
    const result = await approvePendingAction(action.pendingActionId, {
      tenantId: tenantStore.currentTenantId,
      supervisorId: supervisorId.value,
      comment: '前端 Graph 对话台审批通过',
    })
    turns.value.push({
      ...createTurn('system', `已审批通过 ${result.actionNo}，状态：${result.actionStatus}`),
      approvalResult: result,
    })

    const resumeResponse = await resumeAgentGraph({
      tenantId: tenantStore.currentTenantId,
      pendingActionId: action.pendingActionId,
    })
    const resumeTurn = createTurn('assistant', '', false)
    applyGraphResponse(resumeTurn, resumeResponse)
    turns.value.push(resumeTurn)
    ElMessage.success('审批执行完成，Graph 已恢复')
  } finally {
    approvingActionId.value = null
    await scrollToBottom()
  }
}

function createTurn(role: TurnRole, content: string, pending = false): ChatTurn {
  return {
    id: nextTurnId++,
    role,
    content,
    pending,
    createdAt: new Date().toLocaleTimeString(),
  }
}

function applyGraphResponse(turn: ChatTurn, response: AgentGraphResponse): void {
  turn.pending = false
  turn.response = response
  turn.content = response.answer || fallbackAnswer(response)
  if (response.conversationId != null) {
    conversationId.value = response.conversationId
  }
  if (response.runId != null) {
    lastRunId.value = response.runId
  }
}

function fallbackAnswer(response: AgentGraphResponse): string {
  if (response.status === 'BLOCKED_ON_CONFIRM') {
    return '已生成待确认动作，Graph 暂停在 ApprovalGate。'
  }
  if (response.status === 'FAILED') {
    return response.errorMessage || 'Graph 执行失败。'
  }
  return 'Graph 已完成，但后端没有返回文本答案。'
}

function graphStatusType(status: string): 'success' | 'warning' | 'danger' | 'info' {
  if (status === 'DONE') return 'success'
  if (status === 'BLOCKED_ON_CONFIRM') return 'warning'
  if (status === 'FAILED') return 'danger'
  return 'info'
}

function toolStatusType(status?: string): 'success' | 'warning' | 'danger' | 'info' {
  if (status === 'SUCCESS') return 'success'
  if (status === 'FAILED') return 'danger'
  if (status === 'SKIPPED') return 'info'
  return 'warning'
}

function intentValue(response: AgentGraphResponse, key: string): string | null {
  const value = response.intent?.[key]
  return typeof value === 'string' || typeof value === 'number' || typeof value === 'boolean'
    ? String(value)
    : null
}

function hasObjectValue(value: Record<string, unknown> | null | undefined): boolean {
  return value != null && Object.keys(value).length > 0
}

function prettyJson(value: unknown): string {
  if (value == null) return '{}'
  return JSON.stringify(value, null, 2)
}

function buildConversationExport(): string {
  const lines: string[] = []
  lines.push('# AgentGraph 对话分析材料')
  lines.push('')
  lines.push('## 上下文')
  lines.push('')
  lines.push(`- 导出时间：${new Date().toLocaleString()}`)
  lines.push(`- 接口：POST /api/v1/cs/agent/chat-graph`)
  lines.push(`- 租户：${tenantStore.currentTenant?.tenantName || tenantStore.currentTenantId || '—'}`)
  lines.push(`- tenantId：${tenantStore.currentTenantId ?? '—'}`)
  lines.push(`- 客户：${selectedCustomer.value?.customerName || '—'}`)
  lines.push(`- customerId：${customerId.value ?? '—'}`)
  lines.push(`- conversationId：${conversationId.value ?? '—'}`)
  lines.push(`- lastRunId：${lastRunId.value ?? '—'}`)
  lines.push(`- channelType：${channelType.value}`)
  lines.push(`- orderNo：${orderNo.value || '—'}`)
  lines.push(`- knowledgeSpaceId：${knowledgeSpaceId.value ?? '—'}`)
  lines.push(`- topK：${topK.value ?? '—'}`)
  lines.push(`- minSimilarity：${minSimilarity.value ?? '—'}`)
  lines.push('')

  turns.value.forEach((turn, index) => {
    lines.push(`## 第 ${index + 1} 条：${turn.role}`)
    lines.push('')
    lines.push(`- 时间：${turn.createdAt}`)
    lines.push(`- 状态：${turn.pending ? 'PENDING' : 'DONE'}`)
    lines.push('')
    lines.push('### 内容')
    lines.push('')
    lines.push('```text')
    lines.push(turn.content || '')
    lines.push('```')
    lines.push('')

    if (turn.approvalResult) {
      lines.push('### 审批执行结果')
      lines.push('')
      lines.push('```json')
      lines.push(prettyJson(turn.approvalResult))
      lines.push('```')
      lines.push('')
    }

    if (turn.response) {
      appendGraphResponseExport(lines, turn.response)
    }
  })

  return lines.join('\n')
}

function appendGraphResponseExport(lines: string[], response: AgentGraphResponse): void {
  lines.push('### Graph 概览')
  lines.push('')
  lines.push(`- status：${response.status}`)
  lines.push(`- runId：${response.runId ?? '—'}`)
  lines.push(`- conversationId：${response.conversationId ?? '—'}`)
  lines.push(`- outcome：${response.outcome ?? '—'}`)
  lines.push(`- blockedAtNode：${response.blockedAtNode ?? '—'}`)
  lines.push(`- errorMessage：${response.errorMessage ?? '—'}`)
  lines.push('')

  if (response.intent) {
    lines.push('### 意图识别')
    lines.push('')
    lines.push('```json')
    lines.push(prettyJson(response.intent))
    lines.push('```')
    lines.push('')
  }

  if (response.taskResults?.length) {
    lines.push('### 结构化任务 taskPlan / taskResults')
    lines.push('')
    lines.push('```json')
    lines.push(prettyJson({
      taskPlan: response.taskPlan,
      taskResults: response.taskResults,
      taskSummary: response.taskSummary,
    }))
    lines.push('```')
    lines.push('')
  }

  if (response.trace?.length) {
    lines.push('### 执行轨迹 trace')
    lines.push('')
    response.trace.forEach((step, index) => {
      lines.push(`${index + 1}. ${traceTitle(step)}`)
      lines.push(`   - summary：${step.summary || '—'}`)
      lines.push(`   - timestamp：${step.timestamp || '—'}`)
    })
    lines.push('')
    lines.push('```json')
    lines.push(prettyJson(response.trace))
    lines.push('```')
    lines.push('')
  }

  if (response.toolResults?.length) {
    lines.push('### 工具结果 toolResults')
    lines.push('')
    response.toolResults.forEach((tool, index) => {
      lines.push(`${index + 1}. ${toolName(tool)} / ${tool.status || 'UNKNOWN'}`)
      lines.push(`   - summary：${toolSummary(tool)}`)
      lines.push('   - payload：')
      lines.push('```json')
      lines.push(prettyJson(tool.payload ?? tool))
      lines.push('```')
    })
    lines.push('')
  }

  if (response.pendingActions?.length) {
    lines.push('### 待确认动作 pendingActions')
    lines.push('')
    lines.push('```json')
    lines.push(prettyJson(response.pendingActions))
    lines.push('```')
    lines.push('')
  }

  if (hasObjectValue(response.ragAnswer)) {
    lines.push('### RAG 摘要 ragAnswer')
    lines.push('')
    lines.push('```json')
    lines.push(prettyJson(response.ragAnswer))
    lines.push('```')
    lines.push('')
  }

  if (hasObjectValue(response.ticketInfo)) {
    lines.push('### 工单信息 ticketInfo')
    lines.push('')
    lines.push('```json')
    lines.push(prettyJson(response.ticketInfo))
    lines.push('```')
    lines.push('')
  }

  lines.push('### 原始响应 rawResponse')
  lines.push('')
  lines.push('```json')
  lines.push(prettyJson(response))
  lines.push('```')
  lines.push('')
}

function buildExportFileName(): string {
  const id = conversationId.value ?? 'new'
  const timestamp = new Date()
    .toISOString()
    .replace(/[:.]/g, '-')
  return `agent-graph-conversation-${id}-${timestamp}.md`
}

function traceTitle(step: AgentGraphTraceStep): string {
  const node = step.node || 'unknown'
  return step.action ? `${node} · ${step.action}` : node
}

function toolName(tool: AgentGraphToolResult): string {
  return tool.toolName || 'UNKNOWN_TOOL'
}

function toolSummary(tool: AgentGraphToolResult): string {
  return tool.summary || '无摘要'
}

async function scrollToBottom(): Promise<void> {
  await nextTick()
  if (messageBoxRef.value) {
    messageBoxRef.value.scrollTop = messageBoxRef.value.scrollHeight
  }
}
</script>

<template>
  <div class="page-container graph-chat-page">
    <section class="context-panel cs-card">
      <div class="panel-head">
        <div>
          <h2>Graph 对话</h2>
          <span class="subtle">/api/v1/cs/agent/chat-graph</span>
        </div>
        <div class="panel-actions">
          <el-button size="small" :disabled="!canExport" @click="copyConversationForAnalysis">
            <el-icon><CopyDocument /></el-icon>
            <span>复制分析文本</span>
          </el-button>
          <el-button size="small" :disabled="!canExport" @click="exportConversationMarkdown">
            <el-icon><Download /></el-icon>
            <span>导出 Markdown</span>
          </el-button>
          <el-button size="small" @click="resetSession">
            <el-icon><Refresh /></el-icon>
            <span>新会话</span>
          </el-button>
        </div>
      </div>

      <div class="context-grid">
        <el-form label-position="top" size="small">
          <el-form-item label="客户">
            <el-select
              v-model="customerId"
              filterable
              remote
              reserve-keyword
              placeholder="搜索客户"
              :remote-method="loadCustomers"
              :loading="customerLoading"
              class="field"
            >
              <el-option
                v-for="customer in customerOptions"
                :key="customer.id"
                :label="`${customer.customerName}（${customer.customerNo}）`"
                :value="customer.id"
              />
            </el-select>
          </el-form-item>
          <el-form-item label="订单号">
            <el-input v-model="orderNo" class="field" />
          </el-form-item>
        </el-form>

        <el-form label-position="top" size="small">
          <el-form-item label="知识空间">
            <el-input-number
              v-model="knowledgeSpaceId"
              :min="1"
              controls-position="right"
              class="field"
            />
          </el-form-item>
          <el-form-item label="主管 ID">
            <el-input-number
              v-model="supervisorId"
              :min="1"
              controls-position="right"
              class="field"
            />
          </el-form-item>
        </el-form>

        <el-form label-position="top" size="small">
          <el-form-item label="RAG topK">
            <el-input-number v-model="topK" :min="1" :max="20" controls-position="right" class="field" />
          </el-form-item>
          <el-form-item label="minSimilarity">
            <el-input-number
              v-model="minSimilarity"
              :min="0"
              :max="1"
              :step="0.05"
              controls-position="right"
              class="field"
            />
          </el-form-item>
        </el-form>

        <div class="runtime">
          <div class="runtime-row">
            <span>租户</span>
            <strong>{{ tenantStore.currentTenant?.tenantName || tenantStore.currentTenantId || '—' }}</strong>
          </div>
          <div class="runtime-row">
            <span>客户</span>
            <strong>{{ selectedCustomer?.customerName || '—' }}</strong>
          </div>
          <div class="runtime-row">
            <span>会话</span>
            <strong>{{ conversationId || '新会话' }}</strong>
          </div>
          <div class="runtime-row">
            <span>Run</span>
            <strong>{{ lastRunId || '—' }}</strong>
          </div>
        </div>
      </div>

      <div class="scenario-groups">
        <div
          v-for="group in scenarioGroups"
          :key="group.category"
          :class="['scenario-group', `theme-${group.theme}`]"
        >
          <div class="group-head">
            <el-icon class="group-icon"><component :is="group.icon" /></el-icon>
            <div class="group-title">
              <strong>{{ group.category }}</strong>
              <span class="group-desc">{{ group.description }}</span>
            </div>
          </div>
          <div class="group-buttons">
            <el-tooltip
              v-for="scenario in group.scenarios"
              :key="scenario.label"
              :content="scenario.purpose"
              placement="top"
              effect="dark"
              :show-after="200"
            >
              <el-button
                size="small"
                :type="group.theme"
                plain
                @click="useScenario(scenario)"
              >
                {{ scenario.label }}
              </el-button>
            </el-tooltip>
          </div>
        </div>
      </div>
    </section>

    <section class="workspace">
      <div class="chat-panel cs-card">
        <div ref="messageBoxRef" class="messages">
          <el-empty v-if="turns.length === 0" description=" " />

          <article
            v-for="turn in turns"
            :key="turn.id"
            :class="['message-turn', turn.role]"
          >
            <div class="avatar">
              {{ turn.role === 'user' ? '我' : turn.role === 'system' ? '审' : 'AI' }}
            </div>
            <div class="bubble-wrap">
              <div class="turn-meta">
                <span>{{ turn.role === 'user' ? '用户' : turn.role === 'system' ? '审批' : 'AgentGraph' }}</span>
                <span>{{ turn.createdAt }}</span>
              </div>
              <div class="bubble">
                <div v-if="turn.pending" class="loading-line">
                  <el-icon class="spin"><Loading /></el-icon>
                  <span>执行中</span>
                </div>
                <template v-else>
                  <div class="message-text">{{ turn.content }}</div>

                  <div v-if="turn.approvalResult" class="result-line">
                    <el-tag size="small" type="success">{{ turn.approvalResult.actionStatus }}</el-tag>
                    <span>{{ turn.approvalResult.actionType }}</span>
                  </div>

                  <div v-if="turn.response" class="graph-result">
                    <div class="result-tags">
                      <el-tag size="small" :type="graphStatusType(turn.response.status)">
                        {{ turn.response.status }}
                      </el-tag>
                      <el-tag v-if="turn.response.blockedAtNode" size="small" type="warning" effect="plain">
                        {{ turn.response.blockedAtNode }}
                      </el-tag>
                      <el-tag v-if="turn.response.runId" size="small" type="info" effect="plain">
                        run #{{ turn.response.runId }}
                      </el-tag>
                      <el-tag v-if="turn.response.outcome" size="small" type="primary" effect="plain">
                        {{ turn.response.outcome }}
                      </el-tag>
                    </div>

                    <div v-if="turn.response.intent" class="intent-strip">
                      <el-tag size="small" :type="intentTag(intentValue(turn.response, 'intentCode')).tagType">
                        {{ intentTag(intentValue(turn.response, 'intentCode')).label }}
                      </el-tag>
                      <el-tag size="small" :type="riskTag(intentValue(turn.response, 'riskLevel')).tagType">
                        {{ riskTag(intentValue(turn.response, 'riskLevel')).label }}
                      </el-tag>
                      <el-tag size="small" :type="sentimentTag(intentValue(turn.response, 'sentiment')).tagType">
                        {{ sentimentTag(intentValue(turn.response, 'sentiment')).label }}
                      </el-tag>
                      <el-tag size="small" :type="routeTag(intentValue(turn.response, 'routeTarget')).tagType">
                        {{ routeTag(intentValue(turn.response, 'routeTarget')).label }}
                      </el-tag>
                    </div>

                    <el-collapse class="detail-collapse">
                      <el-collapse-item
                        v-if="turn.response.taskPlan && 'subTasks' in turn.response.taskPlan"
                        :title="`结构化任务（${turn.response.taskResults?.length || 0}）`"
                      >
                        <div
                          v-for="task in turn.response.taskResults"
                          :key="`${turn.id}-${task.taskId}`"
                          class="tool-row"
                        >
                          <el-tag size="small" :type="toolStatusType(task.status)">
                            {{ task.status }}
                          </el-tag>
                          <strong>{{ task.taskId }} / {{ task.taskType }}</strong>
                          <span>{{ task.answer }}</span>
                        </div>
                        <pre>{{ prettyJson(turn.response.taskSummary) }}</pre>
                      </el-collapse-item>

                      <el-collapse-item
                        v-if="turn.response.trace?.length"
                        :title="`执行轨迹（${turn.response.trace.length}）`"
                      >
                        <el-timeline class="trace-list">
                          <el-timeline-item
                            v-for="(step, index) in turn.response.trace"
                            :key="`${turn.id}-trace-${index}`"
                            :timestamp="step.timestamp"
                          >
                            <strong>{{ traceTitle(step) }}</strong>
                            <div class="subtle">{{ step.summary || '—' }}</div>
                          </el-timeline-item>
                        </el-timeline>
                      </el-collapse-item>

                      <el-collapse-item
                        v-if="turn.response.toolResults?.length"
                        :title="`工具结果（${turn.response.toolResults.length}）`"
                      >
                        <div
                          v-for="(tool, index) in turn.response.toolResults"
                          :key="`${turn.id}-tool-${index}`"
                          class="tool-row"
                        >
                          <el-tag size="small" :type="toolStatusType(tool.status)">
                            {{ tool.status || 'UNKNOWN' }}
                          </el-tag>
                          <strong>{{ toolName(tool) }}</strong>
                          <span>{{ toolSummary(tool) }}</span>
                        </div>
                      </el-collapse-item>

                      <el-collapse-item
                        v-if="turn.response.pendingActions?.length"
                        :title="`待确认动作（${turn.response.pendingActions.length}）`"
                      >
                        <div
                          v-for="action in turn.response.pendingActions"
                          :key="action.pendingActionId"
                          class="action-row"
                        >
                          <div class="action-main">
                            <strong>{{ actionTypeLabel(action.actionType) }}</strong>
                            <span>{{ action.actionNo }}</span>
                            <el-tag size="small" :type="actionStatusTag(action.actionStatus).tagType">
                              {{ actionStatusTag(action.actionStatus).label }}
                            </el-tag>
                            <el-tag size="small" :type="approvalStatusTag(action.approvalStatus).tagType" effect="plain">
                              {{ approvalStatusTag(action.approvalStatus).label }}
                            </el-tag>
                          </div>
                          <div class="action-summary">{{ action.summary }}</div>
                          <div class="action-actions">
                            <el-button
                              size="small"
                              type="primary"
                              :loading="approvingActionId === action.pendingActionId"
                              :disabled="action.approvalStatus !== 'PENDING'"
                              @click="approveAndResume(action)"
                            >
                              <el-icon><Check /></el-icon>
                              <span>审批通过并恢复</span>
                            </el-button>
                          </div>
                        </div>
                      </el-collapse-item>

                      <el-collapse-item
                        v-if="hasObjectValue(turn.response.ragAnswer)"
                        title="RAG 摘要"
                      >
                        <pre>{{ prettyJson(turn.response.ragAnswer) }}</pre>
                      </el-collapse-item>

                      <el-collapse-item
                        v-if="hasObjectValue(turn.response.ticketInfo)"
                        title="工单信息"
                      >
                        <pre>{{ prettyJson(turn.response.ticketInfo) }}</pre>
                      </el-collapse-item>

                      <el-collapse-item title="原始响应">
                        <pre>{{ prettyJson(turn.response) }}</pre>
                      </el-collapse-item>
                    </el-collapse>
                  </div>
                </template>
              </div>
            </div>
          </article>
        </div>

        <div class="composer">
          <el-input
            v-model="input"
            type="textarea"
            resize="none"
            :rows="3"
            placeholder="输入客服消息"
            :disabled="sending"
            @keydown.enter.exact.prevent="sendMessage"
          />
          <el-button
            type="primary"
            :loading="sending"
            :disabled="!canSend"
            @click="sendMessage"
          >
            <el-icon><Promotion /></el-icon>
            <span>发送</span>
          </el-button>
        </div>
      </div>
    </section>
  </div>
</template>

<style scoped lang="scss">
.graph-chat-page {
  display: flex;
  flex-direction: column;
  gap: 12px;
  overflow: hidden;
}

.context-panel {
  flex-shrink: 0;
  padding: 14px;
}

.panel-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  margin-bottom: 12px;

  h2 {
    margin: 0;
    font-size: 18px;
    line-height: 24px;
    letter-spacing: 0;
  }
}

.panel-actions {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  justify-content: flex-end;
  gap: 8px;
}

.subtle {
  color: #7b8494;
  font-size: 12px;
  line-height: 18px;
}

.context-grid {
  display: grid;
  grid-template-columns: minmax(220px, 1fr) minmax(180px, 0.8fr) minmax(180px, 0.8fr) minmax(220px, 1fr);
  gap: 12px;
}

.field {
  width: 100%;
}

.runtime {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 8px;
  align-content: start;
}

.runtime-row {
  min-height: 48px;
  border: 1px solid #e5e7eb;
  border-radius: 6px;
  padding: 7px 9px;
  background: #fafafa;

  span {
    display: block;
    color: #7b8494;
    font-size: 12px;
    margin-bottom: 4px;
  }

  strong {
    display: block;
    font-size: 13px;
    line-height: 18px;
    overflow-wrap: anywhere;
  }
}

.scenario-groups {
  display: flex;
  flex-direction: column;
  gap: 8px;
  margin-top: 12px;
}

.scenario-group {
  border: 1px solid #e5e7eb;
  border-left-width: 3px;
  border-radius: 6px;
  padding: 8px 10px;
  background: #fafbfc;
}

.group-head {
  display: flex;
  align-items: flex-start;
  gap: 8px;
  margin-bottom: 8px;
}

.group-icon {
  font-size: 16px;
  margin-top: 2px;
  flex-shrink: 0;
}

.group-title {
  display: flex;
  flex-direction: column;
  gap: 2px;

  strong {
    font-size: 13px;
    line-height: 18px;
  }
}

.group-desc {
  color: #7b8494;
  font-size: 12px;
  line-height: 16px;
}

.group-buttons {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
}

/* 五种主题色：左 border + 图标/标题色与 Element Plus 语义色一致 */
.theme-primary {
  border-left-color: #2f6fed;

  .group-icon,
  .group-title strong {
    color: #2f6fed;
  }
}

.theme-success {
  border-left-color: #11a36a;

  .group-icon,
  .group-title strong {
    color: #11a36a;
  }
}

.theme-info {
  border-left-color: #909399;

  .group-icon,
  .group-title strong {
    color: #606266;
  }
}

.theme-warning {
  border-left-color: #e6a23c;

  .group-icon,
  .group-title strong {
    color: #b88230;
  }
}

.theme-danger {
  border-left-color: #f56c6c;

  .group-icon,
  .group-title strong {
    color: #c45656;
  }
}

.workspace {
  flex: 1;
  min-height: 0;
}

.chat-panel {
  height: 100%;
  display: flex;
  flex-direction: column;
  overflow: hidden;
}

.messages {
  flex: 1;
  min-height: 0;
  overflow-y: auto;
  padding: 16px;
  background: #f6f8fb;
}

.message-turn {
  display: flex;
  gap: 10px;
  margin-bottom: 16px;
}

.message-turn.user {
  flex-direction: row-reverse;

  .bubble-wrap {
    align-items: flex-end;
  }

  .bubble {
    background: #2f6fed;
    color: #fff;
  }

  .turn-meta {
    justify-content: flex-end;
  }
}

.message-turn.system {
  .avatar {
    background: #11a36a;
  }

  .bubble {
    border-color: #bfe7d3;
    background: #f2fbf6;
  }
}

.avatar {
  width: 34px;
  height: 34px;
  border-radius: 50%;
  display: flex;
  align-items: center;
  justify-content: center;
  flex-shrink: 0;
  background: #1f2937;
  color: #fff;
  font-weight: 700;
  font-size: 12px;
}

.bubble-wrap {
  display: flex;
  flex-direction: column;
  max-width: min(860px, 86%);
}

.turn-meta {
  display: flex;
  gap: 8px;
  color: #8a94a6;
  font-size: 12px;
  margin-bottom: 4px;
}

.bubble {
  border: 1px solid #e4e7ed;
  border-radius: 8px;
  background: #fff;
  padding: 10px 12px;
  box-shadow: 0 2px 8px rgb(31 41 55 / 6%);
}

.message-text {
  white-space: pre-wrap;
  line-height: 1.6;
  overflow-wrap: anywhere;
}

.loading-line,
.result-line,
.result-tags,
.intent-strip,
.tool-row,
.action-main,
.action-actions {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
}

.spin {
  animation: spin 0.9s linear infinite;
}

@keyframes spin {
  to {
    transform: rotate(360deg);
  }
}

.graph-result {
  margin-top: 10px;
}

.result-tags,
.intent-strip {
  margin-bottom: 8px;
}

.detail-collapse {
  border-top: none;

  :deep(.el-collapse-item__header) {
    height: 34px;
    line-height: 34px;
    color: #4b5563;
    font-size: 13px;
    background: #f9fafb;
    border-radius: 6px;
    padding: 0 8px;
    margin-top: 6px;
  }

  :deep(.el-collapse-item__wrap) {
    border-bottom: none;
    background: transparent;
  }

  :deep(.el-collapse-item__content) {
    padding: 10px 4px 4px;
  }
}

.trace-list {
  padding-left: 2px;
}

.tool-row {
  padding: 8px 0;
  border-bottom: 1px solid #edf0f5;
  font-size: 13px;

  span:last-child {
    color: #606266;
  }
}

.action-row {
  border: 1px solid #e5e7eb;
  border-radius: 8px;
  padding: 10px;
  margin-bottom: 8px;
  background: #fff;
}

.action-summary {
  color: #606266;
  font-size: 13px;
  line-height: 20px;
  margin: 7px 0;
  overflow-wrap: anywhere;
}

pre {
  margin: 0;
  max-height: 280px;
  overflow: auto;
  padding: 10px;
  border-radius: 6px;
  background: #0f172a;
  color: #dbeafe;
  font-size: 12px;
  line-height: 1.5;
}

.composer {
  display: grid;
  grid-template-columns: minmax(0, 1fr) auto;
  gap: 10px;
  align-items: end;
  padding: 12px;
  border-top: 1px solid #e5e7eb;
  background: #fff;
}

@media (max-width: 1180px) {
  .context-grid {
    grid-template-columns: 1fr 1fr;
  }
}

@media (max-width: 760px) {
  .graph-chat-page {
    overflow: auto;
  }

  .context-grid {
    grid-template-columns: 1fr;
  }

  .bubble-wrap {
    max-width: 100%;
  }

  .composer {
    grid-template-columns: 1fr;
  }
}
</style>
