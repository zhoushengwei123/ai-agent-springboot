# 阶段 8 总结：预约 / 改约 / 取消业务

> 阶段编号：stage-22（产品化主线第 22 篇）
> 主题：补齐服务预约类行业能力——时段查询、创建预约、改约、取消、状态查询
> 基于项目：`ai-agent-springboot`
> 完成时间：2026-07-03

---

## 1. 本阶段做了什么

```text
1. 在 customer/appointment 子包下落地 4 张已有表的 Java 实体 + Mapper：
   cs_appointment_service / cs_appointment_slot / cs_appointment_booking / cs_appointment_change_log。
2. 新建 5 个 DTO（时段响应、创建/改约/取消请求、预约单响应）。
3. 新建 AppointmentService（时段查询/创建/改约/取消/状态查询 + 容量校验/状态机/变更日志/改约上限/取消窗口）。
4. 新建 AppointmentController（6 个 HTTP 端点，/api/v1/cs/appointments/**）。
5. mvn clean compile + 启动应用 + 跑 3 个验收场景，全部通过。
6. 写本总结 + 代码阅读指南。
```

---

## 2. 为什么要做

前面阶段完成了电商售后（阶段 4）、客服 Copilot（阶段 6）、投诉升级（阶段 7），覆盖了"查询+办理+辅助+风控"。但客服平台还要支持**服务预约类行业**：医疗、本地生活、教育、政务窗口、维修上门。

这类场景的核心不同于电商售后——它不是"退换货"，而是"**时段容量管理**"：
- 每个时段有容量上限（1 对 1 或 1 对多）
- 预约要占用容量，取消要释放容量
- 改约要同时操作两个时段（释放旧的、占用新的）
- 有改约次数上限和取消窗口限制

---

## 3. 关键设计：容量管理 + 状态机 + 变更审计

### 3.1 容量管理（核心区别于电商售后）

```text
创建预约：slot.bookedCount + 1，满容量时 slotStatus → FULL
取消预约：slot.bookedCount - 1，释放名额后 slotStatus → AVAILABLE
改约：    旧 slot.bookedCount - 1 + 新 slot.bookedCount + 1
```

容量变更在 `@Transactional` 事务内原子完成，避免并发预约导致超卖。

### 3.2 预约状态机

```text
BOOKED → CONFIRMED →（RESCHEDULED | CANCELLED | COMPLETED | NO_SHOW）
```

### 3.3 变更审计（不可篡改）

每次改约/取消/爽约/完成都追加一条 `cs_appointment_change_log`，含 `from_slot_id → to_slot_id`、`change_reason`、`changed_by_type`（CUSTOMER/AGENT/AI/SYSTEM）。

### 3.4 业务规则

| 规则 | 值 | 实现位置 |
|---|---|---|
| 改约上限 | 同一预约单最多 3 次 | `countChanges(bookingId, RESCHEDULE) >= MAX_RESCHEDULE_COUNT` |
| 取消窗口 | 距时段开始不足 2 小时不可取消 | `Duration.between(now, slot.startAt).toHours() < CANCEL_WINDOW_HOURS` |

---

## 4. 改动文件清单

| 文件路径 | 改动类型 | 一句话作用 |
|---|---|---|
| `customer/appointment/entity/`（4 实体） | 新增 | service/slot/booking/change_log 实体 |
| `customer/appointment/mapper/`（4 Mapper） | 新增 | 4 张表的 BaseMapper |
| `customer/appointment/dto/`（5 DTO） | 新增 | 请求+响应 records |
| `customer/appointment/service/AppointmentService.java` | 新增 | 核心业务（容量+状态机+变更日志+业务规则） |
| `customer/appointment/controller/AppointmentController.java` | 新增 | 6 个 HTTP 端点 |
| `AiAgentApplication.java` | 修改 | @MapperScan 加 appointment.mapper |

---

## 5. 验收结果（真实输出）

### 场景 1：创建预约 ✓

```
POST /api/v1/cs/appointments
body：{"tenantId":5,"customerId":5,"serviceCode":"MEDICAL-GP","slotNo":"SLOT-MEDICAL-GP-00063"}

返回：bookingNo=BK-5-20260703004252078, serviceName=全科门诊预约, status=BOOKED, location=门诊楼 2 层
```

### 场景 2：改约 ✓

```
POST /api/v1/cs/appointments/reschedule
body：{"tenantId":5,"bookingNo":"BK-5-...","newSlotNo":"SLOT-MEDICAL-GP-00003","reason":"time conflict"}

返回：slotNo=SLOT-MEDICAL-GP-00003, status=RESCHEDULED
```

### 场景 3：取消 ✓

```
POST /api/v1/cs/appointments/cancel
body：{"tenantId":5,"bookingNo":"BK-5-...","reason":"not needed"}

返回：status=CANCELLED
```

### 变更日志验证 ✓

```text
change_type=RESCHEDULE, from_slot_id=187, to_slot_id=7, reason=time conflict
change_type=CANCEL,     from_slot_id=7,                 reason=not needed
```

### 容量管理验证 ✓

```text
旧时段 SLOT-MEDICAL-GP-00063：slot_status=AVAILABLE, booked_count=0（释放正确）
新时段 SLOT-MEDICAL-GP-00003：slot_status=AVAILABLE, booked_count=0（取消后释放正确）
```

---

## 6. ★ 面试八股文

### 题目：预约系统的并发容量管理怎么保证不超卖？

**答**：
1. 容量校验和容量递增在**同一个 `@Transactional` 事务**内——先查 `bookedCount < capacity`，再 `bookedCount+1`，如果中间有并发预约，数据库事务隔离级别保证只有一个能成功提交。
2. 生产级可以用**乐观锁**（version 字段 + CAS）或**悲观锁**（`SELECT ... FOR UPDATE`）进一步加固。
3. 本项目当前用 MyBatis-Plus 的 `updateById`，适用于中低并发；高并发场景应加 `FOR UPDATE` 或用 Redis 做预扣。

### 加分点

**追问：改约为什么要同时操作两个时段？**

> 改约 = 取消旧时段 + 预约新时段。必须在同一事务内完成：旧时段 `bookedCount-1`（恢复 AVAILABLE），新时段 `bookedCount+1`（可能翻 FULL）。如果分两个事务，中间失败会出现"旧名额没释放、新名额已占用"的不一致。

---

## 7. 阶段边界

已做：时段查询、创建预约（容量校验）、改约（状态机+变更日志+上限校验）、取消（容量释放+窗口校验）、状态查询。

未做：预约提醒（留阶段 12 主动服务）、爽约处理 NO_SHOW 自动标记（留后续）、与 AgentGraph 工具集成（@Tool 方法，留后续优化）。
