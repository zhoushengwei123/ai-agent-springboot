# Python 企业级 Agent 前端逐步实施文档

> 对应总设计：`docs/python/PYTHON_ENTERPRISE_AGENT_ARCHITECTURE.md`  
> 后端计划：`docs/python/PYTHON_ENTERPRISE_AGENT_BACKEND_IMPLEMENTATION.md`  
> 文档职责：只描述乘客端、客服工作台和管理后台的前端实现  
> 当前状态：未开始  
> 最后更新时间：2026-07-11  
> 状态维护要求：每完成一个步骤，必须在本文件更新状态、页面、接口、验收命令和真实结果

---

## 0. 前端技术基线

复用仓库现有前端技术栈：

```text
Vue 3
TypeScript
Vite
Vue Router
Pinia
Element Plus
Axios
ECharts / vue-echarts
Sass
```

新增建议依赖必须在实际实施时经过评审和锁版本：

```text
OpenAPI TypeScript Generator（生成API类型）
Vitest + Vue Test Utils（单元/组件测试）
Playwright（E2E）
DOMPurify（渲染模型Markdown/HTML时消毒）
```

交付三个前端工作域：

```text
乘客端
├── 手机号登录
├── Agent对话
├── 订单卡片和业务确认
├── 引用来源
├── 转人工
└── 会话/长期记忆管理

客服工作台
├── 待接入会话
├── 对话接管
├── 订单与乘客脱敏信息
├── 政策检索和引用
├── 动作申请
└── 会话总结

管理后台
├── 用户、角色、部门和数据范围
├── 场景、Agent、Prompt和Tool
├── 知识库、文档、OCR/索引任务
├── 审批中心
├── Token预算和应急额度
├── 审计
└── 系统监控
```

现有 `frontend/` 中的 Java 客服项目页面可以复用视觉和组件思路，但本计划针对新 Python Agent 后端；未完成新 API 契约适配、权限和验收前，一律不计为完成。

---

## 1. 状态维护协议（强制）

### 1.1 状态值

| 状态 | 含义 |
|---|---|
| `NOT_STARTED` | 尚未开始新系统实现 |
| `IN_PROGRESS` | 已开发但未完成接口、测试或验收 |
| `BLOCKED` | 被后端契约、设计资源或外部环境阻塞 |
| `COMPLETED` | 页面、权限、接口、测试、构建和验收全部完成 |

### 1.2 每次状态更新必须填写

```text
阶段编号：Fxx
原状态：
新状态：
更新时间：YYYY-MM-DD HH:mm
新增/修改页面：
新增/修改组件：
对接接口：
执行命令：
真实结果：
截图/录屏位置：
遗留问题：
下一步：
```

### 1.3 完成判定

- [ ] 页面和组件完成；
- [ ] TypeScript 无错误；
- [ ] API 类型来自已冻结契约，不使用大面积 `any`；
- [ ] Loading/Empty/Error/Unauthorized/Forbidden 状态齐全；
- [ ] 路由、按钮、数据字段权限验证通过；
- [ ] 关键组件测试和 E2E 通过；
- [ ] `npm run build` 真实通过；
- [ ] 至少完成桌面端验收，乘客端完成移动端验收；
- [ ] 更新本文件状态、命令、结果和变更记录。

禁止仅凭“页面能打开”标记完成。

---

## 2. 总进度表

| 阶段 | 主题 | 状态 | 后端依赖 | 完成日期 |
|---|---|---|---|---|
| F00 | 信息架构、原型和 API Mock | `NOT_STARTED` | B00 | - |
| F01 | 工程质量与 API Client | `NOT_STARTED` | B00-B01 | - |
| F02 | 登录、会话与前端权限 | `NOT_STARTED` | B04 | - |
| F03 | 基础布局、设计系统与全局状态 | `NOT_STARTED` | F01-F02 | - |
| F04 | 乘客端 Agent 对话与 SSE | `NOT_STARTED` | B05-B08 | - |
| F05 | 订单卡片、高危动作确认 | `NOT_STARTED` | B09 | - |
| F06 | 客服工作台与转人工 | `NOT_STARTED` | B09-B10 | - |
| F07 | 审批中心 | `NOT_STARTED` | B09 | - |
| F08 | 知识库、文档、OCR和增量更新 | `NOT_STARTED` | B12-B13 | - |
| F09 | 场景、Agent、Prompt和Tool配置 | `NOT_STARTED` | B14 | - |
| F10 | 用户、角色、部门和ACL管理 | `NOT_STARTED` | B04 | - |
| F11 | 短期会话与长期记忆管理 | `NOT_STARTED` | B10-B11 | - |
| F12 | Token、审计、评测和监控大盘 | `NOT_STARTED` | B07-B15 | - |
| F13 | 无障碍、安全、测试和部署 | `NOT_STARTED` | F00-F12/B16 | - |

