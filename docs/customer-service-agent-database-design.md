# 智能客服 Agent 平台数据库设计（SQL 已落地版）

> 文档状态：SQL 已落地版  
> 当前范围：数据库设计 + PostgreSQL/pgvector 建表 SQL 已入库，阶段 1 基础接口、阶段 2 意图路由、阶段 3 客服 RAG、阶段 4 电商售后 Agent Java 接入已完成  
> 对应总规划：`docs/customer-service-agent-productization-plan.md`  
> 目标：先把商用级数据模型定稳，并作为后续业务开发、接口设计、种子数据生成的结构基线

---

## 1. 数据库设计硬性原则

本项目后续所有产品化开发必须先遵守数据库设计原则，再写业务代码。

核心原则：

```text
1. SQL 先行，代码后置。
2. 多租户先行，不能后补。
3. 状态机先行，不能只有 happy path。
4. 审计先行，高风险动作必须可追踪。
5. 注释先行，所有表和字段必须有注释。
6. 数据规模先行，不能用几条 demo 数据验证功能。
```

为什么 SQL 必须先定：

```text
数据库模型决定业务边界、状态流转、审计能力、多租户隔离、索引路径和后续接口设计。
如果先写 Java，再回头补 SQL，很容易出现：
1. 表结构跟业务流程不匹配。
2. tenant_id 后补困难。
3. 工单、审批、动作、日志之间缺少关联。
4. 状态字段混乱。
5. 大量 Service 代码返工。
```

---

## 2. 命名规范

### 2.1 表命名

产品化客服表统一使用 `cs_` 前缀：

```text
cs_tenant
cs_customer
cs_conversation
cs_ticket
cs_business_action
```

原因：

```text
1. 和现有学习阶段表区分，例如 agent_run、knowledge_chunk、rag_chunk。
2. 后续可以逐步迁移，不破坏学习阶段代码。
3. 一眼能看出这是 Customer Service 产品化域。
```

### 2.2 字段命名

统一使用 snake_case：

```text
tenant_id
customer_id
conversation_id
ticket_status
created_at
updated_at
```

禁止：

```text
data1
data2
flag
extra
info
remark1
```

如果确实需要扩展字段，使用：

```text
metadata JSONB
```

并在字段注释里说明允许保存哪些 key。

---

## 3. 通用字段规范

### 3.1 所有业务表必须包含的字段

除纯关联表外，所有产品化业务表默认包含：

```sql
id BIGSERIAL PRIMARY KEY
tenant_id BIGINT NOT NULL
created_at TIMESTAMP NOT NULL DEFAULT NOW()
updated_at TIMESTAMP NOT NULL DEFAULT NOW()
created_by BIGINT
updated_by BIGINT
trace_id VARCHAR(128)
```

字段含义：

| 字段 | 含义 |
|---|---|
| `id` | 数据库主键，只做内部关联，不暴露为业务编号 |
| `tenant_id` | 租户 ID，所有查询必须带租户条件 |
| `created_at` | 记录创建时间 |
| `updated_at` | 记录最后更新时间 |
| `created_by` | 创建人 ID，可以是客服、管理员、系统用户 |
| `updated_by` | 最后更新人 ID |
| `trace_id` | 链路追踪 ID，用于把会话、工具调用、工作流、工单事件串起来 |

### 3.2 业务编号字段

核心业务表必须有业务编号：

```text
ticket_no
conversation_no
action_no
appointment_no
claim_no
refund_no
```

唯一约束必须带 `tenant_id`：

```sql
UNIQUE (tenant_id, ticket_no)
```

原因：

```text
业务编号在租户内唯一即可。
不能假设不同租户不会出现相同订单号、工单号、预约号。
```

### 3.3 状态字段

所有状态字段必须：

```text
1. 使用 varchar，不直接用 int 魔法值。
2. 在字段注释里列出枚举值。
3. 在文档里说明状态流转。
4. 必要时增加状态变更事件表。
```

示例：

```text
ticket_status:
OPEN / ASSIGNED / PENDING_CUSTOMER / PENDING_INTERNAL / RESOLVED / CLOSED / CANCELLED
```

### 3.4 JSONB 字段

允许使用 JSONB，但必须克制。

适合 JSONB 的场景：

```text
1. 第三方渠道原始 payload。
2. LLM 分析结果的明细。
3. RAG citation 的结构化快照。
4. 行业扩展字段。
5. 工具调用原始请求/响应摘要。
```

不适合 JSONB 的场景：

```text
1. 核心状态。
2. 核心外键。
3. 高频查询字段。
4. 权限判断字段。
5. 多租户隔离字段。
```

---

## 4. 多租户隔离设计

### 4.1 租户隔离策略

本项目采用：

```text
共享数据库 + 共享表 + tenant_id 行级隔离
```

暂不采用：

```text
每租户独立库
每租户独立 schema
```

原因：

```text
1. 学习和中小规模 SaaS 更适合共享表。
2. 便于本地开发和统一查询。
3. 后续可以通过 tenant_id 做权限、索引、审计和数据导出。
```

### 4.2 查询约束

所有产品化查询必须带：

```sql
WHERE tenant_id = :tenantId
```

禁止：

```sql
SELECT * FROM cs_ticket WHERE ticket_no = :ticketNo;
```

必须写成：

```sql
SELECT * FROM cs_ticket WHERE tenant_id = :tenantId AND ticket_no = :ticketNo;
```

### 4.3 索引约束

所有业务索引优先带 `tenant_id`：

```sql
CREATE INDEX idx_cs_ticket_tenant_status ON cs_ticket(tenant_id, ticket_status);
CREATE INDEX idx_cs_ticket_tenant_queue ON cs_ticket(tenant_id, assigned_queue_id, ticket_status);
CREATE UNIQUE INDEX uk_cs_ticket_tenant_no ON cs_ticket(tenant_id, ticket_no);
```

### 4.4 数据生成约束

种子数据必须包含多个租户：

```text
tenant_demo_retail
tenant_demo_healthcare
tenant_demo_finance
tenant_demo_government
tenant_demo_saas
```

每个租户的数据必须能验证：

```text
1. 同业务编号跨租户不冲突。
2. 查询不能串租户。
3. RAG 检索只返回当前租户知识库。
4. 工单、审批、动作、质检都在租户内闭环。
```

---

## 5. 表分组总览

### 5.1 平台基础域

| 表 | 职责 |
|---|---|
| `cs_tenant` | 租户主表 |
| `cs_user` | 平台用户、客服、管理员 |
| `cs_role` | 角色 |
| `cs_permission` | 权限点 |
| `cs_user_role` | 用户角色关联 |
| `cs_channel_account` | 渠道账号，例如 Web、App、微信、邮件 |

### 5.2 客户与会话域

