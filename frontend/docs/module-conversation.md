# 会话工作台模块设计

> 本批交付的核心页面：会话工作台（`views/conversation/`）。
> 本文档说明页面结构、组件拆分理由、三阶段咬合点的可视化设计、交互细节。

---

## 1. 页面整体结构

会话工作台是经典的**左右分栏**客服工作台布局：

```text
┌─────────────────────────────────────────────────────────────┐
│  顶栏（AppHeader）：折叠按钮 + 页面标题 + 租户切换器          │
├──────────────────┬──────────────────────────────────────────┤
│  会话列表（左）   │  会话详情（右）                            │
│  32% 宽          │  68% 宽                                   │
│                  │                                            │
│  [新建会话]按钮   │  会话元信息条：                            │
│  筛选：状态/风险/ │   状态/意图/风险/情绪 标签                  │
│        意图      │   渠道 + 客户ID                            │
│  ─────────────   │  ──────────────────────────────────────   │
│  会话行1 (高风险) │                                            │
│  会话行2 (选中)   │  消息流（MessageBubble）                   │
│  会话行3         │   客户消息靠左灰底                          │
│  ...             │   客服消息靠右蓝底                          │
│                  │   每条消息下方：意图/风险标签（咬合点）       │
│  ─────────────   │  ──────────────────────────────────────   │
│  分页器          │  发消息框：                                │
│                  │   [模拟客户发言] [发送（客服）]             │
└──────────────────┴──────────────────────────────────────────┘
```

文件构成：

```text
views/conversation/
├── ConversationWorkspace.vue          容器页（左右栏联动）
├── ConversationList.vue               左栏（列表 + 筛选 + 新建入口）
├── ConversationDetail.vue             右栏（元信息 + 消息流 + 发消息）
└── components/
    ├── MessageBubble.vue              单条消息气泡
    ├── IntentBadge.vue                意图/风险/状态徽章
    └── NewConversationDialog.vue      新建会话对话框
```

---

## 2. 组件拆分理由

### 2.1 为什么用 `ConversationWorkspace` 作容器

左右两栏需要**联动**：左栏选中会话 -> 右栏加载详情；右栏发消息 -> 左栏刷新（看意图回写）。
如果让 List 和 Detail 直接互相引用，会形成紧耦合。用一个容器页持有"当前选中会话"状态，作为两栏的桥梁，职责清晰：

- `ConversationWorkspace`：持有 `selected`，监听租户切换清空选中。
- `ConversationList`：只管"展示列表 + emit select"，不关心详情。
- `ConversationDetail`：只管"展示详情 + 发消息 + emit messageSent"，不关心列表。

### 2.2 为什么把 `IntentBadge` 独立成组件

会话列表行、会话详情元信息条、消息气泡下方**三处**都要展示"意图/风险/状态"标签。如果不抽组件，三处都要重复写 `INTENT_META[code].label` 查表逻辑。抽成 `<IntentBadge kind="intent" :value="code" />` 后，统一收口。

### 2.3 为什么把 `NewConversationDialog` 独立成组件

新建会话涉及"远程搜索客户 + 表单校验 + 提交"，逻辑较重。独立成对话框组件，让 `ConversationList` 只负责触发（`newDialogVisible = true`），不把表单逻辑塞进列表组件。

---

## 3. 三阶段咬合点的可视化设计（核心）

这是整个工作台的设计意图：**让后端三阶段的协作关系在前端可见**。

### 3.1 咬合点 1：发消息 -> 自动意图识别（阶段1 → 阶段2）

后端事实：`POST /foundation/messages` 内部自动调用 `IntentAnalysisService.analyzeMessageAndPersist`，把意图/情绪/风险写回 `cs_message` 和 `cs_conversation`。

前端如何让它可见：

```text
用户在发消息框输入 "你们再不处理我投诉到 12315"
  ↓ 点击"模拟客户发言"
  ↓ POST /messages (senderType:CUSTOMER)
  ↓ refreshConversationMeta()  重新拉会话详情
  ↓ emit('messageSent')
  ↓ 父组件 ConversationList.refresh()  重新拉列表
  ↓
结果可见：
  1. 消息流里这条消息下方出现 [投诉举报][高风险] 标签  ← MessageBubble 的 badges 区
  2. 会话详情元信息条的 riskLevel 变红 [高风险]        ← ConversationDetail 的 meta-bar
  3. 左列表这行变成浅红底高亮                         ← ConversationList 的 .risk 样式
  4. 左列表这行的意图标签从 [物流] 变成 [投诉举报]      ← 列表 item-badges
```

这条交互链路完整演示了"阶段1写消息 → 阶段2自动识别 → 数据回流到 UI"。

### 3.2 咬合点 2：会话 -> 知识库问答（阶段1 → 阶段3）