当前总进度：`0 / 14`。

---

## 3. 路由与页面规划

```text
/login

/app/chat
/app/chat/:threadId
/app/orders
/app/memories

/service/conversations
/service/conversations/:id
/service/approvals

/admin/dashboard
/admin/users
/admin/roles
/admin/departments
/admin/scenes
/admin/scenes/:id
/admin/agents
/admin/prompts
/admin/tools
/admin/knowledge-bases
/admin/knowledge-bases/:id/documents
/admin/rag-jobs
/admin/token-usage
/admin/audit-events
/admin/system-health
```

路由 Meta 至少包含：

```ts
interface RoutePolicyMeta {
  requiresAuth: boolean
  requiredPermissions?: string[]
  requiredRoles?: string[]
  dataScope?: 'SELF' | 'DEPARTMENT' | 'CITY' | 'TENANT' | 'PLATFORM'
  title: string
}
```

前端权限只用于隐藏和改善体验，不能替代后端鉴权。

---

## 4. 分阶段逐步实现

### F00：信息架构、原型与 API Mock

状态：`NOT_STARTED`

实现步骤：

1. 画出乘客、客服、主管、知识管理员、租户管理员的任务流。
2. 完成登录、对话、订单动作、人工接管、审批、知识库、场景配置、Token和审计原型。
3. 定义全局导航、面包屑、状态颜色和风险等级。
4. 根据 B00 OpenAPI/Event Schema 建立 Mock 数据。
5. 对100MB上传、长回答、审批等待、OCR失败、Token超限设计异常状态。

验收：产品、前端、后端对页面和字段达成一致；Mock 能演示核心业务闭环。

---

### F01：工程质量与 API Client

状态：`NOT_STARTED`

实现步骤：

1. 整理现有 `frontend/`，分离 `passenger/service/admin/shared` 模块。
2. 配置 ESLint/Prettier、Vitest、Playwright 和 CI。
3. 从 OpenAPI 生成 TypeScript 类型和基础 Client。
4. Axios 拦截器处理 Token、Trace ID、统一错误和幂等键。
5. 定义分页、日期、金额、枚举、错误响应和权限指令。
6. 建立 Feature Flag 和环境配置，禁止在前端保存模型/API密钥。

验收命令：

```powershell
npm ci
npm run type-check
npm run test
npm run build
```

---

### F02：登录、会话与前端权限

状态：`NOT_STARTED`

实现步骤：

1. 接入 Keycloak OIDC Authorization Code + PKCE。
2. 乘客端实现手机号、短信验证码、倒计时和限频提示。
3. 管理端实现账号密码、MFA挑战和强制修改密码。
4. Token 放安全会话机制，避免长期明文持久化 Access Token。
5. 实现登录恢复、Refresh、登出、被禁用和会话撤销。
6. 路由守卫、菜单权限、按钮权限和字段脱敏展示。
7. `401` 自动重新认证，`403` 展示无权原因但不泄露资源存在性。

验收：伪造本地角色不能看到数据；Token过期和撤销可恢复；管理端无MFA不能执行高危操作。

---

### F03：基础布局、设计系统与全局状态

状态：`NOT_STARTED`

实现步骤：

1. 建立乘客移动端布局、客服宽屏布局和管理后台布局。
2. 统一颜色、间距、字体、表格、表单、抽屉、确认框和状态组件。
3. 建立 Auth/Tenant/Conversation/Approval/Knowledge/Scene/Budget Store。
4. 建立全局 Loading、Empty、Error、Offline、RateLimit 页面。
5. 实现 Trace ID 复制和错误反馈入口。
6. 支持中文、时区 `Asia/Shanghai` 和金额精度。

通用组件：

```text
AsyncState
PermissionGuard
RiskBadge
StatusTimeline
TraceIdLink
SensitiveText
CitationCard
ConfirmActionDialog
UploadTaskPanel
```

---

### F04：乘客端 Agent 对话与 SSE

状态：`NOT_STARTED`

实现步骤：