| 表 | 职责 |
|---|---|
| `cs_customer` | 客户主档 |
| `cs_customer_identity` | 客户多身份绑定，例如手机号、会员号、OpenId |
| `cs_conversation` | 一次客服会话 |
| `cs_message` | 会话消息 |
| `cs_message_citation` | AI 回复引用来源 |
| `cs_conversation_summary` | 会话摘要 |

### 5.3 工单域

| 表 | 职责 |
|---|---|
| `cs_ticket` | 工单主表 |
| `cs_ticket_message` | 工单内消息 |
| `cs_ticket_event` | 工单事件流 |
| `cs_ticket_assignment` | 工单分配记录 |
| `cs_ticket_sla` | 工单 SLA 记录 |
| `cs_support_queue` | 客服队列/技能组 |

### 5.4 Agent 运行与审计域

| 表 | 职责 |
|---|---|
| `cs_agent_run` | 一次 Agent 运行主账 |
| `cs_agent_step` | Agent 步骤明细 |
| `cs_tool_call_log` | 工具调用日志 |
| `cs_business_action` | 业务动作主表 |
| `cs_pending_action` | 待审批动作 |
| `cs_action_audit` | 动作审计日志 |

说明：

```text
现有 agent_run、tool_call_log、pending_action 可以保留作为学习阶段表。
产品化阶段建议新建 cs_* 表，避免历史结构限制后续多租户和行业能力。
```

### 5.5 知识库与 RAG 域

| 表 | 职责 |
|---|---|
| `cs_knowledge_space` | 知识库空间 |
| `cs_knowledge_document` | 文档主表 |
| `cs_knowledge_document_version` | 文档版本 |
| `cs_knowledge_chunk` | chunk 主表 |
| `cs_knowledge_chunk_embedding` | chunk 向量表 |
| `cs_knowledge_retrieval_log` | 检索日志 |

### 5.6 风险、质检、主动服务域

| 表 | 职责 |
|---|---|
| `cs_risk_event` | 风险事件 |
| `cs_quality_check_run` | 质检任务 |
| `cs_quality_check_item` | 质检明细 |
| `cs_agent_performance_daily` | 客服绩效日统计 |
| `cs_knowledge_gap` | 知识库缺口 |
| `cs_proactive_rule` | 主动服务规则 |
| `cs_proactive_event` | 主动服务触发事件 |
| `cs_notification_task` | 通知任务 |
| `cs_notification_log` | 通知发送日志 |

### 5.7 10 大行业功能域

| 功能域 | 表前缀 |
|---|---|
| 电商售后 | `cs_retail_*` |
| 工单自动分流 | 使用 `cs_ticket_*`、`cs_support_queue` |
| 客服 Copilot | `cs_copilot_*` |
| 投诉与舆情升级 | `cs_risk_*`、`cs_complaint_*` |
| 预约 / 改约 / 取消 | `cs_appointment_*` |
| 金融 / 保险进度查询 | `cs_finance_*`、`cs_insurance_*` |
| SaaS / IT 故障排查 | `cs_saas_*`、`cs_incident_*` |
| 政务 / 政策咨询 | `cs_gov_*`、`cs_policy_*` |
| 主动服务提醒 | `cs_proactive_*`、`cs_notification_*` |
| 质检与客服绩效分析 | `cs_quality_*`、`cs_agent_performance_*` |

---

## 6. 复核结论：当前设计与 SQL 落地状态

结论：

```text
当前版本已经从蓝图升级为第一版 PostgreSQL/pgvector 建表基线。
基础域和 10 大行业功能域均已生成 SQL，并已写入正式 ai_agent 数据库。
这版 SQL 的目标是先稳定核心业务边界、状态字段、关联关系、多租户隔离、审计链路和索引路径。
```

本次已落地的 SQL 文件：

```text
1. docs/sql/customer-service-schema.sql
   - 平台基础域
   - 客户与会话域
   - 工单域
   - Agent 运行与业务动作域
   - 知识库与 RAG 域
   - 风险、主动服务、质检基础域

2. docs/sql/customer-service-industry-schema.sql
   - 电商售后
   - 工单自动分流
   - 客服 Copilot
   - 投诉与舆情升级
   - 预约 / 改约 / 取消
   - 金融 / 保险进度查询
   - SaaS / IT 故障排查
   - 政务 / 政策咨询
   - 主动服务提醒
   - 质检与客服绩效分析扩展
```

正式库验收结果：

```text
数据库：ai_agent
cs_ 业务表总数：73
表注释覆盖：73 / 73
字段注释缺失：0
RAG 向量索引：idx_cs_chunk_embedding_hnsw 已存在
```

当前版本仍然有边界：

```text
1. 建表 SQL 和第一版大规模种子数据均已完成并写入正式库 ai_agent。
2. 当前还没有 Java 业务代码接入这些 cs_ 表，不接 Controller / Service / Mapper。
3. 行业表字段已经按商用场景预留，但后续开发时仍允许通过兼容迁移脚本增量扩展。
4. 多租户隔离当前以 tenant_id + 唯一约束 + 查询索引为基础，后续如需更强隔离可引入 PostgreSQL RLS。
```

后续执行顺序：

```text
1. 为基础域编写 Java Entity / Mapper / Service。
2. 先打通租户、客户、会话、消息、工单查询接口。
3. 再按电商售后 -> 工单分流 -> Copilot 的顺序先打通第一批业务闭环。
4. 每个阶段继续遵守“代码注释 + 总结文档 + 阅读指南 + 接口示例”的交付标准。
```

---

## 7. 平台基础域设计

### 7.1 `cs_tenant`

职责：

```text
租户主表，表示一个企业客户或一个独立业务组织。
```

核心字段：

| 字段 | 含义 |
|---|---|
| `id` | 租户主键 |
| `tenant_code` | 租户编码，系统内唯一 |
| `tenant_name` | 租户名称 |
| `tenant_status` | ACTIVE / SUSPENDED / CLOSED |
| `industry_type` | 行业类型，例如 RETAIL / FINANCE / GOV / SAAS |
| `contact_name` | 租户联系人 |
| `contact_email` | 联系邮箱 |
| `contact_phone_masked` | 脱敏联系电话 |
| `created_at` | 创建时间 |
| `updated_at` | 更新时间 |

关键约束：

```sql
UNIQUE (tenant_code)
```

### 7.2 `cs_user`

职责：

```text
平台用户表，包括客服、主管、管理员、系统机器人账号。
```

核心字段：

| 字段 | 含义 |
|---|---|
| `id` | 用户主键 |
| `tenant_id` | 所属租户 |
| `user_no` | 租户内用户编号 |
| `username` | 登录名 |
| `display_name` | 展示名 |
| `user_type` | ADMIN / AGENT / SUPERVISOR / SYSTEM |
| `user_status` | ACTIVE / DISABLED / LOCKED |
| `email` | 邮箱 |
| `phone_masked` | 脱敏手机号 |
| `last_login_at` | 最后登录时间 |

