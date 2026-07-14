# 工单分流 / 审批中心 / Agent 对话 模块设计

> 本文档说明阶段 5（工单自动分流）、阶段 5.6（人工审批）、阶段 5.7（统一 Agent 对话）
> 三个后端能力对应的前端页面设计。
>
> 这三个页面让客服平台从"被动记录"升级到"自动分流 + 人工审批闭环 + Agent 自主执行"。

---

## 1. 三个页面与后端能力对应

| 前端页面 | 路由 | 后端接口前缀 | 后端阶段 |
|---|---|---|---|
| 工单看板 | `/ticket` | `/api/v1/cs/tickets` + `/foundation/tickets` | 阶段 5 |
| 审批中心 | `/approval` | `/api/v1/cs/pending-actions` | 阶段 5.6 |
| Agent 对话 | `/agent-chat` | `/api/v1/cs/agent` | 阶段 5.7 |

---

## 2. 工单看板 (`views/ticket/TicketWorkspace.vue`)

### 2.1 接口组合（两个 Controller 配合）

工单功能由**两个 Controller 协作**：
- **列表**用阶段1的 `GET /foundation/tickets`（只读分页）——因为分流 Controller 没提供 list 端点。
- **分流和详情**用阶段5的 `/tickets/route`、`/tickets/route-open`、`/tickets/{id}`。

前端把这两个数据源组合在同一页面：左列表来自 foundation，右详情来自 ticket 聚合接口。

### 2.2 工单聚合详情的三个维度

`GET /tickets/{id}` 返回 `TicketDetail`，含三个维度的完整生命周期数据：

```text
工单 #TK-xxx
├── assignments（分配历史）：每次分配/转单/升级的记录
│   ├── AUTO_ROUTED 队列#11 → 客服#6  （自动分流）
│   └── ESCALATION  队列#11 → 客服#9  （升级主管）
├── slas（SLA 时效）：首次响应/解决/升级的时效追踪
│   ├── FIRST_RESPONSE  RUNNING  截止 2026-07-02 22:00
│   └── RESOLUTION      BREACHED 超时 35 分钟
└── events（事件流）：所有状态变更的审计流水
    ├── ASSIGNED   OPEN → ASSIGNED  系统
    └── ROUTING_SKIPPED                  AI
```

这三个维度让工单的"生命周期可审计"在 UI 上完整可见。

### 2.3 分流操作

- **单个分流**：`POST /tickets/route`，已分配的工单需勾选"重新分流"（forceReroute=true）。
- **批量分流**：`POST /tickets/route-open`，一次性把所有 OPEN 工单按规则分配。返回 scanned/routed/skipped/failed 统计。

---

## 3. 审批中心 (`views/approval/ApprovalCenterView.vue`)

### 3.1 业务背景

这是 Human-in-the-loop 的核心页面。当 Agent 提议的动作被判为高风险（金额≥500 元），不会立即执行，而是落一条 `pending_action` 等待人工审批。

### 3.2 四种操作及其触发条件

| 操作 | 接口 | 适用场景 | 必填参数 |
|---|---|---|---|
| **用户确认** | `POST /{id}/confirm` | 低风险动作（用户自助） | confirmToken（防重放） |
| **主管审批** | `POST /{id}/approve` | 高风险动作（主管） | supervisorId |
| **拒绝** | `POST /{id}/reject` | 不批准 | reason |
| **取消** | `POST /{id}/cancel` | 撤回 | 无必填 |

只有 `approvalStatus === 'PENDING'` 的动作才显示操作按钮；其它状态只读。

### 3.3 详情展示

详情页展示三块：
- **基本信息**：动作类型/风险等级/是否需审批/关联会话工单/过期时间。
- **请求载荷**：Agent 提议时的原始参数（JSON，如订单号、金额）——这是"Agent 想做什么"的证据。
- **响应载荷**：执行后的业务结果（如生成的售后单号）——执行成功才有。
- **审计流水**：CREATED → APPROVAL_REQUESTED → APPROVED → EXECUTED 的完整链路。

### 3.4 过期扫描