1. 创建/选择 Thread，发送 Query 时生成 `Idempotency-Key`。
2. 连接 SSE，处理 queued/running/token/tool/interrupt/completed/failed。
3. 支持断线重连和 `Last-Event-ID`，禁止重复拼接 Token。
4. 展示当前场景、正在检索/查询订单/等待审批等阶段。
5. 支持取消 Run、重新发送、复制回答和反馈。
6. Markdown/HTML严格消毒；外链标记并二次确认。
7. 展示知识引用的标题、版本、页码和章节。
8. 支持移动端键盘、滚动、长回答和弱网。

验收场景：

```text
普通问答
RAG带引用
订单查询
SSE中断重连
模型Fallback
Token限额降级
安全拒绝
服务繁忙排队
```

---

### F05：订单卡片与高危动作确认

状态：`NOT_STARTED`

实现步骤：

1. 订单卡片只显示后端授权并脱敏后的字段。
2. 改签/退款展示动作内容、金额、规则依据、风险和影响。
3. 高危动作确认前触发再次验证；前端不自行判断审批是否可跳过。
4. 展示 `PENDING_APPROVAL/APPROVED/REJECTED/EXPIRED/EXECUTING/UNKNOWN/COMPLETED`。
5. `UNKNOWN` 状态禁止重复点击，通过 action ID查询结果。
6. 防重复提交、页面刷新后恢复 pending action。

验收：双击、刷新、重连不会重复退款/改签；订单状态变化时提示重新确认。

---

### F06：客服工作台与转人工

状态：`NOT_STARTED`

实现步骤：

1. 会话队列按租户/城市/部门和权限过滤。
2. 展示用户消息、Agent轨迹摘要、订单、意图、风险和政策引用。
3. 客服领取/释放/转派会话，处理并发领取冲突。
4. 人工接管后 Agent停止自动回复，但允许作为 Copilot 给建议。
5. 敏感字段按权限脱敏，查看完整字段需要二次授权和审计。
6. 结束会话时生成可编辑总结和未解决事项。

验收：无权客服看不到会话；两个客服不能同时成功领取；接管后 Agent不抢答。

---

### F07：审批中心

状态：`NOT_STARTED`

实现步骤：

1. 待办、已办、过期、拒绝列表及筛选。
2. 审批详情展示原始用户意图、订单快照、规则、金额、Agent建议和差异。
3. 审批人填写原因，必要时 MFA。
4. 审批后展示重新校验、Tool执行和最终状态。
5. 支持批量查看，不默认允许批量批准高危动作。
6. 展示 policy/version/trace/action ID，便于审计。

验收：无权限、过期、订单已变化、重复审批和审批后执行失败均有明确页面状态。

---

### F08：知识库、文档、OCR与增量更新

状态：`NOT_STARTED`

实现步骤：

1. 创建知识库，配置租户、城市、角色、用户 ACL 和数据密级。
2. MinIO 分片上传，支持断点、进度、取消和100MB限制。
3. 文件进入任务状态时间线：验证、解析、OCR、切片、Embedding、索引、验证、发布。
4. 展示 OCR 置信度、表格预览、警告和失败原因。
5. 文档新版本构建完成后由审核人发布，旧版本在切换前持续可用。
6. 支持重新解析、重新Embedding、撤销发布和删除工作流。
7. 展示 Chunk 预览、页码、元数据和检索调试结果；不允许前端直接写 Qdrant。

验收：刷新后任务进度可恢复；低置信度不能误显示为已发布；ACL变更即时影响检索权限。

---

### F09：场景、Agent、Prompt与Tool配置

状态：`NOT_STARTED`

实现步骤：

1. 场景列表和 `DRAFT/REVIEWING/PUBLISHED/RETIRED` 工作流。
2. 配置 Intent、Worker Agent、知识库、Tool、模型和预算。
3. Prompt编辑器保存版本、变量、Diff和回滚；敏感值不能写进Prompt。
4. Tool只允许选择后端已注册版本，展示权限、风险、超时和审批规则。
5. 图形化展示 Supervisor 到 Worker 的路由，但提交结构化配置，不允许任意执行代码。
6. 发布前运行静态校验和测试用例；审批后灰度发布。
7. Run详情能回溯 scene/prompt/tool/policy/model版本。

验收：后台新增业务场景无需改前端代码；未经审核不能发布；修改已发布版本会创建新版本。

---

### F10：用户、角色、部门与 ACL 管理

状态：`NOT_STARTED`

实现步骤：

1. 用户启停、会话撤销、MFA状态和角色分配。
2. 部门、城市、运营公司层级和数据范围配置。
3. 角色权限矩阵，明确 API、Tool、知识库和审批权限。
4. 文档/知识库 ACL 编辑器，展示继承和冲突。
5. 高风险权限变更二次确认并记录理由。
6. Break-glass申请、时效、审批和使用记录。

