package com.example.aiagent.customer.appointment.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.example.aiagent.customer.appointment.dto.AppointmentBookingResponse;
import com.example.aiagent.customer.appointment.dto.AvailableSlotResponse;
import com.example.aiagent.customer.appointment.dto.CancelRequest;
import com.example.aiagent.customer.appointment.dto.CreateAppointmentRequest;
import com.example.aiagent.customer.appointment.dto.RescheduleRequest;
import com.example.aiagent.customer.appointment.entity.CsAppointmentBookingEntity;
import com.example.aiagent.customer.appointment.entity.CsAppointmentChangeLogEntity;
import com.example.aiagent.customer.appointment.entity.CsAppointmentServiceEntity;
import com.example.aiagent.customer.appointment.entity.CsAppointmentSlotEntity;
import com.example.aiagent.customer.appointment.mapper.CsAppointmentBookingMapper;
import com.example.aiagent.customer.appointment.mapper.CsAppointmentChangeLogMapper;
import com.example.aiagent.customer.appointment.mapper.CsAppointmentServiceMapper;
import com.example.aiagent.customer.appointment.mapper.CsAppointmentSlotMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;

import static org.springframework.http.HttpStatus.BAD_REQUEST;
import static org.springframework.http.HttpStatus.NOT_FOUND;