关键约束：

```sql
UNIQUE (tenant_id, user_no)
UNIQUE (tenant_id, username)
```

### 7.3 `cs_role`

职责：

```text
角色表，例如租户管理员、客服、主管、质检员、只读审计员。
```

核心字段：

| 字段 | 含义 |
|---|---|
| `id` | 角色主键 |
| `tenant_id` | 所属租户 |
| `role_code` | 租户内角色编码 |
| `role_name` | 角色名称 |
| `role_type` | SYSTEM / CUSTOM |
| `role_status` | ACTIVE / DISABLED |
| `description` | 角色说明 |

关键约束：

```sql
UNIQUE (tenant_id, role_code)
```

### 7.4 `cs_permission`

职责：

```text
权限点表，定义系统可授权的操作，例如查看工单、审批退款、管理知识库。
```

核心字段：

| 字段 | 含义 |
|---|---|
| `id` | 权限主键 |
| `permission_code` | 权限编码，全局唯一 |
| `permission_name` | 权限名称 |
| `permission_group` | 权限分组 |
| `permission_status` | ACTIVE / DISABLED |
| `description` | 权限说明 |

关键约束：

```sql
UNIQUE (permission_code)
```

### 7.5 `cs_user_role`

职责：

```text
用户角色关联表，用于一个用户拥有多个角色。
```

核心字段：

| 字段 | 含义 |
|---|---|
| `id` | 关联主键 |
| `tenant_id` | 所属租户 |
| `user_id` | 用户 ID |
| `role_id` | 角色 ID |
| `assigned_by` | 授权人 |
| `assigned_at` | 授权时间 |

关键约束：

```sql
UNIQUE (tenant_id, user_id, role_id)
```

### 7.6 `cs_role_permission`

职责：

```text
角色权限关联表，用于定义某个角色拥有的权限点。
```

核心字段：

| 字段 | 含义 |
|---|---|
| `id` | 关联主键 |
| `tenant_id` | 所属租户 |
| `role_id` | 角色 ID |
| `permission_id` | 权限 ID |
| `assigned_by` | 授权人 |
| `assigned_at` | 授权时间 |

关键约束：

```sql
UNIQUE (tenant_id, role_id, permission_id)
```

### 7.7 `cs_channel_account`

职责：

```text
记录租户接入的客服渠道，例如 Web、App、微信、邮件、API。
```

核心字段：

| 字段 | 含义 |
|---|---|
| `id` | 渠道账号主键 |
| `tenant_id` | 所属租户 |
| `channel_code` | 渠道编码 |
| `channel_type` | WEB / APP / WECHAT / EMAIL / PHONE / API |
| `channel_name` | 渠道名称 |
| `channel_status` | ACTIVE / DISABLED |
| `config_json` | 渠道配置，敏感字段不直接明文存储 |

---

## 8. 客户与会话域设计

### 8.1 `cs_customer`

职责：

```text
客户主档，一名终端客户在某个租户下只有一条主记录。
```

核心字段：

| 字段 | 含义 |
|---|---|
| `id` | 客户主键 |
| `tenant_id` | 所属租户 |
| `customer_no` | 租户内客户编号 |
| `customer_name` | 客户名称或昵称 |
| `customer_level` | NORMAL / VIP / BLACKLIST / INTERNAL |
| `customer_status` | ACTIVE / DISABLED |
| `phone_masked` | 脱敏手机号 |
| `email_masked` | 脱敏邮箱 |
| `metadata` | 行业扩展属性 |

关键约束：

```sql
UNIQUE (tenant_id, customer_no)
```

### 8.2 `cs_customer_identity`

职责：

```text
客户身份绑定表，用于把手机号、会员号、OpenId、邮箱、外部系统 ID 归并到同一个客户。
```

核心字段：

| 字段 | 含义 |
|---|---|
| `id` | 身份主键 |
| `tenant_id` | 所属租户 |
| `customer_id` | 客户 ID |
| `identity_type` | PHONE / EMAIL / MEMBER_NO / OPEN_ID / EXTERNAL_ID |
| `identity_value_hash` | 身份值哈希，用于匹配 |
| `identity_value_masked` | 脱敏展示值 |
| `verified` | 是否已验证 |

关键约束：

```sql
UNIQUE (tenant_id, identity_type, identity_value_hash)
```

### 8.3 `cs_conversation`

职责：

```text
一次客服会话主表。无论会话来自 Web、App、微信还是 API，都统一落在这里。
```

核心字段：

| 字段 | 含义 |
|---|---|
| `id` | 会话主键 |
| `tenant_id` | 所属租户 |
| `conversation_no` | 租户内会话编号 |
| `customer_id` | 客户 ID |
| `channel_account_id` | 渠道账号 ID |
| `channel_type` | WEB / APP / WECHAT / EMAIL / PHONE / API |
| `conversation_status` | OPEN / BOT_HANDLING / HUMAN_HANDLING / RESOLVED / CLOSED |
| `current_intent` | 当前意图 |
| `sentiment` | POSITIVE / NEUTRAL / NEGATIVE / ANGRY |
| `risk_level` | NONE / LOW / MEDIUM / HIGH / CRITICAL |
| `assigned_queue_id` | 当前人工队列 |
| `assigned_agent_id` | 当前客服 |
| `last_message_at` | 最后一条消息时间 |
| `first_response_at` | 首次响应时间，用于客服指标 |
| `resolved_at` | 会话解决时间 |
| `closed_at` | 会话关闭时间 |

关键索引：

```sql
INDEX (tenant_id, conversation_status, last_message_at)
INDEX (tenant_id, customer_id, created_at)
INDEX (tenant_id, assigned_agent_id, conversation_status)
```

### 8.4 `cs_message`

职责：

```text
客服会话消息表，保存用户、AI、人工客服、系统事件消息。
```

核心字段：

| 字段 | 含义 |
|---|---|
| `id` | 消息主键 |
| `tenant_id` | 所属租户 |
| `conversation_id` | 会话 ID |
| `sender_type` | CUSTOMER / AI / AGENT / SYSTEM |
| `sender_id` | 发送者 ID |
| `message_type` | TEXT / IMAGE / FILE / EVENT / FORM |
| `content_text` | 文本内容 |
| `content_json` | 富内容 JSON |
| `llm_generated` | 是否由 LLM 生成 |
| `risk_level` | 消息级风险等级 |
| `intent_code` | 消息级意图识别结果 |
| `metadata` | 渠道 payload、附件摘要、模型分析结果等 |
| `created_at` | 消息创建时间 |

关键索引：

```sql
INDEX (tenant_id, conversation_id, created_at)
```

