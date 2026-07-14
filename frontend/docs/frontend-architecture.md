# 前端架构说明

> 智能客服 Agent 平台前端工程（`frontend/`）的架构、设计取舍与运行机制。
> 配套阅读：`api-contract.md`（接口契约）、`module-conversation.md`（会话模块设计）。

---

## 1. 技术栈总览

| 类别 | 选型 | 版本 | 选用理由 |
|---|---|---|---|
| 框架 | Vue 3 | 3.5.x | `<script setup>` + Composition API，TypeScript 友好 |
| 语言 | TypeScript | 5.6.x | strict 模式，类型安全是生产级硬要求 |
| 构建 | Vite | 5.4.x | 开发启动快，dev-server 反向代理解决跨域 |
| UI | Element Plus | 2.8.x | 客服后台需要的表格/表单/对话框/分页全覆盖 |
| 路由 | Vue Router | 4.4.x | SPA 路由，懒加载 |
| 状态 | Pinia | 2.2.x | 组合式 API，比 Vuex 简洁；支持持久化 |
| HTTP | axios | 1.7.x | 拦截器成熟，统一错误处理 |
| 图表 | vue-echarts + ECharts | 7.x / 5.5.x | 为阶段 13 质检指标预留，仪表盘已用上 |

**按需引入**：通过 `unplugin-auto-import` + `unplugin-vue-components` 实现 Element Plus 组件和 API 的自动按需注册，无需手动 import `<el-table>`、`ElMessage` 等。

---

## 2. 工程位置与跨域方案（关键决策）

### 2.1 为什么放在 `frontend/` 子目录

后端项目根目录已有 `src/`（Java 源码）、`docs/`、`config/` 等。把前端放在 `frontend/` 子目录，做到：

- 前后端代码物理隔离，互不污染（不往 Java 的 `src/` 塞前端文件）。
- 同一仓库方便联调，`git` 一次提交覆盖前后端联动改动。
- 独立的 `package.json`，前端依赖不混入 Java 构建链路。

### 2.2 跨域：为什么用 Vite 代理而不是后端加 CORS

经探查后端配置，结论：

```text
后端 (McpCorsConfig) 只对 /mcp 端点放开 CORS，
业务接口 /api/** 没有任何全局 CORS 配置。
```

如果前端直接用 `http://localhost:8081` 调 `/api`，浏览器会因跨域拦截。两个方案对比：

| 方案 | 改动 | 优缺点 |
|---|---|---|
| **Vite dev-server 代理（选用）** | 零后端改动 | 前端代码 baseURL 写 `/api`，由 Vite 转发到 8081。浏览器看到同源请求，不触发跨域。符合"不污染后端"原则 |
| 后端新增 `/api/**` 的 CORS 配置 | 改 Java 代码 | 需要给所有 Controller 加 CORS，且生产仍需 nginx 处理。当前后端是学习型项目，不想动它的鉴权/CORS 边界 |

**`vite.config.ts` 代理配置**：

```ts
server: {
  proxy: {
    '/api': { target: 'http://localhost:8081', changeOrigin: true },
    '/mcp': { target: 'http://localhost:8081', changeOrigin: true },
  },
}
```

**生产部署**：由 nginx 做同样的 `location /api { proxy_pass http://backend:8081; }`，前端代码无需改动。

---

## 3. 目录结构与分层

```
frontend/src/
├── api/              ← HTTP 访问层（axios 封装 + 各模块接口函数）
│   ├── request.ts       ★ axios 实例 + 拦截器（核心基础设施）
│   ├── foundation.ts    阶段1：租户/客户/会话/消息/工单
│   ├── intent.ts        阶段2：意图识别
│   └── rag.ts           阶段3：知识库 RAG
├── types/            ← TypeScript 类型（与后端 DTO 一一对应）
│   ├── common.ts        PageResponse / ErrorResponse
│   ├── foundation.ts    CsConversation / CsMessage / ...
│   ├── intent.ts        IntentAnalysisResponse / ...
│   └── rag.ts           CustomerRagChatResponse / Citation / ...
├── constants/        ← 业务枚举（含中文标签和颜色元数据）
│   └── enums.ts         IntentCode / RiskLevel / ... + META 表
├── store/            ← Pinia 状态
│   ├── tenant.ts        当前租户（持久化）
│   └── conversation.ts  当前会话上下文
├── composables/      ← 组合式函数
│   └── useEnumMeta.ts   枚举 -> 中文标签的查表 hook
├── utils/            ← 工具函数
│   └── format.ts        时间/耗时格式化
├── layout/           ← 全局布局
│   ├── AppLayout.vue    侧边栏 + 顶栏 + 内容区
│   ├── AppSidebar.vue   导航菜单
│   └── AppHeader.vue    租户切换器
├── router/           ← 路由
│   └── index.ts         路由表 + 守卫
├── styles/           ← 全局样式
├── views/            ← 页面
│   ├── dashboard/       总览看板（ECharts）
│   ├── conversation/    ★ 会话工作台（核心）
│   └── placeholder/     占位页
└── main.ts           ← 应用入口
```