后端事实：`POST /rag/chat` 的 `conversationId` 来自阶段 1 创建的会话，答案写回会话。

这一咬合点在第 2 批 RAG 调试台实现时会接入会话工作台（详情页加"知识库问答"入口）。当前工作台已为它预留了 `conversationId` 上下文。

### 3.3 高风险可视化

```ts
// ConversationList.vue
function isHighRisk(c: CsConversation): boolean {
  return c.riskLevel === 'HIGH' || c.riskLevel === 'CRITICAL'
}
```

风险 HIGH/CRITICAL 的会话行用 `background: #fef0f0`（浅红）高亮，引导客服优先处理。这对应后端"高风险必须人工接管/升级"的业务规则。

---

## 4. 交互细节

### 4.1 发消息的两个按钮（教学设计）

发消息框有两个按钮：

| 按钮 | 动作 | 用途 |
|---|---|---|
| **发送（客服）** | `senderType=AGENT` | 客服正常回复客户 |
| **模拟客户发言** | `senderType=CUSTOMER` | 演示用：模拟客户说话，触发意图识别回写 |

为什么有"模拟客户发言"：当前没有真实客户端聊天窗，要让客服后台能看到"用户消息进来 → 意图自动识别"的效果，需要一个入口模拟客户发言。快捷键 `Ctrl+Enter`。

### 4.2 远程搜索客户

`NewConversationDialog` 里客户下拉用 `el-select` 的 `remote` + `remote-method`：

```ts
async function searchCustomers(keyword = '') {
  const res = await pageCustomers({ tenantId, keyword, pageNo: 1, pageSize: 20 })
  customerOptions.value = res.records
}
```

避免一次性拉全量客户（种子数据有 5000 条），输入关键词才搜。

### 4.3 消息流自动滚到底

`ConversationDetail` 加载详情后调 `scrollToBottom()`，让最新消息可见：

```ts
async function scrollToBottom() {
  await nextTick()
  if (messageBoxRef.value) {
    messageBoxRef.value.scrollTop = messageBoxRef.value.scrollHeight
  }
}
```

### 4.4 多租户隔离的级联清空

切换租户时（`AppHeader` 触发）：

```ts
function onTenantChange(tenantId) {
  tenantStore.setCurrentTenant(tenantId)
  conversationStore.reset()           // 清空当前会话上下文
}
```

`ConversationList` 和 `ConversationWorkspace` 都 `watch(tenantStore.currentTenantId)`：
- 列表：清空筛选条件，回到第一页，重新加载。
- 工作台：清空 `selected`，右栏回到"请选择会话"占位。

**杜绝租户 A 的会话在租户 B 下展示的越权隐患。**

### 4.5 空状态与加载态

- 列表无数据：`<el-empty description="暂无会话" />`。
- 详情未选会话：`<el-empty description="请从左侧选择一个会话" />`。
- 加载中：`v-loading` 遮罩。

---

## 5. 数据流总览

```text
                    ┌──────────────────────────┐
                    │  tenantStore (全局租户)    │
                    │  currentTenantId          │
                    └─────────────┬────────────┘
                                  │ 所有接口都带这个 tenantId
                                  ▼
  ┌─────────────────────────────────────────────────────────┐
  │              ConversationWorkspace (容器)                │
  │              selected: CsConversation                    │
  └──────┬───────────────────────────────────┬──────────────┘
         │ select(conv)                       │ conversation
         ▼                                    ▼
  ┌──────────────────┐                ┌────────────────────┐
  │ ConversationList │                │ ConversationDetail │
  │  pageConversations│               │  getConversationDetail│
  │  createConversation│              │  addMessage         │
  └────────┬─────────┘                └─────────┬──────────┘
           │                                    │ messageSent
           │  refresh()  ◄──────────────────────┘
           │  (发消息后刷新，看意图/风险回写)
           ▼
       后端 /api/v1/cs/foundation/*
```

---

## 6. 验证清单（自测）

完成本模块后，可用以下场景验证：

1. **租户切换**：切换租户，会话列表重新加载，右栏清空。
2. **筛选**：选"风险=HIGH"，列表只剩高风险会话。
3. **新建会话**：选客户 + 填消息 -> 创建成功 -> 自动选中并加载详情。
4. **咬合点验证**：在工作台发"我要投诉到 12315"（模拟客户），看：
   - 消息气泡下方出现 `[投诉举报][高风险]`。
   - 会话元信息条 riskLevel 变红。
   - 左列表该行变浅红底，意图变 COMPLAINT。
5. **高风险高亮**：风险 HIGH 的会话行有浅红底。
6. **分页**：翻页能加载不同数据。
7. **空状态**：清空筛选无数据时显示空状态。

> 注：场景 4 依赖后端 `addMessage` 内部自动触发意图识别的真实行为，需后端正常运行才能验证。