### 8.5 `cs_message_citation`

职责：

```text
AI 回复引用来源表，用于记录答案来自哪份知识库文档、哪个 chunk、哪一页。
```

核心字段：

| 字段 | 含义 |
|---|---|
| `id` | 引用主键 |
| `tenant_id` | 所属租户 |
| `message_id` | AI 消息 ID |
| `knowledge_space_id` | 知识库空间 ID |
| `document_id` | 文档 ID |
| `document_version_id` | 文档版本 ID |
| `chunk_id` | chunk ID |
| `page_start` | 起始页 |
| `page_end` | 结束页 |
| `score` | 召回分数 |
| `citation_text` | 引用片段 |
| `retrieval_query_id` | 关联检索日志 queryId |

### 8.6 `cs_conversation_summary`

职责：

```text
会话摘要表，用于保存 AI 或人工生成的阶段性总结，服务 Copilot、转人工、质检和复盘。
```

核心字段：

| 字段 | 含义 |
|---|---|
| `id` | 摘要主键 |
| `tenant_id` | 所属租户 |
| `conversation_id` | 会话 ID |
| `summary_type` | AUTO / MANUAL / HANDOFF / CLOSING |
| `summary_text` | 摘要正文 |
| `key_intents` | 关键意图 JSON |
| `risk_summary` | 风险摘要 |
| `created_by_type` | AI / AGENT / SYSTEM |
| `created_by` | 创建人 ID |

---

## 9. 工单域设计

### 9.1 `cs_support_queue`

职责：

```text
客服队列/技能组，例如售后组、投诉组、技术支持组、金融业务组。
```

核心字段：

| 字段 | 含义 |
|---|---|
| `id` | 队列主键 |
| `tenant_id` | 所属租户 |
| `queue_code` | 队列编码 |
| `queue_name` | 队列名称 |
| `queue_type` | AFTER_SALES / COMPLAINT / TECH_SUPPORT / FINANCE / GOV |
| `queue_status` | ACTIVE / DISABLED |
| `sla_minutes` | 默认 SLA 分钟数 |
| `max_concurrent_tickets` | 队列最大并发工单数 |
| `business_hours_json` | 工作时间配置 |

### 9.2 `cs_ticket`

职责：

```text
工单主表，承接无法一次性自动解决或需要持续跟进的问题。
```

核心字段：

| 字段 | 含义 |
|---|---|
| `id` | 工单主键 |
| `tenant_id` | 所属租户 |
| `ticket_no` | 租户内工单号 |
| `customer_id` | 客户 ID |
| `conversation_id` | 来源会话 |
| `ticket_type` | REFUND / LOGISTICS / COMPLAINT / APPOINTMENT / CLAIM / TECH_SUPPORT / POLICY |
| `ticket_status` | OPEN / ASSIGNED / PENDING_CUSTOMER / PENDING_INTERNAL / RESOLVED / CLOSED / CANCELLED |
| `priority` | LOW / NORMAL / HIGH / URGENT |
| `risk_level` | NONE / LOW / MEDIUM / HIGH / CRITICAL |
| `sentiment` | POSITIVE / NEUTRAL / NEGATIVE / ANGRY |
| `assigned_queue_id` | 分配队列 |
| `assigned_agent_id` | 分配客服 |
| `title` | 工单标题 |
| `description` | 工单描述 |
| `sla_due_at` | SLA 截止时间 |
| `first_response_due_at` | 首响 SLA 截止时间 |
| `first_response_at` | 实际首次响应时间 |
| `escalated` | 是否已升级 |
| `escalated_at` | 升级时间 |
| `resolved_at` | 解决时间 |
| `closed_at` | 关闭时间 |

关键索引：

```sql
UNIQUE (tenant_id, ticket_no)
INDEX (tenant_id, ticket_status, priority)
INDEX (tenant_id, assigned_queue_id, ticket_status)
INDEX (tenant_id, customer_id, created_at)
INDEX (tenant_id, risk_level, created_at)
```

### 9.3 `cs_ticket_message`

职责：

```text
工单消息表，保存工单处理过程中的内部备注、客户回复、客服回复和系统通知。
```

核心字段：

| 字段 | 含义 |
|---|---|
| `id` | 工单消息主键 |
| `tenant_id` | 所属租户 |
| `ticket_id` | 工单 ID |
| `message_id` | 如果来自会话消息，则关联 cs_message.id |
| `sender_type` | CUSTOMER / AGENT / AI / SYSTEM |
| `sender_id` | 发送者 ID |
| `visibility` | PUBLIC / INTERNAL |
| `content_text` | 消息文本 |
| `content_json` | 富内容 JSON |
| `created_at` | 创建时间 |

关键索引：

```sql
INDEX (tenant_id, ticket_id, created_at)
```

### 9.4 `cs_ticket_event`

职责：

```text
工单事件流，记录工单从创建到关闭的所有状态变化和关键动作。
```

核心字段：

| 字段 | 含义 |
|---|---|
| `id` | 事件主键 |
| `tenant_id` | 所属租户 |
| `ticket_id` | 工单 ID |
| `event_type` | CREATED / ASSIGNED / STATUS_CHANGED / COMMENTED / ACTION_LINKED / ESCALATED / RESOLVED / CLOSED |
| `from_status` | 变更前状态 |
| `to_status` | 变更后状态 |
| `operator_type` | CUSTOMER / AI / AGENT / SUPERVISOR / SYSTEM |
| `operator_id` | 操作人 ID |
| `event_summary` | 事件摘要 |
| `event_payload` | 事件 JSON 快照 |
| `created_at` | 事件时间 |

### 9.5 `cs_ticket_assignment`

职责：

```text
工单分配记录表，记录工单每次被分配、转派、升级的过程。
```

核心字段：

| 字段 | 含义 |
|---|---|
| `id` | 分配记录主键 |
| `tenant_id` | 所属租户 |
| `ticket_id` | 工单 ID |
| `from_queue_id` | 原队列 |
| `to_queue_id` | 新队列 |
| `from_agent_id` | 原客服 |
| `to_agent_id` | 新客服 |
| `assignment_type` | AUTO_ROUTED / MANUAL_ASSIGN / ESCALATION / TRANSFER |
| `assignment_reason` | 分配原因 |
| `assigned_by` | 分配人 |
| `assigned_at` | 分配时间 |

### 9.6 `cs_ticket_sla`

职责：

```text
工单 SLA 表，记录首响、解决、升级等 SLA 是否超时。
```

核心字段：

| 字段 | 含义 |
|---|---|
| `id` | SLA 主键 |
| `tenant_id` | 所属租户 |
| `ticket_id` | 工单 ID |
| `sla_type` | FIRST_RESPONSE / RESOLUTION / ESCALATION |
| `sla_status` | RUNNING / MET / BREACHED / CANCELLED |
| `due_at` | 截止时间 |
| `met_at` | 达成时间 |
| `breached_at` | 超时时间 |
| `breach_minutes` | 超时分钟数 |