### 3.1 分层原则

- **`api/` 层**：只管"怎么发请求、怎么处理 HTTP 层错误"，不包含业务逻辑。每个函数对应一个后端接口，入参/出参都有 TS 类型。
- **`types/` 层**：纯类型定义，与后端 record 字段一一对应。任何 API 返回值都有类型，禁止 `any`。
- **`store/` 层**：跨页面共享的全局状态（当前租户、当前会话）。页面私有状态用 `ref` 即可，不进 store。
- **`views/` 层**：页面组件，可以调 `api/`、读 `store/`、用 `composables/`。

数据流：`页面 → api 函数 → axios(request.ts) → 后端`。响应在 `request.ts` 拦截器统一剥壳和处理错误。

---

## 4. axios 封装思路（`api/request.ts`）

### 4.1 后端响应结构特点（必须理解）

经核对后端代码，后端响应是**不对称**的：

```text
成功（2xx）：Controller 直接返回业务对象，没有统一壳。
            例：GET /tenants 直接返回 CsTenant[]，没有 {code,data} 包装。
失败（4xx/5xx）：GlobalExceptionHandler 统一返回 ErrorResponse。
            { timestamp, status, error, message }
```

所以前端拦截器必须分别处理：

```ts
// 成功：直接返回业务数据（剥掉 axios 的 response 包装）
(response) => response.data

// 失败：从 ErrorResponse 取 message 弹窗，并 reject
(error) => {
  const respData = error?.response?.data
  if (isErrorResponse(respData)) {
    displayMessage = respData.message   // 后端业务错误信息
  } else if (error.code === 'ECONNABORTED') {
    displayMessage = '请求超时，请检查后端服务是否启动'
  }
  ElMessage.error(displayMessage)
  return Promise.reject(error)
}
```

### 4.2 超时设置

统一 `timeout: 30000`（30 秒）。原因：RAG 问答接口涉及向量化 + 检索 + 可能调模型，耗时较长，不能像普通 CRUD 那样设 5 秒。

### 4.3 便捷封装 `request<T>`

业务层写起来像普通 async 函数，泛型自动推断返回类型：

```ts
export function listActiveTenants(): Promise<CsTenant[]> {
  return request<CsTenant[]>({ url: '/v1/cs/foundation/tenants', method: 'get' })
}
```

---

## 5. 多租户设计（核心硬标准）

后端所有 `/api/v1/cs/*` 接口都强制带 `tenantId`（多租户隔离硬标准，见后端 `AGENTS.md` 1.12）。前端的对应设计：

### 5.1 全局租户 Store（`store/tenant.ts`）

- `currentTenantId` 持久化到 `localStorage`（刷新不丢）。
- 应用启动时（路由守卫里）自动调 `loadTenants()` 拉取可选租户。
- 首次进入若未选租户，自动选第一个，避免用户卡在"请选租户"。
- 切换租户时，触发会话上下文 `reset()`，**杜绝跨租户串数据**。

### 5.2 租户切换的级联清空

`AppHeader.vue` 里切换租户：

```ts
function onTenantChange(tenantId: number) {
  tenantStore.setCurrentTenant(tenantId)
  conversationStore.reset()   // 清空当前会话，防止租户 A 的会话在租户 B 下展示
}
```

`ConversationList` 和 `ConversationWorkspace` 都 `watch(tenantStore.currentTenantId)`，租户变化时重新加载/清空。

### 5.3 所有接口从 store 取 tenantId

业务组件绝不硬编码 `tenantId`，统一从 `tenantStore.currentTenantId` 取。这是多租户隔离在前端的落地。

---

## 6. 路由设计（`router/index.ts`）

### 6.1 布局父路由

```text
/ (AppLayout)
├── /dashboard        总览看板
├── /conversation     会话工作台 ★
├── /intent           意图识别（占位，第3批）
├── /knowledge        知识库（占位，第2批）
├── /rag              RAG 调试（占位，第2批）
└── /ticket           工单看板（占位，第3批）
```

未来阶段（知识库/RAG/工单/质检）的路由**已预先登记**，指向占位页，随后端推进逐步替换为真实页面。这样侧边栏导航从一开始就是完整的，不会后期大改。

### 6.2 路由守卫

`beforeEach` 里确保进入业务页前租户列表已加载：

```ts
if (tenantStore.tenants.length === 0 && !tenantStore.loading) {
  await tenantStore.loadTenants()   // 失败由 axios 拦截器弹错，不阻塞导航
}
```

