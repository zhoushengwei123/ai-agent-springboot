# 错误码目录（B00 契约冻结）

> 配套：`docs/api/openapi.yaml` 中 `components.schemas.Error`
> 最后更新：2026-07-12
> 状态：B00 冻结

---

## 1. 统一错误响应体

所有 4xx/5xx 响应使用统一结构。前端 `TraceIdLink` 组件依赖 `trace_id` 字段。

```json
{
  "code": "DOMAIN_REASON",
  "message": "人类可读消息（不泄露敏感信息）",
  "trace_id": "trace-3001",
  "details": {},
  "retryable": false
}
```

| 字段 | 类型 | 必填 | 说明 |
|---|---|---|---|
| `code` | string | 是 | 业务错误码，格式 `DOMAIN_REASON`（大写下划线） |
| `message` | string | 是 | 人类可读消息，**不泄露**密码、token、身份证等敏感信息 |
| `trace_id` | string | 是 | 链路追踪 ID，贯穿 HTTP→Kafka→Graph→Model→Tool |
| `details` | object | 否 | 附加上下文（如 `existing_run_id`、`retry_after_seconds`），不含秘密 |
| `retryable` | boolean | 是 | `true`=瞬时错误可重试；`false`=永久业务拒绝 |

---

## 2. HTTP 状态码映射

| HTTP | 含义 | 前端处理（前端 F01/F02/F03 钉死） |
|---|---|---|
| `400` | 请求参数校验失败 | 展示校验错误，不重试 |
| `401` | 未认证或令牌过期 | **自动重新认证**（刷新 token 或跳登录） |
| `403` | 无权访问 | 展示无权原因，**不泄露资源存在性**（统一 `FORBIDDEN`） |
| `404` | 资源不存在（仅对公开资源；受保护资源用 403） | 展示未找到 |
| `409` | 冲突（幂等冲突 / 并发冲突 / 状态冲突） | 提示冲突原因 |
| `410` | 事件流已过期 | 引导重新创建 Run |
| `422` | 语义错误（如订单状态不允许操作） | 展示原因 |
| `429` | 限流 | 按 `Retry-After` 头退避重试 |
| `5xx` | 服务端错误 | `retryable=true` 时按退避重试 |

**关键约定**：
- **403 不泄露存在性**：对受保护资源，"无权"和"不存在"都返回 `403 FORBIDDEN`，不返回 `404`。避免攻击者通过 404/403 差异枚举资源。
- **401 自动重认证**：前端拦截器捕获 401 后自动尝试刷新 token；刷新失败再跳登录。

---

## 3. 错误码命名规范

格式：`DOMAIN_REASON`（全大写、下划线分隔、域名前缀）

```
AUTH_*        身份认证
AUTHZ_*       授权（OPA 决策、越权）
RUN_*         Agent Run 生命周期
TOOL_*        工具调用
BUDGET_*      Token 预算与成本治理
RAG_*         知识库与文档入库
MEMORY_*      长期/短期记忆
IDEMPOTENCY_* 幂等
VALIDATION_*  请求校验
RATE_*        限流
```

---

## 4. 按域分组的错误码表

### 4.1 AUTH（身份认证）

| code | HTTP | retryable | 说明 |
|---|---|---|---|
| `AUTH_TOKEN_EXPIRED` | 401 | false | Access Token 过期，前端自动刷新 |
| `AUTH_TOKEN_INVALID` | 401 | false | Token 签名无效或被撤销 |
| `AUTH_REFRESH_EXPIRED` | 401 | false | Refresh Token 过期或已轮换，需重新登录 |
| `AUTH_OTP_INVALID` | 401 | false | 验证码错误或已过期 |
| `AUTH_OTP_SEND_TOO_FREQUENT` | 429 | true | 同手机号发送过于频繁，`details.retry_after_seconds` |
| `AUTH_OTP_VERIFY_TOO_FREQUENT` | 429 | true | 验证尝试过于频繁（防爆破） |
| `AUTH_MFA_REQUIRED` | 403 | false | 高危操作需 MFA 二次验证 |
| `AUTH_MFA_CODE_INVALID` | 401 | false | MFA 验证码错误 |
| `AUTH_BREAKGLASS_REQUIRED` | 403 | false | 跨租户访问需 break-glass 流程 |
| `AUTH_BREAKGLASS_EXPIRED` | 403 | false | break-glass 时效已过 |
| `AUTH_ACCOUNT_LOCKED` | 403 | false | 登录失败次数过多，账号锁定 |
| `AUTH_ACCOUNT_DISABLED` | 403 | false | 账号已禁用 |

### 4.2 AUTHZ（授权 / OPA）