---

## 10. Agent 运行与业务动作域设计

### 10.1 `cs_agent_run`

职责：

```text
产品化 Agent 运行主账，关联会话、工单、业务动作和 trace。
```

核心字段：

| 字段 | 含义 |
|---|---|
| `id` | 运行主键 |
| `tenant_id` | 所属租户 |
| `run_no` | 租户内运行编号 |
| `conversation_id` | 会话 ID |
| `ticket_id` | 工单 ID |
| `run_type` | CHAT / WORKFLOW / COPILOT / QUALITY_CHECK / PROACTIVE |
| `run_status` | RUNNING / BLOCKED / DONE / FAILED / CANCELLED |
| `stop_reason` | FINAL_ANSWER / TOOL_ERROR / HUMAN_APPROVAL / MAX_ITERATIONS / POLICY_BLOCK |
| `input_summary` | 输入摘要 |
| `output_summary` | 输出摘要 |
| `messages_snapshot` | 消息快照 |
| `workflow_checkpoint_id` | 工作流 checkpoint 标识 |
| `error_message` | 失败原因 |
| `started_at` | 开始时间 |
| `finished_at` | 结束时间 |

### 10.2 `cs_agent_step`

职责：

```text
Agent 步骤明细表，记录一次 run 中的 thought、tool_call、observation、final answer 等步骤。
```

核心字段：

| 字段 | 含义 |
|---|---|
| `id` | 步骤主键 |
| `tenant_id` | 所属租户 |
| `agent_run_id` | Agent Run ID |
| `step_no` | 步骤序号 |
| `step_type` | THOUGHT / TOOL_CALL / TOOL_RESULT / FINAL / ERROR |
| `tool_name` | 工具名称 |
| `tool_call_id` | 模型 tool_call_id |
| `input_json` | 输入 JSON |
| `output_json` | 输出 JSON |
| `step_status` | RUNNING / SUCCEEDED / FAILED / BLOCKED |
| `latency_ms` | 步骤耗时 |
| `error_message` | 错误信息 |

### 10.3 `cs_tool_call_log`

职责：

```text
工具调用日志表，记录 Agent 或 Workflow 调用外部/内部工具的完整审计信息。
```

核心字段：

| 字段 | 含义 |
|---|---|
| `id` | 工具调用主键 |
| `tenant_id` | 所属租户 |
| `agent_run_id` | Agent Run ID |
| `business_action_id` | 关联业务动作 |
| `tool_name` | 工具名称 |
| `tool_type` | QUERY / ACTION / MCP / INTERNAL |
| `risk_level` | 工具风险等级 |
| `request_json` | 请求 JSON |
| `response_json` | 响应 JSON |
| `tool_status` | SUCCEEDED / FAILED / BLOCKED / TIMEOUT |
| `latency_ms` | 调用耗时 |
| `error_message` | 错误信息 |

### 10.4 `cs_business_action`

职责：

```text
业务动作主表，记录退款、发票补开、发券、预约、理赔提交、通知发送等动作。
```

核心字段：

| 字段 | 含义 |
|---|---|
| `id` | 动作主键 |
| `tenant_id` | 所属租户 |
| `action_no` | 租户内动作编号 |
| `conversation_id` | 来源会话 |
| `ticket_id` | 关联工单 |
| `agent_run_id` | 触发动作的 Agent Run |
| `action_type` | REFUND / RETURN_REQUEST / COUPON_ISSUE / APPOINTMENT_CANCEL / CLAIM_SUBMIT / NOTIFICATION_SEND |
| `action_status` | DRAFT / PENDING_APPROVAL / APPROVED / EXECUTING / SUCCEEDED / FAILED / REJECTED / CANCELLED |
| `risk_level` | NONE / LOW / MEDIUM / HIGH / CRITICAL |
| `requires_approval` | 是否需要人工审批 |
| `request_payload` | 动作请求快照 |
| `response_payload` | 动作响应快照 |
| `error_message` | 失败原因 |

### 10.5 `cs_pending_action`

职责：

```text
待审批动作表，承接 Human-in-the-loop。
```

核心字段：

| 字段 | 含义 |
|---|---|
| `id` | 待审批主键 |
| `tenant_id` | 所属租户 |
| `business_action_id` | 业务动作 ID |
| `agent_run_id` | Agent Run ID |
| `approval_status` | PENDING / APPROVED / REJECTED / EXPIRED / CANCELLED |
| `approval_reason` | 需要审批的原因 |
| `requested_by` | 发起人 |
| `approved_by` | 审批人 |
| `approved_at` | 审批时间 |
| `expires_at` | 过期时间 |

### 10.6 `cs_action_audit`

职责：

```text
业务动作审计表，记录业务动作从创建、审批、执行到失败/成功的全过程。
```

核心字段：

| 字段 | 含义 |
|---|---|
| `id` | 审计主键 |
| `tenant_id` | 所属租户 |
| `business_action_id` | 业务动作 ID |
| `audit_type` | CREATED / APPROVAL_REQUESTED / APPROVED / REJECTED / EXECUTED / FAILED / CANCELLED |
| `operator_type` | AI / AGENT / SUPERVISOR / SYSTEM |
| `operator_id` | 操作人 |
| `audit_summary` | 审计摘要 |
| `audit_payload` | 审计 JSON 快照 |
| `created_at` | 审计时间 |

---

## 11. 知识库与 RAG 域设计

### 11.1 `cs_knowledge_space`

职责：

```text
知识库空间，例如售后政策库、政务政策库、产品文档库、保险理赔库。
```

核心字段：

| 字段 | 含义 |
|---|---|
| `id` | 知识库空间主键 |
| `tenant_id` | 所属租户 |
| `space_code` | 租户内知识库编码 |
| `space_name` | 知识库名称 |
| `space_type` | FAQ / POLICY / PRODUCT_DOC / API_DOC / TROUBLESHOOTING |
| `space_status` | ACTIVE / DISABLED |
| `default_locale` | 默认语言 |

### 11.2 `cs_knowledge_document`

职责：

```text
知识库文档主表，记录 PDF、Word、Markdown、OCR JSON、网页等文档级信息。
```

核心字段：

| 字段 | 含义 |
|---|---|
| `id` | 文档主键 |
| `tenant_id` | 所属租户 |
| `knowledge_space_id` | 知识库空间 |
| `document_key` | 租户内文档业务键 |
| `title` | 文档标题 |
| `source_type` | PDF / WORD / MARKDOWN / OCR_JSON / HTML / API_DOC |
| `source_uri` | 源文件地址 |
| `active_version_id` | 当前生效版本 |
| `document_status` | DRAFT / PROCESSING / ACTIVE / DISABLED / FAILED |

