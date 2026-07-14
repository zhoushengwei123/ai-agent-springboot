# Stage 22 预约/改约/取消代码阅读指南

> 配套总结：`docs/study-notes/stage-22-appointment-summary.md`

---

## 1. 阅读前整体认知

阶段 8 的核心是**时段容量管理**，这是它和电商售后（阶段 4）的本质区别：

```text
电商售后：订单 → 退款（金额管理）
预约业务：时段 → 容量（名额管理）
```

核心服务 `AppointmentService` 有 5 个能力，对应 5 个 public 方法：
1. `queryAvailableSlots` — 查可用时段（只读）
2. `createAppointment` — 创建预约（占用容量）
3. `rescheduleAppointment` — 改约（释放旧容量 + 占用新容量）
4. `cancelAppointment` — 取消（释放容量）
5. `getAppointmentStatus` / `listByCustomer` — 查询预约

---

## 2. 基础知识

### 容量管理三原则

```text
1. 创建预约 → slot.bookedCount + 1，满容量 → slotStatus=FULL
2. 取消预约 → slot.bookedCount - 1，释放名额 → slotStatus=AVAILABLE
3. 改约     → 旧 slot - 1 + 新 slot + 1（同一事务内原子完成）
```

### 预约状态机

```
BOOKED → CONFIRMED → RESCHEDULED / CANCELLED / COMPLETED / NO_SHOW
```

---

## 3. 逐文件精读

### 3.1 AppointmentService（核心）

**`queryAvailableSlots`**：查 AVAILABLE + 有剩余容量 + 未过期的时段，按开始时间升序。

**`createAppointment`**：
1. 校验服务 ACTIVE
2. 校验时段 AVAILABLE 且 `bookedCount < capacity`
3. 写 cs_appointment_booking（BOOKED）
4. `incrementSlotBooking`：bookedCount+1，满则翻 FULL

**`rescheduleAppointment`**：
1. 改约次数上限校验（`countChanges >= 3` 阻断）
2. 校验新时段可用
3. `decrementSlotBooking`（旧）+ `incrementSlotBooking`（新）
4. 更新预约单 slotId + status=RESCHEDULED
5. `recordChangeLog`（RESCHEDULE，from=旧slot，to=新slot）

**`cancelAppointment`**：
1. 取消窗口校验（`Duration.between(now, startAt).toHours() < 2` 阻断）
2. 更新预约 status=CANCELLED + cancelledAt + cancelReason
3. `decrementSlotBooking`（释放名额）
4. `recordChangeLog`（CANCEL）

### 3.2 容量变更辅助方法

```java
private void incrementSlotBooking(CsAppointmentSlotEntity slot, LocalDateTime now) {
    slot.setBookedCount(slot.getBookedCount() + 1);
    if (slot.getBookedCount() >= slot.getCapacity()) {
        slot.setSlotStatus(SLOT_FULL);
    }
    slotMapper.updateById(slot);
}
```

---

## 4. Apifox 调试示例

### 查询时段

接口：`GET http://localhost:18081/api/v1/cs/appointments/slots?tenantId=5&serviceCode=MEDICAL-GP&limit=3`

### 创建预约

接口：`POST http://localhost:18081/api/v1/cs/appointments`

body：`{"tenantId":5,"customerId":5,"serviceCode":"MEDICAL-GP","slotNo":"SLOT-MEDICAL-GP-00063"}`

### 改约

接口：`POST http://localhost:18081/api/v1/cs/appointments/reschedule`

body：`{"tenantId":5,"bookingNo":"BK-5-...","newSlotNo":"SLOT-MEDICAL-GP-00003","reason":"time conflict"}`

### 取消

接口：`POST http://localhost:18081/api/v1/cs/appointments/cancel`

body：`{"tenantId":5,"bookingNo":"BK-5-...","reason":"not needed"}`

---

## 5. 阅读完成自测题

### 题 1：创建预约时容量怎么保证不超卖？
**答**：容量校验（`bookedCount < capacity`）和容量递增在同一个 `@Transactional` 事务内。满容量时 slotStatus 翻转为 FULL。

### 题 2：改约为什么要同时操作两个时段？
**答**：改约=取消旧+预约新。必须同一事务内：旧 slot bookedCount-1，新 slot bookedCount+1。分开会不一致。

### 题 3：取消窗口是什么？
**答**：距时段开始不足 2 小时不可取消（`CANCEL_WINDOW_HOURS=2`），防止临时爽约浪费时段。

### 题 4：改约上限是什么？
**答**：同一预约单最多改约 3 次（`MAX_RESCHEDULE_COUNT=3`），通过 `countChanges(bookingId, RESCHEDULE)` 查 cs_appointment_change_log 统计。

### 题 5：变更日志记录什么？
**答**：changeType（RESCHEDULE/CANCEL/NO_SHOW/COMPLETE）+ from_slot_id→to_slot_id + change_reason + changed_by_type（CUSTOMER/AGENT/AI/SYSTEM）。不可篡改审计。

### 题 6：满容量时段取消后怎么恢复？
**答**：`decrementSlotBooking` 里 bookedCount-1 后，如果 slotStatus 是 FULL 且 bookedCount < capacity，恢复为 AVAILABLE。

### 题 7：AppointmentController 和 RetailAfterSalesController 的区别？
**答**：业务模式不同——零售是金额管理（退款/发票），预约是容量管理（名额/时段）。Controller 结构一样（薄委托），Service 逻辑差异大。

### 题 8：预约业务适用哪些行业？
**答**：医疗、本地生活、教育、政务窗口、维修上门——凡是需要"按时段预约"的场景。