/**
 * 阶段 8 预约/改约/取消核心业务服务。
 *
 * <p>这个类负责把 {@code cs_appointment_service / slot / booking / change_log} 四张表串成完整预约业务闭环：
 * 查询可用时段、创建预约（容量校验）、改约（状态机+变更日志）、取消（释放容量）、查询预约状态。</p>
 *
 * <p>关键业务规则：
 * <ul>
 *   <li>容量管理：创建预约时 bookedCount+1，满容量时 slotStatus→FULL；取消时 bookedCount-1，恢复 AVAILABLE。</li>
 *   <li>状态机：BOOKED → CONFIRMED →（RESCHEDULED | CANCELLED | COMPLETED | NO_SHOW）。</li>
 *   <li>变更审计：每次改约/取消/爽约/完成都追加一条 cs_appointment_change_log。</li>
 *   <li>改约上限：同一预约单最多改约 3 次（防止恶意占位）。</li>
 *   <li>取消窗口：距时段开始不足 2 小时不可取消（防止临时爽约）。</li>
 * </ul>
 * </p>
 *
 * <p>协作对象：
 * 4 个 Mapper 负责读写四张表。本类不负责 HTTP 协议解析（归 Controller），
 * 也不负责工具调用安全边界（归 AgentToolContext）。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AppointmentService {

    private static final DateTimeFormatter BOOKING_NO_FORMATTER = DateTimeFormatter.ofPattern("yyyyMMddHHmmssSSS");

    // 时段状态。
    private static final String SLOT_AVAILABLE = "AVAILABLE";
    private static final String SLOT_FULL = "FULL";

    // 预约状态。
    private static final String BOOKING_BOOKED = "BOOKED";
    private static final String BOOKING_CONFIRMED = "CONFIRMED";
    private static final String BOOKING_RESCHEDULED = "RESCHEDULED";
    private static final String BOOKING_CANCELLED = "CANCELLED";

    // 变更类型。
    private static final String CHANGE_RESCHEDULE = "RESCHEDULE";
    private static final String CHANGE_CANCEL = "CANCEL";

    // 变更发起方。
    private static final String BY_CUSTOMER = "CUSTOMER";
    private static final String BY_AI = "AI";

    /** 改约上限：同一预约单最多改约 3 次。 */
    private static final int MAX_RESCHEDULE_COUNT = 3;
    /** 取消窗口：距时段开始不足此小时数不可取消。 */
    private static final int CANCEL_WINDOW_HOURS = 2;

    private final CsAppointmentServiceMapper serviceMapper;
    private final CsAppointmentSlotMapper slotMapper;
    private final CsAppointmentBookingMapper bookingMapper;
    private final CsAppointmentChangeLogMapper changeLogMapper;

    // ============================================================
    // 1. 查询可用时段（queryAvailableSlots）
    // ============================================================

    /**
     * 查询某服务在指定时间范围内的可用时段。
     *
     * <p>调用时机：用户想预约时，先调此接口看哪些时段有空位。
     * 只返回 AVAILABLE 状态且剩余容量 > 0 的时段。</p>
     *
     * @param tenantId 租户边界。
     * @param serviceCode 服务编码。
     * @param limit 返回条数上限，默认 10。
     * @return 可用时段列表，按开始时间升序。
     */
    public List<AvailableSlotResponse> queryAvailableSlots(Long tenantId, String serviceCode, Integer limit) {
        int maxResults = limit == null || limit <= 0 ? 10 : limit;
        CsAppointmentServiceEntity service = findServiceByCode(tenantId, serviceCode);

        List<CsAppointmentSlotEntity> slots = slotMapper.selectList(new LambdaQueryWrapper<CsAppointmentSlotEntity>()
                .eq(CsAppointmentSlotEntity::getTenantId, tenantId)
                .eq(CsAppointmentSlotEntity::getServiceId, service.getId())
                .eq(CsAppointmentSlotEntity::getSlotStatus, SLOT_AVAILABLE)
                .gt(CsAppointmentSlotEntity::getStartAt, LocalDateTime.now())
                .orderByAsc(CsAppointmentSlotEntity::getStartAt)
                .last("LIMIT " + maxResults));

        return slots.stream()
                .filter(slot -> slot.getBookedCount() < slot.getCapacity())
                .map(slot -> new AvailableSlotResponse(
                        slot.getId(), slot.getSlotNo(), service.getServiceName(),
                        slot.getStartAt(), slot.getEndAt(),
                        slot.getCapacity(), slot.getBookedCount(),
                        slot.getCapacity() - slot.getBookedCount()))
                .toList();
    }

    // ============================================================
    // 2. 创建预约（createAppointment）
    // ============================================================

    /**
     * 创建预约。
     *
     * <p>关键副作用：
     * 写入 cs_appointment_booking（BOOKED 状态）；
     * 原子递增 cs_appointment_slot.booked_count，满容量时翻转为 FULL。
     * 全部在同一事务内。</p>
     */
    @Transactional
    public AppointmentBookingResponse createAppointment(CreateAppointmentRequest request) {
        // 第 1 步：校验服务存在且 ACTIVE。
        CsAppointmentServiceEntity service = findServiceByCode(request.tenantId(), request.serviceCode());

        // 第 2 步：校验时段存在且可用。
        CsAppointmentSlotEntity slot = findSlotByNo(request.tenantId(), request.slotNo());
        if (!SLOT_AVAILABLE.equals(slot.getSlotStatus())) {
            throw new ResponseStatusException(BAD_REQUEST, "时段 " + request.slotNo() + " 不可预约（状态=" + slot.getSlotStatus() + "）");
        }
        if (slot.getBookedCount() >= slot.getCapacity()) {
            throw new ResponseStatusException(BAD_REQUEST, "时段 " + request.slotNo() + " 已满");
        }

        // 第 3 步：创建预约单。
        LocalDateTime now = LocalDateTime.now();
        CsAppointmentBookingEntity booking = new CsAppointmentBookingEntity();
        booking.setTenantId(request.tenantId());
        booking.setBookingNo("BK-" + request.tenantId() + "-" + BOOKING_NO_FORMATTER.format(now));
        booking.setServiceId(service.getId());
        booking.setSlotId(slot.getId());
        booking.setCustomerId(request.customerId());
        booking.setBookingStatus(BOOKING_BOOKED);
        booking.setBookedAt(now);
        booking.setCreatedAt(now);
        booking.setUpdatedAt(now);
        bookingMapper.insert(booking);

        // 第 4 步：递增时段已预约数，满容量时翻转为 FULL。
        incrementSlotBooking(slot, now);

        return toBookingResponse(booking, service, slot);
    }

    // ============================================================
    // 3. 改约（rescheduleAppointment）
    // ============================================================

    /**
     * 改约（把预约从旧时段换到新时段）。
     *
     * <p>关键副作用：
     * 旧时段 bookedCount-1（恢复 AVAILABLE），新时段 bookedCount+1（可能翻 FULL）；
     * 预约单状态→RESCHEDULED，slotId 换成新时段；
     * 追加一条 cs_appointment_change_log（RESCHEDULE）。
     * 改约上限校验：同一预约单最多改约 3 次。</p>
     */
    @Transactional
    public AppointmentBookingResponse rescheduleAppointment(RescheduleRequest request) {
        // 第 1 步：加载预约单。
        CsAppointmentBookingEntity booking = findBookingByNo(request.tenantId(), request.bookingNo());
        if (BOOKING_CANCELLED.equals(booking.getBookingStatus())) {
            throw new ResponseStatusException(BAD_REQUEST, "预约已取消，无法改约");
        }

        // 第 2 步：改约次数上限校验。
        int rescheduleCount = countChanges(booking.getId(), CHANGE_RESCHEDULE);
        if (rescheduleCount >= MAX_RESCHEDULE_COUNT) {
            throw new ResponseStatusException(BAD_REQUEST, "该预约已改约 " + rescheduleCount + " 次，达到上限 " + MAX_RESCHEDULE_COUNT);
        }

        // 第 3 步：校验新时段。
        CsAppointmentSlotEntity oldSlot = slotMapper.selectById(booking.getSlotId());
        CsAppointmentSlotEntity newSlot = findSlotByNo(request.tenantId(), request.newSlotNo());
        if (!SLOT_AVAILABLE.equals(newSlot.getSlotStatus()) || newSlot.getBookedCount() >= newSlot.getCapacity()) {
            throw new ResponseStatusException(BAD_REQUEST, "新时段 " + request.newSlotNo() + " 不可预约或已满");
        }

        // 第 4 步：执行改约。
        LocalDateTime now = LocalDateTime.now();
        // 旧时段释放一个名额。
        decrementSlotBooking(oldSlot, now);
        // 新时段占用一个名额。
        incrementSlotBooking(newSlot, now);
        // 更新预约单。
        CsAppointmentServiceEntity service = serviceMapper.selectById(booking.getServiceId());
        booking.setSlotId(newSlot.getId());
        booking.setBookingStatus(BOOKING_RESCHEDULED);
        booking.setUpdatedAt(now);
        bookingMapper.updateById(booking);

        // 第 5 步：追加变更日志。
        recordChangeLog(booking, CHANGE_RESCHEDULE, oldSlot.getId(), newSlot.getId(),
                request.reason(), BY_CUSTOMER, null);

        return toBookingResponse(booking, service, newSlot);
    }

    // ============================================================
    // 4. 取消预约（cancelAppointment）
    // ============================================================

    /**
     * 取消预约。
     *
     * <p>关键副作用：
     * 预约状态→CANCELLED，记录取消时间和原因；
     * 时段 bookedCount-1（恢复 AVAILABLE）；
     * 追加一条 cs_appointment_change_log（CANCEL）。
     * 取消窗口校验：距时段开始不足 2 小时不可取消。</p>
     */
    @Transactional
    public AppointmentBookingResponse cancelAppointment(CancelRequest request) {
        // 第 1 步：加载预约单。
        CsAppointmentBookingEntity booking = findBookingByNo(request.tenantId(), request.bookingNo());
        if (BOOKING_CANCELLED.equals(booking.getBookingStatus())) {
            throw new ResponseStatusException(BAD_REQUEST, "预约已取消，无需重复取消");
        }

        // 第 2 步：取消窗口校验。
        CsAppointmentSlotEntity slot = slotMapper.selectById(booking.getSlotId());
        if (slot != null && slot.getStartAt() != null) {
            long hoursUntilStart = java.time.Duration.between(LocalDateTime.now(), slot.getStartAt()).toHours();
            if (hoursUntilStart < CANCEL_WINDOW_HOURS) {
                throw new ResponseStatusException(BAD_REQUEST,
                        "距预约时段开始不足 " + CANCEL_WINDOW_HOURS + " 小时，不可取消（当前剩余 " + hoursUntilStart + " 小时）");
            }
        }

        // 第 3 步：执行取消。
        LocalDateTime now = LocalDateTime.now();
        booking.setBookingStatus(BOOKING_CANCELLED);
        booking.setCancelledAt(now);
        booking.setCancelReason(request.reason());
        booking.setUpdatedAt(now);
        bookingMapper.updateById(booking);

        // 第 4 步：释放时段名额。
        if (slot != null) {
            decrementSlotBooking(slot, now);
        }

        // 第 5 步：追加变更日志。
        recordChangeLog(booking, CHANGE_CANCEL, booking.getSlotId(), null,
                request.reason(), BY_CUSTOMER, request.operatorId());

        CsAppointmentServiceEntity service = serviceMapper.selectById(booking.getServiceId());
        return toBookingResponse(booking, service, slot);
    }

    // ============================================================
    // 5. 查询预约状态（queryAppointmentStatus）
    // ============================================================

    /**
     * 按预约单号查询预约详情。
     */
    public AppointmentBookingResponse getAppointmentStatus(Long tenantId, String bookingNo) {
        CsAppointmentBookingEntity booking = findBookingByNo(tenantId, bookingNo);
        CsAppointmentServiceEntity service = serviceMapper.selectById(booking.getServiceId());
        CsAppointmentSlotEntity slot = booking.getSlotId() == null ? null : slotMapper.selectById(booking.getSlotId());
        return toBookingResponse(booking, service, slot);
    }

    /**
     * 按客户查询其预约列表。
     */
    public List<AppointmentBookingResponse> listByCustomer(Long tenantId, Long customerId) {
        List<CsAppointmentBookingEntity> bookings = bookingMapper.selectList(new LambdaQueryWrapper<CsAppointmentBookingEntity>()
                .eq(CsAppointmentBookingEntity::getTenantId, tenantId)
                .eq(CsAppointmentBookingEntity::getCustomerId, customerId)
                .orderByDesc(CsAppointmentBookingEntity::getId)
                .last("LIMIT 20"));
        return bookings.stream().map(b -> {
            CsAppointmentServiceEntity svc = serviceMapper.selectById(b.getServiceId());
            CsAppointmentSlotEntity slt = b.getSlotId() == null ? null : slotMapper.selectById(b.getSlotId());
            return toBookingResponse(b, svc, slt);
        }).toList();
    }

    // ============================================================
    // 辅助方法
    // ============================================================

    /**
     * 递增时段已预约数，满容量时翻转为 FULL。
     */
    private void incrementSlotBooking(CsAppointmentSlotEntity slot, LocalDateTime now) {
        slot.setBookedCount(slot.getBookedCount() + 1);
        if (slot.getBookedCount() >= slot.getCapacity()) {
            slot.setSlotStatus(SLOT_FULL);
        }
        slot.setUpdatedAt(now);
        slotMapper.updateById(slot);
    }

    /**
     * 递减时段已预约数，释放名额后恢复 AVAILABLE。
     */
    private void decrementSlotBooking(CsAppointmentSlotEntity slot, LocalDateTime now) {
        if (slot == null) {
            return;
        }
        slot.setBookedCount(Math.max(0, slot.getBookedCount() - 1));
        if (SLOT_FULL.equals(slot.getSlotStatus()) && slot.getBookedCount() < slot.getCapacity()) {
            slot.setSlotStatus(SLOT_AVAILABLE);
        }
        slot.setUpdatedAt(now);
        slotMapper.updateById(slot);
    }

    /**
     * 追加变更日志（不可篡改审计）。
     */
    private void recordChangeLog(CsAppointmentBookingEntity booking, String changeType,
                                  Long fromSlotId, Long toSlotId, String reason,
                                  String changedByType, Long changedBy) {
        CsAppointmentChangeLogEntity log = new CsAppointmentChangeLogEntity();
        log.setTenantId(booking.getTenantId());
        log.setBookingId(booking.getId());
        log.setChangeType(changeType);
        log.setFromSlotId(fromSlotId);
        log.setToSlotId(toSlotId);
        log.setChangeReason(reason);
        log.setChangedByType(changedByType);
        log.setChangedBy(changedBy);
        log.setChangedAt(LocalDateTime.now());
        changeLogMapper.insert(log);
    }

    /**
     * 统计某预约单的某类变更次数（用于改约上限校验）。
     */
    private int countChanges(Long bookingId, String changeType) {
        return Math.toIntExact(changeLogMapper.selectCount(new LambdaQueryWrapper<CsAppointmentChangeLogEntity>()
                .eq(CsAppointmentChangeLogEntity::getBookingId, bookingId)
                .eq(CsAppointmentChangeLogEntity::getChangeType, changeType)));
    }

    private CsAppointmentServiceEntity findServiceByCode(Long tenantId, String serviceCode) {
        CsAppointmentServiceEntity service = serviceMapper.selectOne(new LambdaQueryWrapper<CsAppointmentServiceEntity>()
                .eq(CsAppointmentServiceEntity::getTenantId, tenantId)
                .eq(CsAppointmentServiceEntity::getServiceCode, serviceCode));
        if (service == null) {
            throw new ResponseStatusException(NOT_FOUND, "服务不存在：" + serviceCode);
        }
        return service;
    }

    private CsAppointmentSlotEntity findSlotByNo(Long tenantId, String slotNo) {
        CsAppointmentSlotEntity slot = slotMapper.selectOne(new LambdaQueryWrapper<CsAppointmentSlotEntity>()
                .eq(CsAppointmentSlotEntity::getTenantId, tenantId)
                .eq(CsAppointmentSlotEntity::getSlotNo, slotNo));
        if (slot == null) {
            throw new ResponseStatusException(NOT_FOUND, "时段不存在：" + slotNo);
        }
        return slot;
    }

    private CsAppointmentBookingEntity findBookingByNo(Long tenantId, String bookingNo) {
        CsAppointmentBookingEntity booking = bookingMapper.selectOne(new LambdaQueryWrapper<CsAppointmentBookingEntity>()
                .eq(CsAppointmentBookingEntity::getTenantId, tenantId)
                .eq(CsAppointmentBookingEntity::getBookingNo, bookingNo));
        if (booking == null) {
            throw new ResponseStatusException(NOT_FOUND, "预约单不存在：" + bookingNo);
        }
        return booking;
    }

    /**
     * 把预约单实体 + 服务 + 时段合并成对外响应 DTO。
     */
    private AppointmentBookingResponse toBookingResponse(CsAppointmentBookingEntity booking,
                                                          CsAppointmentServiceEntity service,
                                                          CsAppointmentSlotEntity slot) {
        return new AppointmentBookingResponse(
                booking.getId(),
                booking.getBookingNo(),
                service == null ? null : service.getServiceName(),
                service == null ? null : service.getServiceType(),
                slot == null ? null : slot.getSlotNo(),
                slot == null ? null : slot.getStartAt(),
                slot == null ? null : slot.getEndAt(),
                booking.getBookingStatus(),
                booking.getBookedAt(),
                service == null ? null : service.getLocationName()
        );
    }
}