### 11.3 `cs_knowledge_document_version`

职责：

```text
文档版本表，用于支持文档更新、增量 diff、staging -> active 和失败回滚。
```

核心字段：

| 字段 | 含义 |
|---|---|
| `id` | 版本主键 |
| `tenant_id` | 所属租户 |
| `document_id` | 文档 ID |
| `version_no` | 文档版本号 |
| `source_hash` | 源文件 hash |
| `parser_name` | 解析器名称 |
| `parser_version` | 解析器版本 |
| `version_status` | STAGING / ACTIVE / FAILED / ARCHIVED |
| `chunk_count` | chunk 数 |
| `embedding_count` | embedding 数 |
| `activated_at` | 激活时间 |

### 11.4 `cs_knowledge_chunk`

职责：

```text
知识库 chunk 主表，保存可检索知识单元。
```

核心字段：

| 字段 | 含义 |
|---|---|
| `id` | chunk 主键 |
| `tenant_id` | 所属租户 |
| `document_id` | 文档 ID |
| `document_version_id` | 文档版本 ID |
| `stable_chunk_key` | 稳定 chunk key，不包含 content_hash |
| `chunk_type` | section_text / table_schema / interface_spec / faq / policy_clause / troubleshooting_step |
| `section_no` | 章节号 |
| `section_title` | 章节标题 |
| `page_start` | 起始页 |
| `page_end` | 结束页 |
| `content_text` | 给模型和 embedding 使用的规范化文本 |
| `content_raw` | 原始结构化内容 |
| `content_hash` | chunk 内容 hash |
| `chunk_status` | STAGING / ACTIVE / DISABLED / DELETED |
| `metadata` | 扩展元数据 |

关键约束：

```sql
UNIQUE (tenant_id, document_version_id, stable_chunk_key)
```

### 11.5 `cs_knowledge_chunk_embedding`

职责：

```text
chunk 向量表，允许同一个 chunk 保存多个 embedding 模型版本。
```

核心字段：

| 字段 | 含义 |
|---|---|
| `id` | 向量主键 |
| `tenant_id` | 所属租户 |
| `chunk_id` | chunk ID |
| `embedding_model` | embedding 模型 |
| `embedding_dim` | 向量维度 |
| `embedding` | halfvec 向量 |
| `created_at` | 向量生成时间 |

关键约束：

```sql
UNIQUE (tenant_id, chunk_id, embedding_model)
```

### 11.6 `cs_knowledge_retrieval_log`

职责：

```text
RAG 检索日志表，用于评估召回质量、排查错误答案、计算知识库命中率。
```

核心字段：

| 字段 | 含义 |
|---|---|
| `id` | 检索日志主键 |
| `tenant_id` | 所属租户 |
| `query_id` | 一次检索请求 ID |
| `conversation_id` | 来源会话 |
| `message_id` | 来源消息 |
| `knowledge_space_id` | 知识库空间 |
| `user_query` | 用户原始问题 |
| `rewritten_query` | 改写后的检索问题 |
| `retrieval_strategy` | VECTOR / KEYWORD / HYBRID / HYBRID_RERANK |
| `filter_json` | 检索过滤条件 |
| `top_k` | 返回数量 |
| `result_chunk_ids` | 召回 chunk ID 列表 |
| `trace_json` | 增强版 RAG trace，保存 vectorCandidates、keywordCandidates、rrfCandidates、rerankCandidates、耗时和降级原因 |
| `latency_ms` | 检索耗时 |
| `hit_status` | HIT / LOW_CONFIDENCE / NO_HIT |

---

## 12. 风险、主动服务与质检基础域设计

### 12.1 `cs_risk_event`

职责：

```text
风险事件表，记录投诉、辱骂、监管威胁、法律风险、金融敏感动作等风险。
```

核心字段：

| 字段 | 含义 |
|---|---|
| `id` | 风险事件主键 |
| `tenant_id` | 所属租户 |
| `conversation_id` | 会话 ID |
| `ticket_id` | 工单 ID |
| `message_id` | 触发消息 ID |
| `risk_type` | COMPLAINT / ABUSE / LEGAL_THREAT / REGULATORY / FINANCIAL / PRIVACY |
| `risk_level` | LOW / MEDIUM / HIGH / CRITICAL |
| `risk_source` | RULE / LLM / MANUAL |
| `risk_summary` | 风险摘要 |
| `risk_payload` | 风险判断详情 |
| `handled_status` | OPEN / ESCALATED / RESOLVED / IGNORED |

### 12.2 `cs_proactive_rule`

职责：

```text
主动服务规则表，例如物流延迟、材料缺失、服务到期、续费提醒。
```

核心字段：

| 字段 | 含义 |
|---|---|
| `id` | 规则主键 |
| `tenant_id` | 所属租户 |
| `rule_code` | 规则编码 |
| `rule_name` | 规则名称 |
| `rule_type` | LOGISTICS_DELAY / MATERIAL_MISSING / SERVICE_EXPIRE / PAYMENT_DUE |
| `rule_status` | ACTIVE / DISABLED |
| `condition_json` | 触发条件 |
| `action_json` | 触达动作配置 |

### 12.3 `cs_proactive_event`

职责：

```text
主动服务触发事件表，记录某条业务事件为什么触发了提醒。
```

核心字段：

| 字段 | 含义 |
|---|---|
| `id` | 事件主键 |
| `tenant_id` | 所属租户 |
| `rule_id` | 规则 ID |
| `event_type` | 事件类型 |
| `business_ref_type` | 业务对象类型 |
| `business_ref_id` | 业务对象 ID |
| `event_status` | PENDING / PROCESSED / IGNORED / FAILED |
| `event_payload` | 事件内容 |

### 12.4 `cs_notification_task`

职责：

```text
通知任务表，记录需要通过短信、站内信、邮件、微信等渠道发送的消息。
```

核心字段：

| 字段 | 含义 |
|---|---|
| `id` | 通知任务主键 |
| `tenant_id` | 所属租户 |
| `task_no` | 通知任务编号 |
| `customer_id` | 客户 ID |
| `conversation_id` | 会话 ID |
| `ticket_id` | 工单 ID |
| `channel_type` | SMS / EMAIL / WECHAT / IN_APP |
| `template_code` | 通知模板编码 |
| `task_status` | PENDING / SENDING / SENT / FAILED / CANCELLED |
| `scheduled_at` | 计划发送时间 |
| `sent_at` | 实际发送时间 |

### 12.5 `cs_quality_check_run`

职责：

```text
质检任务主表，表示一次批量会话/工单质检。
```

核心字段：

