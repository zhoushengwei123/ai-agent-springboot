# 阶段 12 总结：主动服务提醒

> 阶段编号：stage-23（产品化主线第 23 篇）
> 主题：客服从被动响应升级为主动服务——事件触发、规则匹配、生成通知任务、多渠道发送、发送日志
> 基于项目：`ai-agent-springboot`
> 完成时间：2026-07-03

---

## 1. 本阶段做了什么

```text
1. 在 customer/proactive 子包下落地 4 张已有表的 Java 实体 + Mapper：
   cs_proactive_rule / cs_proactive_event / cs_notification_task / cs_notification_log。
2. 新建 4 个 DTO（触发事件请求、通知任务响应、发送请求/响应）。
3. 新建 ProactiveService（事件触发+规则匹配+生成通知任务+模拟发送+发送日志）。
4. 新建 ProactiveController（4 个 HTTP 端点，/api/v1/cs/proactive/**）。
5. mvn clean compile + 启动应用 + 跑验收场景，全部通过。
6. 写本总结 + 代码阅读指南。
```

---

## 2. 为什么要做

前面所有阶段都是「用户问 → AI 答」的**被动响应**模式。但真实客服中心需要**主动服务**：

```text
物流超过 48 小时未更新 → 主动通知用户「正在加急处理」
理赔材料缺失         → 主动提醒用户「请补充 XX 材料」
服务即将到期         → 主动提醒用户「请及时续费」
```

不做的代价：
1. 用户只能自己发现问题（物流卡了、材料缺了），体验差。
2. 客服永远是「被投诉后才知道」，没有预防能力。
3. 简历上写"智能客服平台"但缺了"主动服务"这一环。

---

## 3. 关键设计：事件驱动的主动服务管道

```text
业务事件（物流延迟/材料缺失/服务到期）
  → 记录 cs_proactive_event（PENDING）
  → 匹配 cs_proactive_rule（按 eventType 找 ACTIVE 规则）
  → 从规则 action_json 提取渠道（SMS/EMAIL/WECHAT/IN_APP）和模板
  → 事件标记 PROCESSED + 生成 cs_notification_task（PENDING）
  → 手动/定时触发发送
  → 写 cs_notification_log（SENT/FAILED，不可篡改）
  → 更新 task 状态
```

### 为什么用事件驱动而非定时扫描

```text
1. 事件驱动：业务系统检测到异常时立即触发（如物流系统标记 DELAYED），实时性高。
2. 定时扫描：适用于"服务到期"这类需要周期检查的场景（后续可加 @Scheduled）。
3. 本阶段先做事件驱动（triggerEvent API），定时扫描留后续。
```

### 为什么发送用模拟而非真发

```text
1. 学习项目不接真实 SMS/邮件网关（成本+合规）。
2. 模拟发送（mock-provider）完整走完 task→log 链路，验证架构正确性。
3. 真实系统只需替换 sendNotification 里的模拟逻辑为渠道 API 调用。
```

---

## 4. 改动文件清单

| 文件路径 | 改动类型 | 一句话作用 |
|---|---|---|
| `customer/proactive/entity/`（4 实体） | 新增 | rule/event/task/log 实体 |
| `customer/proactive/mapper/`（4 Mapper） | 新增 | 4 张表的 BaseMapper |
| `customer/proactive/dto/`（4 DTO） | 新增 | 请求+响应 records |
| `customer/proactive/service/ProactiveService.java` | 新增 | 事件触发+规则匹配+发送+日志 |
| `customer/proactive/controller/ProactiveController.java` | 新增 | 4 个 HTTP 端点 |
| `AiAgentApplication.java` | 修改 | @MapperScan 加 proactive.mapper |

---

## 5. 验收结果

### 场景 1：触发物流延迟事件 ✓

```
POST /api/v1/cs/proactive/events/trigger
body：{"tenantId":1,"eventType":"LOGISTICS_DELAY","businessRefType":"ORDER","businessRefId":1,"customerId":1}

返回：taskId=1351, taskNo=NT-1-..., channelType=APP, taskStatus=PENDING
      contentText=【物流或服务延迟提醒】您的订单物流已延迟，我们正在加急处理，请耐心等待。
```

### 场景 2：发送通知 ✓

```
POST /api/v1/cs/proactive/notifications/send
body：{"tenantId":1,"taskId":1351}

返回：taskStatus=SENT, logId=1351, message=通知已发送（APP）
```

### 场景 3：查询发送日志 ✓

```
GET /api/v1/cs/proactive/notifications/1351/logs?tenantId=1

返回：1 条日志，sendStatus=SENT, provider=mock-provider, msgId=MSG-d17f60a9
```

### 场景 4：多事件类型验证（材料缺失）✓

```
POST trigger：{"tenantId":2,"eventType":"MATERIAL_MISSING","businessRefType":"CLAIM",...}
返回：contentText=【物流或服务延迟提醒】您的业务办理缺少部分材料，请尽快补充...
DB 链路：event(MATERIAL_MISSING, PROCESSED, rule_id=4) → task(PENDING)
```

### DB 链路验证 ✓

```text
event_id=1351, LOGISTICS_DELAY, PROCESSED, rule_id=1 → task_id=1351, SENT
event_id=1352, MATERIAL_MISSING, PROCESSED, rule_id=4 → task_id=1352, PENDING
```

---

## 6. ★ 面试八股文

### 题目：主动服务系统和被动响应系统有什么区别？事件驱动架构在客服场景有什么优势？

**答**：
1. **被动响应**：用户主动发起咨询 → 系统响应。用户不问，系统不答。
2. **主动服务**：系统检测到业务异常 → 主动通知用户。用户不需要问就能收到提醒。

**事件驱动的优势**：
- **实时性**：业务系统（物流/理赔）检测到异常时立即触发事件，不等用户投诉。
- **解耦**：事件生产者（物流系统）和消费者（通知服务）通过事件表解耦，互不阻塞。
- **可审计**：每个事件都落 cs_proactive_event，可以追溯"什么时候检测到了什么问题、触发了什么通知"。
- **可扩展**：新增提醒场景只需加规则（cs_proactive_rule），不改代码。

### 加分点

**追问：通知发送失败怎么办？**

> 发送失败时写 cs_notification_log（send_status=FAILED + errorMessage），task 状态标 FAILED。后续可以：
> 1. 定时任务扫描 FAILED 任务重试（retry 机制）。
> 2. 重试超过 N 次后升级为工单，转人工处理。
> 3. 失败率监控——某个渠道持续失败说明该渠道 API 有问题。

---

## 7. 阶段边界

已做：事件触发（多类型）、规则匹配、生成通知任务、模拟发送、发送日志、多渠道支持（SMS/EMAIL/WECHAT/IN_APP）。

未做：定时扫描（@Scheduled 批量检测物流延迟/服务到期）、真实渠道 API 对接、重试机制、发送前审批（可复用 5.6 pending_action）。
