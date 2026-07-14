# SSE 事件协议（B00 契约冻结）

> 配套：`docs/api/openapi.yaml` 中 `GET /v1/agent/runs/{run_id}/events`
> 对应前端 F04（乘客端 Agent 对话与 SSE）
> 最后更新：2026-07-12
> 状态：B00 冻结

---

## 1. 协议基础

`GET /v1/agent/runs/{run_id}/events` 返回 `text/event-stream`，遵循 [SSE 标准](https://html.spec.whatwg.org/multipage/server-sent-events.html)。

每个事件由以下字段组成：

```
event: <事件类型>
id: <run_id>:<sequence>
data: <JSON 负载，单行或多行>

```

| 字段 | 必填 | 说明 |
|---|---|---|
| `event:` | 是 | 事件类型，固定 7 类（见 §2） |
| `id:` | 是 | 事件 ID，格式 `{run_id}:{sequence}`，用于 `Last-Event-ID` 恢复 |
| `data:` | 是 | JSON 负载（UTF-8）。多行时每行以 `data:` 前缀 |
| `retry:` | 否 | 建议重连等待毫秒数（服务端可不发，客户端默认 3000ms） |
| `:` (注释行) | 否 | 心跳/keepalive，客户端忽略 |

---

## 2. 事件类型（7 类，前端 F04 钉死）

事件类型固定为以下 7 类，**不得新增、改名或删除**（如需演进，新增字段而非新类型）：

| 事件类型 | 触发时机 | 是否终态 |
|---|---|---|
| `queued` | Run 创建并写入 Outbox 后 | 否 |
| `running` | Worker 取到事件，开始执行某节点 | 否 |
| `token` | 模型流式输出一个 token 增量 | 否 |
| `tool` | Tool 调用状态变化（发起/完成/失败/审批） | 否 |
| `interrupt` | 高危动作触发 `interrupt()` 暂停等待审批 | 否（半终态） |
| `completed` | Run 正常完成，携带最终答案 | 是 |
| `failed` | Run 失败，携带错误信息 | 是 |

终态事件（`completed`/`failed`）后服务端关闭连接。

---

## 3. 各事件负载 schema 与示例

### 3.1 `queued`

Run 已创建并排队。

```json
{
  "run_id": "run-2001",
  "thread_id": "thread-1001",
  "trace_id": "trace-3001",
  "status": "QUEUED",
  "queued_at": "2026-07-12T10:00:00+08:00"
}
```

### 3.2 `running`

Worker 开始执行某节点。

```json
{
  "run_id": "run-2001",
  "node_name": "preprocess_query",
  "iteration": 1,
  "status": "RUNNING",
  "timestamp": "2026-07-12T10:00:01+08:00"
}
```

### 3.3 `token`

模型流式输出 token 增量。**`sequence` 单调递增**，用于恢复时去重。

```json
{
  "run_id": "run-2001",
  "delta": "您的",
  "sequence": 1,
  "timestamp": "2026-07-12T10:00:05+08:00"
}
```

| 字段 | 说明 |
|---|---|
| `delta` | 本次 token 增量文本 |
| `sequence` | token 序号，从 1 开始单调递增。**恢复时丢弃 ≤ `Last-Event-ID` 中 sequence 的 token** |

> **关键约束**（前端 F04 钉死）：禁止重复拼接 Token。客户端断开重连后，必须依据 `sequence` 丢弃已收到的 token，只追加新 token。

### 3.4 `tool`

Tool 调用状态变化。

```json
{
  "run_id": "run-2001",
  "tool_name": "query_order",
  "tool_call_id": "tc-4001",
  "action_id": "action-3001",
  "status": "SUCCEEDED",
  "timestamp": "2026-07-12T10:00:08+08:00"
}
```

| `status` 值 | 说明 |
|---|---|
| `CALLING` | 发起调用 |
| `SUCCEEDED` | 调用成功 |
| `FAILED` | 调用失败 |
| `APPROVAL_REQUIRED` | 需审批（高危 Tool） |
| `UNKNOWN` | 超时未知，客户端禁重复点击，用 `action_id` 查询 |

### 3.5 `interrupt`

高危动作触发 `interrupt()` 暂停，等待人工审批。

```json
{
  "run_id": "run-2001",
  "action_id": "action-3001",
  "reason": "MANAGER_APPROVAL_REQUIRED",
  "approval_required": true,
  "expires_at": "2026-07-12T11:00:00+08:00",
  "summary": "退款 86.50 元需主管审批",
  "timestamp": "2026-07-12T10:00:10+08:00"
}
```

收到此事件后，前端跳转审批中心或展示审批确认对话框。审批通过后调用 `POST /v1/agent/runs/{run_id}/resume` 恢复。

### 3.6 `completed`

Run 正常完成。

```json
{
  "run_id": "run-2001",
  "thread_id": "thread-1001",
  "status": "COMPLETED",
  "stop_reason": "FINAL_ANSWER",
  "final_answer": "您的订单 OD20260711001 可退，预计 1-3 个工作日到账。",
  "citations": [
    {
      "document_id": "doc-1",
      "version": 3,
      "page": 3,
      "section": "售后/退款",
      "chunk_id": "chunk-101",
      "score": 0.92
    }
  ],
  "usage": {
    "model": "glm-4.5",
    "input_tokens": 1200,
    "output_tokens": 80,
    "cached_input_tokens": 0,
    "estimated_cost": "0.0240",
    "currency": "CNY"
  },
  "versions": {
    "scene_version": 12,
    "prompt_version": 5,
    "policy_version": "agent-policy-2026-07-11.3",
    "graph_version": 7,
    "model_route_version": 3
  },
  "finished_at": "2026-07-12T10:00:12+08:00"
}
```

### 3.7 `failed`

Run 失败。

```json
{
  "run_id": "run-2001",
  "status": "FAILED",
  "stop_reason": "TOOL_ERROR",
  "error": {
    "code": "TOOL_EXECUTION_FAILED",
    "message": "订单服务暂时不可用",
    "trace_id": "trace-3001",
    "retryable": true
  },
  "finished_at": "2026-07-12T10:00:12+08:00"
}
```

`error.retryable=true` 时前端可提示"重试"按钮（重新创建 Run）；`false` 时展示原因。

---

## 4. 事件 ID 与恢复协议

### 4.1 `id` 字段格式

```
id: {run_id}:{sequence}
```

例如 `id: run-2001:42` 表示 run-2001 的第 42 个事件。

`sequence` 在单个 Run 内单调递增，跨事件类型连续编号（`queued`=0 或 1，`token`/`tool`/`running` 递增，`completed`/`failed` 为最大值）。

### 4.2 断线重连

客户端断开后重连时携带 `Last-Event-ID` 请求头：

```http
GET /v1/agent/runs/run-2001/events
Last-Event-ID: run-2001:42
Accept: text/event-stream
```

服务端行为：

| 情况 | 服务端响应 |
|---|---|
| `Last-Event-ID` 有效且事件仍在窗口内 | 从 `sequence=43` 起续传。**丢弃** ≤ 42 的事件，尤其 `token` 事件不得重复发送 |
| `Last-Event-ID` 有效但事件窗口已过期 | 返回 `410 RUN_STREAM_EXPIRED`，引导重新创建 Run |
| 无 `Last-Event-ID`（首次连接） | 从 Run 当前状态推断：Run 已完成则补发 `completed`/`failed`；运行中则从下一个事件起续传（**不重发历史 token**，避免大段重复） |
| `run_id` 不存在或无权访问 | 返回 `403 FORBIDDEN`（不泄露存在性） |

### 4.3 token 去重规则（关键）

前端必须维护已接收的最大 `token.sequence`：

1. 收到 `token` 事件时，若 `sequence <= lastReceivedTokenSequence`，**丢弃**（重复）；
2. 否则追加 `delta` 到当前回答缓冲区，更新 `lastReceivedTokenSequence`；
3. 重连后即使服务端误发旧 token，客户端也能安全过滤。

这保证网络抖动或服务端实现瑕疵不会导致回答中出现重复文本。

---

## 5. 心跳（keepalive）

为防止反向代理（Nginx）因空闲超时关闭连接，服务端每 15 秒发送一行 SSE 注释：

```
:keepalive
```

注释行以 `:` 开头，客户端忽略，不计入 `sequence`。客户端若超过 30 秒未收到任何事件或心跳，可主动重连。

---

## 6. 典型事件序列示例

一次完整的 Run（查询订单能否退款）：

```
event: queued
id: run-2001:1
data: {"run_id":"run-2001","thread_id":"thread-1001","status":"QUEUED","queued_at":"2026-07-12T10:00:00+08:00"}

event: running
id: run-2001:2
data: {"run_id":"run-2001","node_name":"preprocess_query","iteration":1,"status":"RUNNING","timestamp":"2026-07-12T10:00:01+08:00"}

event: tool
id: run-2001:3
data: {"run_id":"run-2001","tool_name":"query_order","tool_call_id":"tc-4001","action_id":"action-3001","status":"CALLING","timestamp":"2026-07-12T10:00:03+08:00"}

event: tool
id: run-2001:4
data: {"run_id":"run-2001","tool_name":"query_order","tool_call_id":"tc-4001","action_id":"action-3001","status":"SUCCEEDED","timestamp":"2026-07-12T10:00:05+08:00"}

event: running
id: run-2001:5
data: {"run_id":"run-2001","node_name":"generate_answer","iteration":2,"status":"RUNNING","timestamp":"2026-07-12T10:00:05+08:00"}

event: token
id: run-2001:6
data: {"run_id":"run-2001","delta":"您的","sequence":1,"timestamp":"2026-07-12T10:00:06+08:00"}

event: token
id: run-2001:7
data: {"run_id":"run-2001","delta":"订单","sequence":2,"timestamp":"2026-07-12T10:00:06+08:00"}

event: token
id: run-2001:8
data: {"run_id":"run-2001","delta":"可退。","sequence":3,"timestamp":"2026-07-12T10:00:07+08:00"}

event: completed
id: run-2001:9
data: {"run_id":"run-2001","thread_id":"thread-1001","status":"COMPLETED","stop_reason":"FINAL_ANSWER","final_answer":"您的订单可退。","citations":[],"usage":{"model":"glm-4.5","input_tokens":1200,"output_tokens":80,"cached_input_tokens":0,"estimated_cost":"0.0240","currency":"CNY"},"versions":{"scene_version":12,"prompt_version":5,"policy_version":"agent-policy-2026-07-11.3","graph_version":7,"model_route_version":3},"finished_at":"2026-07-12T10:00:12+08:00"}

```

高危动作触发审批的序列（`interrupt` 后连接保持，等待 resume）：

```
event: queued
id: run-2001:1
data: {"run_id":"run-2001","status":"QUEUED",...}

event: tool
id: run-2001:2
data: {"run_id":"run-2001","tool_name":"refund_ticket","status":"APPROVAL_REQUIRED",...}

event: interrupt
id: run-2001:3
data: {"run_id":"run-2001","action_id":"action-3001","reason":"MANAGER_APPROVAL_REQUIRED","approval_required":true,"expires_at":"2026-07-12T11:00:00+08:00",...}

:keepalive
:keepalive

event: running
id: run-2001:4
data: {"run_id":"run-2001","node_name":"execute_tool","iteration":3,"status":"RUNNING",...}

event: completed
id: run-2001:5
data: {"run_id":"run-2001","status":"COMPLETED",...}

```

> `interrupt` 后服务端**不占用 Worker**（架构 §9.3：interrupt 等待人审无期限占用 Worker 为禁止项）。Worker 释放后通过 Checkpoint 恢复；客户端连接保持或断开均可，resume 后通过 `Last-Event-ID` 续传。