| 字段 | 含义 |
|---|---|
| `id` | 质检任务主键 |
| `tenant_id` | 所属租户 |
| `run_no` | 质检任务编号 |
| `run_type` | DAILY / MANUAL / SAMPLE / FULL |
| `run_status` | RUNNING / DONE / FAILED |
| `target_start_at` | 质检数据开始时间 |
| `target_end_at` | 质检数据结束时间 |
| `checked_count` | 已质检数量 |
| `issue_count` | 问题数量 |

### 12.6 `cs_quality_check_item`

职责：

```text
质检明细表，记录某个会话/工单的质检结果。
```

核心字段：

| 字段 | 含义 |
|---|---|
| `id` | 质检明细主键 |
| `tenant_id` | 所属租户 |
| `check_run_id` | 质检任务 ID |
| `conversation_id` | 会话 ID |
| `ticket_id` | 工单 ID |
| `agent_id` | 被质检客服 |
| `quality_score` | 质检分数 |
| `issue_type` | WRONG_ANSWER / NO_CITATION / BAD_ATTITUDE / UNRESOLVED / POLICY_VIOLATION |
| `issue_summary` | 问题摘要 |
| `suggestion` | 改进建议 |

---

## 13. 10 大行业功能域表设计

### 13.1 电商售后 `cs_retail_*`

建议表：

| 表 | 职责 |
|---|---|
| `cs_retail_order` | 订单主表 |
| `cs_retail_order_item` | 订单商品明细 |
| `cs_retail_logistics` | 物流记录 |
| `cs_retail_after_sales_case` | 售后单 |
| `cs_retail_refund` | 退款记录 |
| `cs_retail_invoice_request` | 发票补开申请 |
| `cs_retail_coupon_compensation` | 优惠券补偿 |

必须覆盖状态：

```text
订单：CREATED / PAID / SHIPPED / DELIVERED / CANCELLED / REFUNDED
售后：REQUESTED / REVIEWING / APPROVED / REJECTED / PROCESSING / COMPLETED / CANCELLED
退款：PENDING / APPROVED / PAYING / PAID / FAILED / CANCELLED
```

### 13.2 工单自动分流

主要复用：

```text
cs_ticket
cs_ticket_event
cs_ticket_assignment
cs_ticket_sla
cs_support_queue
```

必要扩展：

| 表 | 职责 |
|---|---|
| `cs_ticket_routing_rule` | 分流规则 |
| `cs_ticket_routing_log` | 分流日志 |

### 13.3 客服 Copilot `cs_copilot_*`

建议表：

| 表 | 职责 |
|---|---|
| `cs_copilot_suggestion` | Copilot 建议 |
| `cs_copilot_feedback` | 客服采纳/修改/拒绝反馈 |
| `cs_similar_ticket_match` | 相似工单匹配结果 |

### 13.4 投诉与舆情升级

建议表：

| 表 | 职责 |
|---|---|
| `cs_complaint_case` | 投诉案件 |
| `cs_risk_event` | 风险事件 |
| `cs_risk_rule` | 风险规则 |
| `cs_risk_escalation` | 风险升级记录 |

### 13.5 预约 / 改约 / 取消 `cs_appointment_*`

建议表：

| 表 | 职责 |
|---|---|
| `cs_appointment_service` | 可预约服务 |
| `cs_appointment_slot` | 可预约时段 |
| `cs_appointment_booking` | 预约单 |
| `cs_appointment_change_log` | 改约/取消记录 |

### 13.6 金融 / 保险 `cs_finance_*`、`cs_insurance_*`

建议表：

| 表 | 职责 |
|---|---|
| `cs_insurance_policy` | 保单 |
| `cs_insurance_claim` | 理赔单 |
| `cs_insurance_claim_material` | 理赔材料 |
| `cs_finance_audit_log` | 金融/保险敏感操作审计 |

### 13.7 SaaS / IT 故障排查 `cs_saas_*`

建议表：

| 表 | 职责 |
|---|---|
| `cs_saas_product` | SaaS 产品 |
| `cs_saas_error_log` | 用户提交的错误日志 |
| `cs_incident_case` | 技术故障单 |
| `cs_incident_resolution_step` | 排障步骤 |
| `cs_incident_similar_case` | 相似历史故障 |

### 13.8 政务 / 政策咨询 `cs_gov_*`

建议表：

| 表 | 职责 |
|---|---|
| `cs_gov_policy` | 政策条目 |
| `cs_gov_service_item` | 政务服务事项 |
| `cs_gov_required_material` | 办理材料 |
| `cs_gov_process_step` | 办理流程节点 |

### 13.9 主动服务提醒 `cs_proactive_*`

建议表：

| 表 | 职责 |
|---|---|
| `cs_proactive_rule` | 主动提醒规则 |
| `cs_proactive_event` | 触发事件 |
| `cs_notification_task` | 通知任务 |
| `cs_notification_log` | 发送日志 |

### 13.10 质检与绩效 `cs_quality_*`

建议表：

| 表 | 职责 |
|---|---|
| `cs_quality_check_run` | 质检任务 |
| `cs_quality_check_item` | 质检明细 |
| `cs_quality_rule` | 质检规则 |
| `cs_agent_performance_daily` | 客服绩效日统计 |
| `cs_knowledge_gap` | 知识库缺口 |

---

## 14. 索引策略

### 14.1 必备索引类型

| 场景 | 索引 |
|---|---|
| 租户隔离 | `(tenant_id, id)` 或业务查询组合索引 |
| 状态列表 | `(tenant_id, status)` |
| 时间范围 | `(tenant_id, created_at)` |
| 工单队列 | `(tenant_id, assigned_queue_id, ticket_status)` |
| 客户历史 | `(tenant_id, customer_id, created_at)` |
| 业务编号 | `UNIQUE (tenant_id, xxx_no)` |
| RAG 向量检索 | HNSW `(embedding halfvec_cosine_ops)` |
| JSONB 查询 | 必要时使用 GIN |

### 14.2 禁止的索引方式

```text
1. 不带 tenant_id 的业务唯一索引。
2. 不带 tenant_id 的高频查询索引。
3. 为所有字段盲目建索引。
4. 对大 JSONB 字段无目的建 GIN 索引。
```

---

## 15. 数据规模与种子数据要求

本项目后续必须准备足量数据。

最低要求沿用总规划第 1.13：

```text
电商售后：1000+ 订单。
工单分流：1000+ 工单、3000+ 工单事件。
Copilot：500+ 历史会话。
投诉舆情：300+ 风险会话。
预约业务：1000+ 时段、500+ 预约单。
金融保险：500+ 保单、300+ 理赔单。
SaaS/IT：500+ 故障工单。
政务政策：200+ 政策条目。
主动提醒：1000+ 触发事件。
质检绩效：1000+ 会话质检样本。
```

数据必须覆盖：