验收：前端显示结果与后端 OPA 决策一致；权限变化后旧菜单、缓存和数据立即失效。

---

### F11：短期会话与长期记忆管理

状态：`NOT_STARTED`

实现步骤：

1. 会话历史列表、搜索、删除和跨设备继续。
2. 展示会话摘要、当前主题和结构化槽位，但不暴露内部系统Prompt。
3. 用户查看长期记忆的类型、内容、来源、有效期和同意范围。
4. 支持更正、删除和取消个性化同意。
5. 删除进入工作流并展示 MySQL/Qdrant/缓存清理进度。
6. 客服只在权限和业务需要范围内查看长期记忆。

验收：用户删除后不可继续召回；未授权客服看不到记忆；模型猜测不以事实样式展示。

---

### F12：Token、审计、评测与监控大盘

状态：`NOT_STARTED`

实现步骤：

1. Token大盘展示今日/本月、GLM/Qwen、租户、场景、节点和成本。
2. 固定展示 1.4亿、1.7亿、2亿、2.2亿、2.4亿阈值。
3. 2亿触发应急额度时展示原因、时间、触发人/系统和剩余额度。
4. 2.4亿硬停止时展示受影响业务和豁免核心链路。
5. 审计查询支持权限、登录、Tool、审批、知识发布、场景发布和break-glass。
6. 评测页展示 RAG Recall、引用、Agent成功率、转人工率和重复动作拦截。
7. 系统页展示 API、Kafka、MySQL、Redis、Qdrant、MinIO和Provider健康。

验收：普通管理员不能修改硬上限；审计内容默认脱敏；大盘数字能与MySQL Usage Ledger对账。

---

### F13：无障碍、安全、测试与部署

状态：`NOT_STARTED`

实现步骤：

1. 乘客端完成响应式布局、键盘操作、焦点、ARIA、对比度和屏幕阅读器检查。
2. 模型Markdown、引用HTML和文件名经过XSS处理；配置CSP。
3. 防止Token、手机号、证件、Prompt和内部Trace进入浏览器日志。
4. 单元测试覆盖Store、权限守卫、SSE reducer、上传状态机和金额展示。
5. Playwright覆盖登录、问答、订单审批、转人工、知识上传和权限拒绝。
6. 构建静态资源，Nginx配置缓存、压缩、history fallback和安全响应头。
7. 两服务器部署后完成弱网、刷新、过期Token和人工恢复验收。

最终命令：

```powershell
npm ci
npm run type-check
npm run test
npm run test:e2e
npm run build
```

上线门槛：所有命令真实通过；关键E2E通过；无阻断级XSS/越权；移动端和客服宽屏完成业务验收。

---

## 5. 前端接口状态矩阵

| 前端模块 | Mock | 后端联调 | 权限验收 | E2E | 当前状态 |
|---|---|---|---|---|---|
| 登录 | 未开始 | 未开始 | 未开始 | 未开始 | `NOT_STARTED` |
| Agent对话/SSE | 未开始 | 未开始 | 未开始 | 未开始 | `NOT_STARTED` |
| 订单动作 | 未开始 | 未开始 | 未开始 | 未开始 | `NOT_STARTED` |
| 客服工作台 | 未开始 | 未开始 | 未开始 | 未开始 | `NOT_STARTED` |
| 审批中心 | 未开始 | 未开始 | 未开始 | 未开始 | `NOT_STARTED` |
| 知识库/RAG | 未开始 | 未开始 | 未开始 | 未开始 | `NOT_STARTED` |
| 场景配置 | 未开始 | 未开始 | 未开始 | 未开始 | `NOT_STARTED` |
| 权限管理 | 未开始 | 未开始 | 未开始 | 未开始 | `NOT_STARTED` |
| 记忆管理 | 未开始 | 未开始 | 未开始 | 未开始 | `NOT_STARTED` |
| Token/审计/监控 | 未开始 | 未开始 | 未开始 | 未开始 | `NOT_STARTED` |

---

## 6. 阶段状态更新记录

> 初始无新系统实现记录。后续只追加，不覆盖历史。

| 时间 | 阶段 | 状态变化 | 真实验收摘要 | 负责人 |
|---|---|---|---|---|
| 2026-07-11 | 全部 | 初始化为 `NOT_STARTED` | 已确认复用Vue3技术栈，仅完成实施文档，尚未适配Python后端 | - |