| code | HTTP | retryable | 说明 |
|---|---|---|---|
| `FORBIDDEN` | 403 | false | **统一无权码**，不区分"无权"与"不存在" |
| `AUTHZ_OPA_DENIED` | 403 | false | OPA 决策拒绝，`details.reason_code` 给具体原因 |
| `AUTHZ_OPA_UNAVAILABLE` | 503 | false | OPA 不可用，**高风险路径 fail closed**（公开 FAQ 按预审缓存处理） |
| `AUTHZ_CROSS_TENANT` | 403 | false | 跨租户访问未走 break-glass |
| `AUTHZ_RESOURCE_ACL_DENIED` | 403 | false | 资源 ACL 拒绝（用户 A 不可读知识库 K2） |
| `AUTHZ_DATA_SCOPE_DENIED` | 403 | false | 数据范围不足（客服越城市查订单） |
| `AUTHZ_MANAGER_APPROVAL_REQUIRED` | 403 | false | 需主管审批（`details.require_approval=true`） |
| `AUTHZ_BREAKGLASS_AUDIT` | 403 | false | break-glass 需 MFA+时效+原因+告警 |

### 4.3 RUN（Agent Run 生命周期）

| code | HTTP | retryable | 说明 |
|---|---|---|---|
| `RUN_THREAD_BUSY` | 409 | true | 同 Thread 已有写 Run 在执行，`details.active_run_id` |
| `RUN_NOT_FOUND` | 404 | false | Run 不存在（仅自身可查的场景；跨用户用 403） |
| `RUN_ALREADY_FINISHED` | 409 | false | Run 已结束，无法取消/恢复 |
| `RUN_STREAM_EXPIRED` | 410 | false | SSE 事件流过期，需重新创建 Run |
| `RUN_DEADLINE_EXCEEDED` | 408 | false | Run 总 Deadline 超时，以 `stop_reason=DEADLINE` 收尾 |
| `RUN_GRAPH_VERSION_INCOMPATIBLE` | 409 | false | 暂停的 Run 与当前 Graph 版本不兼容，需迁移 |
| `RUN_BUDGET_EXCEEDED` | 409 | false | Run 级 Token/费用/迭代/Tool 次数预算耗尽 |
| `RUN_CANCELLED` | 409 | false | Run 已被取消 |

### 4.4 TOOL（工具调用）

| code | HTTP | retryable | 说明 |
|---|---|---|---|
| `TOOL_NOT_FOUND` | 404 | false | Tool 未注册或当前用户/场景不可发现 |
| `TOOL_PARAM_INVALID` | 422 | false | 参数 Schema 校验失败，`details.field` 指明字段 |
| `TOOL_PARAM_TAMPERED` | 403 | false | 模型参数篡改（tenant_id/user_id 与可信上下文不符） |
| `TOOL_PERMISSION_DENIED` | 403 | false | Tool 权限不足（OPA 拒绝） |
| `TOOL_APPROVAL_REQUIRED` | 403 | false | 高危 Tool 需审批，已创建 `pending_action` |
| `TOOL_APPROVAL_EXPIRED` | 409 | false | 审批已过期，需重新发起 |
| `TOOL_ORDER_VERSION_CHANGED` | 409 | false | 审批恢复时订单版本变化，需重新校验 |
| `TOOL_TIMEOUT_UNKNOWN` | 408 | false | Tool 超时未知，`details.action_id` 供查询，**禁止盲目重试** |
| `TOOL_EXECUTION_FAILED` | 502 | true | Tool 执行失败（可恢复依赖错误） |
| `TOOL_DUPLICATE_PREVENTED` | 409 | false | 幂等键命中，已阻止重复执行 |

### 4.5 BUDGET（Token 预算与成本治理）

固定阈值（架构 §14.1 / 前端 F12 钉死）：1.4亿 / 1.7亿 / 2亿 / 2.2亿 / 2.4亿

| code | HTTP | retryable | 说明 |
|---|---|---|---|
| `BUDGET_WARN_140M` | 200 | false | 70%（1.4亿）普通告警（响应正常，告警异步） |
| `BUDGET_HIGH_170M` | 200 | false | 85%（1.7亿）高级告警，关闭离线评测/非关键记忆/多Query |
| `BUDGET_P1_200M` | 200 | false | 100%（2亿）P1 告警，启用 20% 应急额度 |
| `BUDGET_P0_220M` | 200 | false | 110%（2.2亿）P0 告警，只保留核心链路 |
| `BUDGET_HARD_LIMIT_EXCEEDED` | 429 | false | 120%（2.4亿）**硬停止**，停止非豁免模型调用 |
| `BUDGET_TENANT_EXCEEDED` | 429 | false | 租户日/月预算耗尽 |
| `BUDGET_USER_RATE_LIMITED` | 429 | true | 用户级限流，`details.retry_after_seconds` |
| `BUDGET_RUN_EXCEEDED` | 409 | false | Run 级费用/Token 上限 |
| `BUDGET_PROVIDER_TPM` | 429 | true | 供应商 TPM/RPM 限流，可路由到备用模型 |

