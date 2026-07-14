package com.example.aiagent.customer.proactive.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.example.aiagent.customer.proactive.dto.NotificationTaskResponse;
import com.example.aiagent.customer.proactive.dto.SendNotificationRequest;
import com.example.aiagent.customer.proactive.dto.SendNotificationResponse;
import com.example.aiagent.customer.proactive.dto.TriggerEventRequest;
import com.example.aiagent.customer.proactive.entity.CsNotificationLogEntity;
import com.example.aiagent.customer.proactive.entity.CsNotificationTaskEntity;
import com.example.aiagent.customer.proactive.entity.CsProactiveEventEntity;
import com.example.aiagent.customer.proactive.entity.CsProactiveRuleEntity;
import com.example.aiagent.customer.proactive.mapper.CsNotificationLogMapper;
import com.example.aiagent.customer.proactive.mapper.CsNotificationTaskMapper;
import com.example.aiagent.customer.proactive.mapper.CsProactiveEventMapper;
import com.example.aiagent.customer.proactive.mapper.CsProactiveRuleMapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 阶段 12 主动服务提醒核心服务。
 *
 * <p>这个类把客服从「被动响应」升级为「主动服务」。核心流程：</p>
 *
 * <pre>
 * 业务事件（物流延迟/材料缺失/服务到期）
 *   → 记录 cs_proactive_event
 *   → 匹配 cs_proactive_rule（按 eventType 找 ACTIVE 规则）
 *   → 生成 cs_notification_task（PENDING 状态，含渠道和内容）
 *   → 手动或定时触发发送
 *   → 写 cs_notification_log（SENT/FAILED）
 *   → 更新 task 状态
 * </pre>
 *
 * <p>适用场景：物流超过 48 小时未更新、理赔材料缺失、服务即将到期、续费提醒、预约提醒。</p>
 *
 * <p>关键设计：
 * <ul>
 *   <li>规则匹配：按 eventType 找同租户的 ACTIVE 规则，从 action_json 提取渠道和模板。</li>
 *   <li>渠道适配：SMS/EMAIL/WECHAT/IN_APP 四种渠道，阶段 12 用模拟发送（写日志，不真发）。</li>
 *   <li>审计完整：event → task → log 三表串联，每次发送追加不可篡改日志。</li>
 * </ul>
 * </p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ProactiveService {

    private static final DateTimeFormatter TASK_NO_FORMATTER = DateTimeFormatter.ofPattern("yyyyMMddHHmmssSSS");

    // 事件状态。
    private static final String EVENT_PENDING = "PENDING";
    private static final String EVENT_PROCESSED = "PROCESSED";

    // 任务状态。
    private static final String TASK_PENDING = "PENDING";
    private static final String TASK_SENT = "SENT";
    private static final String TASK_FAILED = "FAILED";

    // 日志发送状态。
    private static final String LOG_SENT = "SENT";
    private static final String LOG_FAILED = "FAILED";

    // 默认渠道和模板（当规则没配 action_json 时兜底）。
    private static final String DEFAULT_CHANNEL = "IN_APP";

    private final CsProactiveRuleMapper ruleMapper;
    private final CsProactiveEventMapper eventMapper;
    private final CsNotificationTaskMapper taskMapper;
    private final CsNotificationLogMapper logMapper;
    private final ObjectMapper objectMapper;

    // ============================================================
    // 1. 触发事件 + 规则匹配 + 生成通知任务
    // ============================================================

    /**
     * 触发一个主动服务事件，自动匹配规则并生成通知任务。
     *
     * <p>调用时机：业务系统检测到需要主动提醒的情况（如物流延迟、材料缺失）。
     * 关键副作用：写 cs_proactive_event（PENDING→PROCESSED）+ cs_notification_task（PENDING）。</p>
     */
    @Transactional
    public NotificationTaskResponse triggerEvent(TriggerEventRequest request) {
        LocalDateTime now = LocalDateTime.now();

        // 第 1 步：记录事件。
        CsProactiveEventEntity event = new CsProactiveEventEntity();
        event.setTenantId(request.tenantId());
        event.setEventType(request.eventType());
        event.setBusinessRefType(request.businessRefType());
        event.setBusinessRefId(request.businessRefId());
        event.setEventStatus(EVENT_PENDING);
        event.setEventPayload(toJson(Map.of(
                "customerId", request.customerId() == null ? 0 : request.customerId(),
                "triggerAt", now.toString()
        )));
        event.setCreatedAt(now);
        event.setUpdatedAt(now);
        eventMapper.insert(event);

        // 第 2 步：匹配规则（按 eventType 找同租户 ACTIVE 规则）。
        CsProactiveRuleEntity rule = ruleMapper.selectOne(new LambdaQueryWrapper<CsProactiveRuleEntity>()
                .eq(CsProactiveRuleEntity::getTenantId, request.tenantId())
                .eq(CsProactiveRuleEntity::getRuleStatus, "ACTIVE")
                .eq(CsProactiveRuleEntity::getRuleType, request.eventType())
                .last("LIMIT 1"));

        // 兼容种子数据的 rule_type（DELAY/MATERIAL/EXPIRE）。
        if (rule == null) {
            rule = ruleMapper.selectOne(new LambdaQueryWrapper<CsProactiveRuleEntity>()
                    .eq(CsProactiveRuleEntity::getTenantId, request.tenantId())
                    .eq(CsProactiveRuleEntity::getRuleStatus, "ACTIVE")
                    .last("LIMIT 1"));
        }

        // 第 3 步：从规则提取渠道和内容模板。
        String channel = DEFAULT_CHANNEL;
        String templateCode = "GENERAL_NOTICE";
        String contentText = buildDefaultContent(request);

        if (rule != null) {
            event.setRuleId(rule.getId());
            Map<String, Object> action = parseJson(rule.getActionJson());
            if (action != null && action.containsKey("channel")) {
                channel = action.get("channel").toString();
            }
            if (action != null && action.containsKey("template")) {
                templateCode = action.get("template").toString();
            }
            contentText = buildContentFromRule(rule, request);
        }

        // 第 4 步：事件标记为已处理。
        event.setEventStatus(EVENT_PROCESSED);
        event.setUpdatedAt(LocalDateTime.now());
        eventMapper.updateById(event);

        // 第 5 步：生成通知任务（PENDING）。
        CsNotificationTaskEntity task = new CsNotificationTaskEntity();
        task.setTenantId(request.tenantId());
        task.setTaskNo("NT-" + request.tenantId() + "-" + TASK_NO_FORMATTER.format(now));
        task.setCustomerId(request.customerId());
        task.setChannelType(channel);
        task.setTemplateCode(templateCode);
        task.setTaskStatus(TASK_PENDING);
        task.setContentText(contentText);
        task.setPayloadJson(toJson(Map.of(
                "eventId", event.getId(),
                "ruleId", rule == null ? null : rule.getId(),
                "businessRefType", request.businessRefType(),
                "businessRefId", request.businessRefId() == null ? 0 : request.businessRefId()
        )));
        task.setScheduledAt(now);
        task.setCreatedAt(now);
        task.setUpdatedAt(now);
        taskMapper.insert(task);

        return toTaskResponse(task);
    }

    // ============================================================
    // 2. 发送通知（模拟发送 + 写日志）
    // ============================================================

    /**
     * 发送一个待发通知任务（模拟发送，不真发短信/邮件）。
     *
     * <p>调用时机：手动触发发送，或后续接入定时任务批量发送。
     * 关键副作用：更新 task 状态（SENT/FAILED）+ 追加 cs_notification_log。</p>
     */
    @Transactional
    public SendNotificationResponse sendNotification(SendNotificationRequest request) {
        CsNotificationTaskEntity task = taskMapper.selectById(request.taskId());
        if (task == null || !request.tenantId().equals(task.getTenantId())) {
            throw new IllegalArgumentException("通知任务不存在或不属于当前租户 taskId=" + request.taskId());
        }
        if (!TASK_PENDING.equals(task.getTaskStatus())) {
            throw new IllegalStateException("任务状态不是 PENDING，无法发送（当前=" + task.getTaskStatus() + "）");
        }

        LocalDateTime now = LocalDateTime.now();
        String sendStatus = LOG_SENT;
        String errorMessage = null;

        // 模拟发送：阶段 12 不接真实渠道，只写日志。
        // 真实系统这里会调 SMS/EMAIL/WECHAT 的外部 API。
        try {
            // 模拟：90% 成功率。
            if (Math.random() < 0.1) {
                throw new RuntimeException("模拟渠道发送超时");
            }
        } catch (RuntimeException e) {
            sendStatus = LOG_FAILED;
            errorMessage = e.getMessage();
        }

        // 更新任务状态。
        task.setTaskStatus(LOG_SENT.equals(sendStatus) ? TASK_SENT : TASK_FAILED);
        task.setSentAt(LOG_SENT.equals(sendStatus) ? now : null);
        task.setUpdatedAt(now);
        taskMapper.updateById(task);

        // 追加发送日志（不可篡改）。
        CsNotificationLogEntity logEntry = new CsNotificationLogEntity();
        logEntry.setTenantId(request.tenantId());
        logEntry.setNotificationTaskId(task.getId());
        logEntry.setSendStatus(sendStatus);
        logEntry.setProvider("mock-provider");
        logEntry.setProviderMessageId(LOG_SENT.equals(sendStatus) ? "MSG-" + UUID.randomUUID().toString().substring(0, 8) : null);
        logEntry.setRequestJson(toJson(Map.of("channel", task.getChannelType(), "content", task.getContentText())));
        logEntry.setResponseJson(LOG_SENT.equals(sendStatus)
                ? toJson(Map.of("status", "ok"))
                : toJson(Map.of("status", "error", "message", errorMessage)));
        logEntry.setErrorMessage(errorMessage);
        logEntry.setCreatedAt(now);
        logMapper.insert(logEntry);

        String message = LOG_SENT.equals(sendStatus)
                ? "通知已发送（" + task.getChannelType() + "）"
                : "通知发送失败：" + errorMessage;
        return new SendNotificationResponse(task.getId(), task.getTaskStatus(), logEntry.getId(), message);
    }

    // ============================================================
    // 3. 查询
    // ============================================================

    /**
     * 查询待发通知任务列表。
     */
    public List<NotificationTaskResponse> listPendingTasks(Long tenantId) {
        return taskMapper.selectList(new LambdaQueryWrapper<CsNotificationTaskEntity>()
                .eq(CsNotificationTaskEntity::getTenantId, tenantId)
                .eq(CsNotificationTaskEntity::getTaskStatus, TASK_PENDING)
                .orderByAsc(CsNotificationTaskEntity::getScheduledAt)
                .last("LIMIT 20"))
                .stream()
                .map(this::toTaskResponse)
                .toList();
    }

    /**
     * 查询某任务的所有发送日志。
     */
    public List<Map<String, Object>> listLogs(Long tenantId, Long taskId) {
        return logMapper.selectList(new LambdaQueryWrapper<CsNotificationLogEntity>()
                .eq(CsNotificationLogEntity::getTenantId, tenantId)
                .eq(CsNotificationLogEntity::getNotificationTaskId, taskId)
                .orderByDesc(CsNotificationLogEntity::getCreatedAt))
                .stream()
                .map(l -> {
                    Map<String, Object> map = new LinkedHashMap<>();
                    map.put("logId", l.getId());
                    map.put("sendStatus", l.getSendStatus());
                    map.put("provider", l.getProvider());
                    map.put("providerMessageId", l.getProviderMessageId());
                    map.put("errorMessage", l.getErrorMessage());
                    map.put("createdAt", l.getCreatedAt() == null ? null : l.getCreatedAt().toString());
                    return map;
                })
                .toList();
    }

    // ============================================================
    // 辅助方法
    // ============================================================

    /**
     * 根据事件类型构造默认通知内容。
     */
    private String buildDefaultContent(TriggerEventRequest request) {
        return switch (request.eventType()) {
            case "LOGISTICS_DELAY", "DELAY" -> "您的订单物流已延迟，我们正在加急处理，请耐心等待。";
            case "MATERIAL_MISSING", "MATERIAL" -> "您的业务办理缺少部分材料，请尽快补充以确保及时处理。";
            case "SERVICE_EXPIRE", "EXPIRE" -> "您的服务即将到期，请及时续费以避免服务中断。";
            case "PAYMENT_DUE" -> "您有待处理的付款，请尽快完成支付。";
            default -> "您有一条新的服务提醒，请查看详情。";
        };
    }

    /**
     * 从规则的 ruleName + 事件信息构造更具体的通知内容。
     */
    private String buildContentFromRule(CsProactiveRuleEntity rule, TriggerEventRequest request) {
        String base = buildDefaultContent(request);
        return "【" + rule.getRuleName() + "】" + base;
    }

    private NotificationTaskResponse toTaskResponse(CsNotificationTaskEntity task) {
        return new NotificationTaskResponse(
                task.getId(), task.getTaskNo(), task.getChannelType(), task.getTaskStatus(),
                task.getContentText(), task.getScheduledAt(), task.getSentAt(), task.getCustomerId()
        );
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> parseJson(String json) {
        if (!StringUtils.hasText(json)) {
            return null;
        }
        try {
            return objectMapper.readValue(json, Map.class);
        } catch (Exception e) {
            return null;
        }
    }

    private String toJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception e) {
            return "{}";
        }
    }
}
