# Stage 23 主动服务提醒代码阅读指南

> 配套总结：`docs/study-notes/stage-23-proactive-summary.md`

---

## 1. 阅读前整体认知

阶段 12 的核心是**事件驱动的主动服务管道**：

```text
业务事件 → 规则匹配 → 生成通知任务 → 发送 → 日志
```

4 张表对应管道的 4 个阶段：
- cs_proactive_rule → 规则定义（什么时候提醒、用什么渠道）
- cs_proactive_event → 事件记录（发生了什么）
- cs_notification_task → 通知任务（要发什么、发给谁）
- cs_notification_log → 发送日志（发成功了吗）

---

## 2. 核心服务 ProactiveService

### triggerEvent（触发事件 → 匹配规则 → 生成任务）

```java
public NotificationTaskResponse triggerEvent(TriggerEventRequest request) {
    // 1. 记录事件（PENDING）
    // 2. 匹配规则（按 eventType 找 ACTIVE 规则，兼容种子的 DELAY/MATERIAL/EXPIRE）
    // 3. 从规则 action_json 提取渠道和模板
    // 4. 事件标记 PROCESSED
    // 5. 生成通知任务（PENDING）
}
```

### sendNotification（发送 + 日志）

```java
public SendNotificationResponse sendNotification(SendNotificationRequest request) {
    // 1. 校验任务存在且 PENDING
    // 2. 模拟发送（90% 成功率）
    // 3. 更新 task 状态（SENT/FAILED）
    // 4. 追加 cs_notification_log（不可篡改）
}
```

---

## 3. Apifox 调试示例

### 触发事件

接口：`POST http://localhost:18081/api/v1/cs/proactive/events/trigger`

body：`{"tenantId":1,"eventType":"LOGISTICS_DELAY","businessRefType":"ORDER","businessRefId":1,"customerId":1}`

### 发送通知

接口：`POST http://localhost:18081/api/v1/cs/proactive/notifications/send`

body：`{"tenantId":1,"taskId":1351}`

### 查询待发任务

接口：`GET http://localhost:18081/api/v1/cs/proactive/notifications/pending?tenantId=1`

### 查询发送日志

接口：`GET http://localhost:18081/api/v1/cs/proactive/notifications/{taskId}/logs?tenantId=1`

---

## 4. 阅读完成自测题

### 题 1：主动服务和被动响应的本质区别？
**答**：被动响应用户问→系统答；主动服务系统检测异常→主动通知用户。核心是事件驱动。

### 题 2：triggerEvent 里规则匹配怎么做的？
**答**：按 tenantId + ruleType=eventType + ruleStatus=ACTIVE 查 cs_proactive_rule。兼容种子的 DELAY/MATERIAL/EXPIRE 写法（找不到精确匹配时取第一条 ACTIVE 规则兜底）。

### 题 3：渠道从哪里来？
**答**：从匹配到的规则的 action_json 提取 channel 字段（SMS/EMAIL/WECHAT/IN_APP）。没配则默认 IN_APP。

### 题 4：发送失败怎么处理？
**答**：task 标 FAILED，log 记 sendStatus=FAILED + errorMessage。后续可加重试或升级工单。

### 题 5：event→task 怎么关联？
**答**：task 的 payload_json 里存了 eventId。event 处理后标 PROCESSED。

### 题 6：为什么用模拟发送？
**答**：学习项目不接真实网关。模拟发送完整走完 task→log 链路验证架构。真实系统只需替换发送逻辑。

### 题 7：event→task→log 三表分别负责什么？
**答**：event=「发生了什么」，task=「要发什么」，log=「发成功了吗」。三表串联形成完整审计链。

### 题 8：事件驱动 vs 定时扫描各适合什么场景？
**答**：事件驱动适合实时异常（物流延迟，业务系统立即触发）；定时扫描适合周期检查（服务到期，每天扫一次）。本阶段先做事件驱动。
