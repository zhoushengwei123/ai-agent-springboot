package com.example.aiagent.customer.appointment.controller;

import com.example.aiagent.customer.appointment.dto.AppointmentBookingResponse;
import com.example.aiagent.customer.appointment.dto.AvailableSlotResponse;
import com.example.aiagent.customer.appointment.dto.CancelRequest;
import com.example.aiagent.customer.appointment.dto.CreateAppointmentRequest;
import com.example.aiagent.customer.appointment.dto.RescheduleRequest;
import com.example.aiagent.customer.appointment.service.AppointmentService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 阶段 8 预约/改约/取消 HTTP 入口。
 *
 * <p>这个 Controller 对外暴露 {@code /api/v1/cs/appointments/**}，
 * 提供预约业务的查询、创建、改约、取消接口。</p>
 *
 * <p>适用行业：医疗、本地生活、教育、政务窗口、维修上门。
 * 不同于电商售后（阶段 4），预约业务的核心是「时段容量管理」和「状态机流转」。</p>
 */
@RestController
@RequiredArgsConstructor
@RequestMapping(value = "/api/v1/cs/appointments", produces = MediaType.APPLICATION_JSON_VALUE + ";charset=UTF-8")
public class AppointmentController {

    private final AppointmentService appointmentService;

    /**
     * 查询可用时段。
     *
     * <p>接口：http://localhost:18081/api/v1/cs/appointments/slots?tenantId=5&serviceCode=MEDICAL-GP&limit=10</p>
     *
     * <p>body：无</p>
     */
    @GetMapping("/slots")
    public List<AvailableSlotResponse> querySlots(@RequestParam("tenantId") Long tenantId,
                                                   @RequestParam("serviceCode") String serviceCode,
                                                   @RequestParam(value = "limit", required = false) Integer limit) {
        return appointmentService.queryAvailableSlots(tenantId, serviceCode, limit);
    }

    /**
     * 创建预约。
     *
     * <p>接口：http://localhost:18081/api/v1/cs/appointments</p>
     *
     * <p>body：</p>
     * <pre>{@code
     * {
     *   "tenantId": 5,
     *   "customerId": 5001,
     *   "serviceCode": "MEDICAL-GP",
     *   "slotNo": "SLOT-..."
     * }
     * }</pre>
     */
    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    public AppointmentBookingResponse create(@Valid @RequestBody CreateAppointmentRequest request) {
        return appointmentService.createAppointment(request);
    }

    /**
     * 改约。
     *
     * <p>接口：http://localhost:18081/api/v1/cs/appointments/reschedule</p>
     *
     * <p>body：</p>
     * <pre>{@code
     * {
     *   "tenantId": 5,
     *   "bookingNo": "BK-5-...",
     *   "newSlotNo": "SLOT-...",
     *   "reason": "时间冲突"
     * }
     * }</pre>
     */
    @PostMapping(value = "/reschedule", consumes = MediaType.APPLICATION_JSON_VALUE)
    public AppointmentBookingResponse reschedule(@Valid @RequestBody RescheduleRequest request) {
        return appointmentService.rescheduleAppointment(request);
    }

    /**
     * 取消预约。
     *
     * <p>接口：http://localhost:18081/api/v1/cs/appointments/cancel</p>
     *
     * <p>body：</p>
     * <pre>{@code
     * {
     *   "tenantId": 5,
     *   "bookingNo": "BK-5-...",
     *   "reason": "不需要了",
     *   "operatorId": 5001
     * }
     * }</pre>
     */
    @PostMapping(value = "/cancel", consumes = MediaType.APPLICATION_JSON_VALUE)
    public AppointmentBookingResponse cancel(@Valid @RequestBody CancelRequest request) {
        return appointmentService.cancelAppointment(request);
    }

    /**
     * 查询预约状态。
     *
     * <p>接口：http://localhost:18081/api/v1/cs/appointments/{bookingNo}?tenantId=5</p>
     *
     * <p>body：无</p>
     */
    @GetMapping("/{bookingNo}")
    public AppointmentBookingResponse status(@PathVariable("bookingNo") String bookingNo,
                                              @RequestParam("tenantId") Long tenantId) {
        return appointmentService.getAppointmentStatus(tenantId, bookingNo);
    }

    /**
     * 按客户查询预约列表。
     *
     * <p>接口：http://localhost:18081/api/v1/cs/appointments/by-customer/{customerId}?tenantId=5</p>
     *
     * <p>body：无</p>
     */
    @GetMapping("/by-customer/{customerId}")
    public List<AppointmentBookingResponse> byCustomer(@PathVariable("customerId") Long customerId,
                                                        @RequestParam("tenantId") Long tenantId) {
        return appointmentService.listByCustomer(tenantId, customerId);
    }
}