### 6.3 懒加载

所有页面 `() => import(...)`，减小首屏体积。Element Plus、echarts、vue-vendor 分三个 chunk 单独打包。

---

## 7. 枚举与标签系统（`constants/enums.ts`）

后端的 `intentCode`、`riskLevel`、`sentiment` 等字段都是**普通字符串**，没有 Java enum，取值散落在 `RuleBasedIntentRouter` 里。前端的做法：

```ts
// 1. union type（编译期检查拼写）
export type IntentCode = 'LOGISTICS' | 'REFUND' | ... | 'UNKNOWN'

// 2. 元数据表（中文标签 + Element Plus 标签颜色）
export const INTENT_META: Record<IntentCode, IntentMeta> = {
  LOGISTICS: { label: '物流查询', tagType: 'primary', business: '电商售后' },
  REFUND:    { label: '退款退货', tagType: 'warning', business: '电商售后' },
  ...
}
```

组件里通过 `useEnumMeta()` hook 查表：

```ts
const { intentTag, riskTag } = useEnumMeta()
intentTag('REFUND')  // { label: '退款退货', type: 'warning' }
```

这样枚举值集中维护，组件代码里不会出现魔法字符串。

---

## 8. 三阶段咬合关系的前端体现

这是整个前端的核心设计意图（详见 `module-conversation.md`）：

```text
阶段1 会话底座 ──addMessage()──> 阶段2 意图识别（自动）
                                    │
                                    ▼ 写回 conversation.currentIntent / riskLevel
                                    │
                    阶段3 RAG（若意图=知识咨询）
```

前端如何让这条链路**可见**：

- **消息气泡下方**展示该消息被识别出的 `intentCode` / `riskLevel` 标签（`MessageBubble.vue`）。
- **会话列表**每行展示会话级的 `currentIntent` / `riskLevel` / `sentiment`（`ConversationList.vue`）。
- **发消息后**自动刷新列表，让客服看到分类变化（`onMessageSent` -> `listRef.refresh()`）。
- **高风险行**用浅红底高亮，引导优先处理。

---

## 9. 开发与构建

### 9.1 启动开发

```bash
cd frontend
npm install
npm run dev      # 启动在 http://localhost:5173
```

前提：后端 Spring Boot 已在 `http://localhost:8081` 启动（否则接口会报"无法连接后端"）。

### 9.2 类型检查与构建

```bash
npm run type-check   # 只做 TS 类型检查
npm run build        # 类型检查 + 生产构建到 dist/
```

### 9.3 生产部署

构建产物在 `frontend/dist/`，由 nginx 托管并反向代理 `/api` 到后端。

---

## 10. 后续扩展位

本批交付了骨架 + 阶段 1-3 的全部四个业务页面（会话工作台、意图识别调试台、知识库管理、RAG 调试台）。后续随后端阶段推进如何接入：

| 后端阶段 | 模块 | 接入点 |
|---|---|---|
| 阶段 4 电商售后 Agent | 售后业务工具 + 退款 Workflow | 新增 `views/after-sales/`，调后端新接口 |
| 阶段 5 工单自动分流 | 工单看板（Kanban） | 路由 `/ticket` 当前指向占位页，替换为 `views/ticket/`，调 `api/foundation.ts`(pageTickets) |
| 阶段 6+ Copilot / 质检 | 指标看板 | 图表用已就绪的 ECharts |

**已完成的页面**（路由均已真实化，不再是占位）：

| 路由 | 页面 | 状态 | 后端阶段 |
|---|---|---|---|
| `/conversation` | 会话工作台 | ✅ 已实现 | 阶段 1/2 |
| `/intent` | 意图识别调试台 | ✅ 已实现 | 阶段 2 |
| `/knowledge` | 知识库管理 | ✅ 已实现 | 阶段 3 |
| `/rag` | RAG 调试台 | ✅ 已实现 | 阶段 3 |
| `/ticket` | 工单看板 | ✅ 已实现 | 阶段 5 工单分流 |
| `/approval` | 审批中心 | ✅ 已实现 | 阶段 5.6 人工审批 |
| `/agent-chat` | Agent 对话 | ✅ 已实现 | 阶段 5.7（依赖 LLM） |
| `/dashboard` | 总览看板 | ✅ 已实现 | — |

**未实现的后端能力**（前端暂无对应页面）：
- Copilot（后端未实现）
- 质检/指标（后端未实现）
- 电商售后 Agent 的退款闭环前端页面（后端已实现 `/retail/*`，前端待对接，可作为下一批）

类型层（`types/`）和 API 层（`api/`）已覆盖阶段 1-5.7 的全部 DTO，后续阶段新增页面可直接复用既有分层结构。