`POST /expire-overdue` 批量把超时仍 PENDING 的动作标记为 EXPIRED。这是定时任务的手动触发版。

### 3.5 与 Agent 对话的联动

Agent 对话（chat-with-actions 模式）提议的高风险动作会出现在这里的列表里。所以这两个页面是配合使用的：**Agent 提议 → 审批中心处理**。

---

## 4. 统一 Agent 对话 (`views/agent/CustomerAgentChatView.vue`)

### 4.1 三种执行模式

页面支持切换三种后端模式，对应阶段演进：

| 模式 | 接口 | 后端实现 | 特点 |
|---|---|---|---|
| 4.5 if/else 路由 | `/agent/chat` | 手写路由编排 | 最稳定，按意图分流到 RAG/工具/转人工 |
| 5.5 Tool Calling | `/agent/chat-tool-calling` | Spring AI ToolCallingAdvisor | 模型自主决定调哪个工具，自动循环 |
| 5.6 带动作提议 | `/agent/chat-with-actions` | 5.5 + 动作提议 | 模型可提议创建售后/发券，高风险进审批 |

### 4.2 响应展示（折叠区设计）

每条 Agent 回复下方有可折叠的详情区，展示完整 Agent 决策过程：

```text
Agent: "当前问题需要人工客服继续处理，系统已生成待跟进工单..."
  ▸ 意图与路由
     [未识别] [无风险] [中性] [转人工队列]  置信度 35%
     路由决策：UNSUPPORTED  [需转人工]
  ▸ 自动工单
     TK-AGENT-1-20260702222003222 (ID #3015)
  ▸ 提议动作（chat-with-actions 模式才有）
     创建售后单  [待审批] [需审批]
     "高风险大额退款测试"
     去「审批中心」处理
```

这让 Agent 的"思考过程"完全透明：意图识别、路由决策、工具调用、RAG 引用、动作提议、自动建单——每一环都可视化。

### 4.3 多轮对话

首次发送后，响应返回的 `conversationId` 会被记录，后续消息带上这个 ID 形成多轮上下文。"新会话"按钮清空 conversationId 重新开始。

### 4.4 依赖说明

**这组接口依赖后端配置 LLM API Key**。已验证后端 LLM 配置正常（测试调用返回了完整的 Agent 响应）。如果后端未配 Key，调用会返回 500，前端会弹"网络错误"提示。

---

## 5. 端到端验证结果（已用后端真实接口验证）

### 5.1 工单接口

```text
GET /foundation/tickets?tenantId=1
  → total: 614 条工单
  → 字段 ticketStatus/priority/riskLevel/escalated 全部正常返回
```

### 5.2 审批接口

```text
GET /pending-actions?tenantId=1
  → 返回真实待审批动作
  → actionType: CREATE_AFTER_SALES, riskLevel: HIGH, requiresApproval: true
  → approvalReason: "高风险大额退款测试"
```

### 5.3 Agent 对话接口

```text
POST /agent/chat {"tenantId":1,"customerId":1,"messageText":"what time is it"}
  → answer: "当前问题需要人工客服继续处理..."
  → intent: UNKNOWN, routeDecision: UNSUPPORTED, handoffRequired: true
  → ticketNo: TK-AGENT-1-20260702222003222（自动建单）
  → conversationId/userMessageId/aiMessageId（写回会话）
```

---

## 6. 发现的后端问题（前端已适配）

1. **审批接口时间格式不统一**：`PendingActionItem.expiresAt/createdAt` 返回 ISO 格式（`2026-07-02T11:07:24.603315`），而其它接口是 `yyyy-MM-dd HH:mm:ss`。前端 `formatDateTime` 原样显示，不影响功能。建议后端给审批 DTO 补 `@JsonFormat`。

2. **工单无 list 端点**：分流 Controller 没提供工单列表接口，前端复用阶段1的 `/foundation/tickets`。如果需要按分配状态/SLA 状态等分流专属维度过滤，需要后端补接口。

3. **工单无 resolve/close 操作**：后端只实现了分流（route/route-open），手动 resolve/close/assign 接口未实现。前端工单看板只展示"分流"操作，不展示这些（避免调到不存在的接口）。