> 注意：阈值告警（BUDGET_WARN/HIGH/P1/P0）通过 `200` 响应的响应头或异步告警通道传递，**不阻断当前请求**。只有硬上限（2.4亿）和租户/用户/Run 级限额返回 429 阻断。2.4 亿硬限额不可被普通管理员关闭。

### 4.6 RAG（知识库与文档入库）

| code | HTTP | retryable | 说明 |
|---|---|---|---|
| `RAG_FILE_TOO_LARGE` | 413 | false | 文件超过 100MB 上限 |
| `RAG_MIME_INVALID` | 422 | false | 不支持的文件类型 |
| `RAG_HASH_MISMATCH` | 409 | false | 文件 Hash 与声明不符 |
| `RAG_VIRUS_DETECTED` | 422 | false | 病毒扫描未通过 |
| `RAG_COMPRESSION_BOMB` | 422 | false | 压缩比异常（疑似压缩炸弹） |
| `RAG_CLASSIFICATION_DENIED` | 403 | false | 文档密级不允许上传到该知识库 |
| `RAG_OCR_LOW_CONFIDENCE` | 422 | false | OCR 置信度低，进入 `PARTIAL`，不自动发布 |
| `RAG_OCR_TIMEOUT` | 408 | true | OCR 调用超时，可重试 |
| `RAG_PARSE_FAILED` | 422 | false | 文档解析失败 |
| `RAG_INDEX_FAILED` | 500 | true | 索引写入失败 |
| `RAG_DOCUMENT_NOT_FOUND` | 404 | false | 文档不存在 |
| `RAG_VERSION_CONFLICT` | 409 | false | 版本切换冲突 |

### 4.7 MEMORY（记忆）

| code | HTTP | retryable | 说明 |
|---|---|---|---|
| `MEMORY_WRITE_REJECTED` | 403 | false | 记忆写入被拒（模型猜测/秘密/未同意） |
| `MEMORY_NOT_FOUND` | 404 | false | 记忆不存在 |
| `MEMORY_DELETION_IN_PROGRESS` | 409 | false | 删除任务进行中，`details.deletion_job_id` |
| `MEMORY_BUSINESS_CONFLICT` | 409 | false | 与业务系统冲突，旧记忆标记 SUPERSEDED |

### 4.8 IDEMPOTENCY（幂等）

| code | HTTP | retryable | 说明 |
|---|---|---|---|
| `IDEMPOTENCY_CONFLICT` | 409 | false | Body Hash 与已记录的幂等键不匹配，`details.existing_*` |
| `IDEMPOTENCY_KEY_EXPIRED` | 409 | false | 幂等键已过期（默认 24h） |
| `IDEMPOTENCY_KEY_MISSING` | 400 | false | 写接口未携带 `Idempotency-Key` 头 |

### 4.9 VALIDATION / RATE（通用）

| code | HTTP | retryable | 说明 |
|---|---|---|---|
| `VALIDATION_FAILED` | 400 | false | 请求参数校验失败，`details.fields[]` |
| `RATE_LIMITED` | 429 | true | 通用限流，`details.retry_after_seconds`，响应头 `Retry-After` |
| `INTERNAL_ERROR` | 500 | true | 未分类服务端错误 |
| `SERVICE_UNAVAILABLE` | 503 | true | 依赖不可用（如 MySQL 主库故障，停止写动作） |

---

## 5. retryable 判定原则

| `retryable=true`（瞬时，可退避重试） | `retryable=false`（永久业务拒绝，不重试） |
|---|---|
| 网络抖动、连接超时 | 参数校验失败 |
| 供应商 TPM/RPM 限流 | 权限拒绝（FORBIDDEN / AUTHZ_*） |
| 依赖短暂不可用（503） | 幂等冲突 |
| Tool 超时未知**除外**（禁止盲目重试，先查状态） | 业务状态冲突（订单版本、审批过期） |
| 用户级限流 | 硬上限（2.4亿）、账号锁定 |

> **重要**：`retryable=true` 不等于"立即重试"。前端必须使用指数退避 + jitter，并尊重 `Retry-After` 头。Tool 超时未知（`TOOL_TIMEOUT_UNKNOWN`）虽然 retryable=false，但可通过 `action_id` 查询状态后决定是否补偿。
