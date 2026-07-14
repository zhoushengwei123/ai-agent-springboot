package com.example.aiagent.customer.proactive.controller;

import com.example.aiagent.customer.proactive.dto.NotificationTaskResponse;
import com.example.aiagent.customer.proactive.dto.SendNotificationRequest;
import com.example.aiagent.customer.proactive.dto.SendNotificationResponse;
import com.example.aiagent.customer.proactive.dto.TriggerEventRequest;
import com.example.aiagent.customer.proactive.service.ProactiveService;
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
import java.util.Map;

/**
 * 阶段 12 主动服务提醒 HTTP 入口。
 *
 * <p>这个 Controller 对外暴露 {@code /api/v1/cs/proactive/**}，
 * 提供主动服务的事件触发、通知发送、任务查询、日志查询接口。</p>
 *
 * <p>和前面阶段的区别：前面阶段是「用户问 → AI 答」的被动响应；
 * 阶段 12 是「系统检测到问题 → 主动通知用户」的主动服务。</p>
 */
@RestController
@RequiredArgsConstructor
@RequestMapping(value = "/api/v1/cs/proactive", produces = MediaType.APPLICATION_JSON_VALUE + ";charset=UTF-8")
public class ProactiveController {

    private final ProactiveService proactiveService;

    /**
     * 触发主动服务事件（自动匹配规则并生成通知任务）。
     *
     * <p>接口：http://localhost:18081/api/v1/cs/proactive/events/trigger</p>
     *
     * <p>body：</p>
     * <pre>{@code
     * {
     *   "tenantId": 1,
     *   "eventType": "LOGISTICS_DELAY",
     *   "businessRefType": "ORDER",
     *   "businessRefId": 100,
     *   "customerId": 1
     * }
     * }</pre>
     */
    @PostMapping(value = "/events/trigger", consumes = MediaType.APPLICATION_JSON_VALUE)
    public NotificationTaskResponse triggerEvent(@Valid @RequestBody TriggerEventRequest request) {
        // Service 内部会：记录事件 → 匹配规则 → 生成通知任务（PENDING）。
        return proactiveService.triggerEvent(request);
    }

    /**
     * 发送通知任务（模拟发送）。
     *
     * <p>接口：http://localhost:18081/api/v1/cs/proactive/notifications/send</p>
     *
     * <p>body：</p>
     * <pre>{@code
     * {
     *   "tenantId": 1,
     *   "taskId": 200
     * }
     * }</pre>
     */
    @PostMapping(value = "/notifications/send", consumes = MediaType.APPLICATION_JSON_VALUE)
    public SendNotificationResponse sendNotification(@Valid @RequestBody SendNotificationRequest request) {
        // Service 内部会：更新任务状态 + 写发送日志。
        return proactiveService.sendNotification(request);
    }

    /**
     * 查询待发通知任务列表。
     *
     * <p>接口：http://localhost:18081/api/v1/cs/proactive/notifications/pending?tenantId=1</p>
     *
     * <p>body：无</p>
     */
    @GetMapping("/notifications/pending")
    public List<NotificationTaskResponse> pendingTasks(@RequestParam("tenantId") Long tenantId) {
        return proactiveService.listPendingTasks(tenantId);
    }

    /**
     * 查询某任务的所有发送日志。
     *
     * <p>接口：http://localhost:18081/api/v1/cs/proactive/notifications/{taskId}/logs?tenantId=1</p>
     *
     * <p>body：无</p>
     */
    @GetMapping("/notifications/{taskId}/logs")
    public List<Map<String, Object>> taskLogs(@PathVariable("taskId") Long taskId,
                                               @RequestParam("tenantId") Long tenantId) {
        return proactiveService.listLogs(tenantId, taskId);
    }
}