```text
1. 多租户。
2. 多渠道。
3. 多状态。
4. 正常流程。
5. 失败流程。
6. 高风险流程。
7. 人工审批。
8. 超时和重试。
9. 取消和关闭。
10. 历史归档。
```

当前落地状态：

```text
种子数据文件：docs/sql/customer-service-seed.sql
临时库 dry-run：已通过
正式库：ai_agent 已入库
多租户：5 个租户，每个租户 1000 个客户、600 个工单
```

正式库关键数据量：

| 表 | 数量 |
|---|---:|
| `cs_customer` | 5000 |
| `cs_conversation` | 3500 |
| `cs_ticket` | 3000 |
| `cs_ticket_event` | 9000 |
| `cs_retail_order` | 1200 |
| `cs_retail_order_item` | 2400 |
| `cs_copilot_suggestion` | 3000 |
| `cs_appointment_slot` | 1260 |
| `cs_appointment_booking` | 600 |
| `cs_insurance_policy` | 600 |
| `cs_insurance_claim` | 350 |
| `cs_saas_error_log` | 700 |
| `cs_incident_case` | 600 |
| `cs_gov_policy` | 260 |
| `cs_notification_task` | 1350 |
| `cs_quality_check_item` | 1100 |

---

## 16. SQL 落地结果

本阶段实际执行顺序：

```text
1. 编写 docs/sql/customer-service-schema.sql。
2. 编写 docs/sql/customer-service-industry-schema.sql。
3. 创建临时库 ai_agent_schema_check 做 dry-run。
4. 在临时库执行基础域 SQL。
5. 在临时库执行行业域 SQL。
6. 检查临时库表数量、表注释、字段注释、HNSW 向量索引。
7. 将两份 SQL 写入正式库 ai_agent。
8. 在正式库重复验收表数量、表注释、字段注释、HNSW 向量索引。
```

执行到正式库的 SQL 文件：

```text
docs/sql/customer-service-schema.sql
docs/sql/customer-service-industry-schema.sql
```

---

## 17. Java 接入进度与下一步

阶段 1 基础 Java 接入已完成：

```text
1. 已为 cs_tenant / cs_customer / cs_conversation / cs_message / cs_ticket 编写 Entity / Mapper。
2. 已编写 CustomerFoundationService，集中处理租户校验、分页上限、会话创建、消息追加。
3. 已提供 /api/v1/cs/foundation 基础接口。
4. 已完成接口验证：租户、客户、会话、消息、工单查询和租户隔离反向测试。
```

阶段 2 意图识别与路由 Java 接入已完成：

```text
1. 已新增 src/main/java/com/example/aiagent/customer/intent/。
2. 已提供 IntentRouter 和 RuleBasedIntentRouter，覆盖退款、物流、投诉、预约、保险、SaaS、政务等高频意图。
3. 已提供 IntentAnalysisService，将识别结果写回 cs_message.intent_code / risk_level / metadata。
4. 已将识别结果同步写回 cs_conversation.current_intent / sentiment / risk_level / metadata。
5. 如果会话已有未关闭工单，会同步更新 cs_ticket.ticket_type / risk_level / sentiment / escalated / metadata。
6. 本阶段没有新增 SQL，复用了前置设计中已经准备好的意图、风险、情绪和 metadata 字段。
```

阶段 3 客服知识库 RAG Java 接入已完成并完成增强：

```text
1. 已新增 src/main/java/com/example/aiagent/customer/rag/。
2. 已映射 cs_knowledge_space / cs_knowledge_document / cs_knowledge_document_version / cs_knowledge_chunk / cs_knowledge_chunk_embedding / cs_knowledge_retrieval_log / cs_message_citation。
3. 已提供知识空间创建、文本文档导入、版本激活、客服知识库问答接口。
4. 已通过 pgvector halfvec 完成客服知识库 active chunk 语义召回。
5. 已接入 Elasticsearch + IK 中文关键词召回，并提供 /api/v1/cs/rag/elasticsearch/rebuild。
6. 已实现 Weighted RRF 融合、复用 RerankService 精排。
7. 已通过 Spring AI ChatClient 生成 grounded answer，模型不可用时模板兜底。
8. 已将 HIT 问答 citation 写入 cs_message_citation；LOW_CONFIDENCE/NO_HIT 不写 citation。
9. 已将 HYBRID_RERANK 检索过程写入 cs_knowledge_retrieval_log，并新增 trace_json 保存四阶段候选。
10. 本阶段新增兼容字段 cs_knowledge_retrieval_log.trace_json，已写字段注释并执行到正式库。
```

阶段 4 电商售后 Agent Java 接入已完成：

```text
1. 已新增 src/main/java/com/example/aiagent/customer/retail/。
2. 已映射 cs_retail_order / cs_retail_order_item / cs_retail_logistics / cs_retail_after_sales_case / cs_retail_refund / cs_retail_invoice_request / cs_retail_coupon_compensation。
3. 已提供订单查询、物流查询、退货/退款资格判断、售后单创建、售后进度查询、发票补开、优惠券补偿接口。
4. 已在创建售后时写入 cs_retail_after_sales_case；退款类售后会同步写入 cs_retail_refund，状态为 PENDING。
5. 已在创建售后后更新 cs_retail_order.order_status = AFTER_SALES。
6. 已完成跨租户隔离反向测试，tenantId 不匹配时返回 HTTP 404。
7. 本阶段没有新增 SQL，复用了前置设计中已经准备好的电商售后表。
```

已完成产物：

```text
基础域代码：
src/main/java/com/example/aiagent/customer/

意图路由代码：
src/main/java/com/example/aiagent/customer/intent/

客服 RAG 代码：
src/main/java/com/example/aiagent/customer/rag/

电商售后代码：
src/main/java/com/example/aiagent/customer/retail/

接口文档：
docs/study-notes/stage-11-customer-service-foundation-code-reading-guide.md
docs/study-notes/stage-11-customer-service-foundation-summary.md
docs/study-notes/stage-12-intent-routing-code-reading-guide.md
docs/study-notes/stage-12-intent-routing-summary.md
docs/study-notes/stage-13-customer-knowledge-rag-code-reading-guide.md
docs/study-notes/stage-13-customer-knowledge-rag-summary.md
docs/study-notes/stage-14-retail-after-sales-agent-code-reading-guide.md
docs/study-notes/stage-14-retail-after-sales-agent-summary.md
```

下一步不再继续扩表，也不再补种子数据，进入阶段 5 工单自动分流：

```text
1. 基于 cs_ticket / cs_ticket_event / cs_agent_group / cs_agent_profile 等既有表实现自动分流。
2. 将 intent / riskLevel / sentiment / businessType 转换成工单优先级、客服组和 SLA。
3. 将创建、分配、升级、处理、关闭写入工单事件链路。
```
