package com.example.aiagent.tool;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * 模拟发送通知工具。
 *
 * 这是第三阶段“业务动作型工具”的第一步。
 *
 * 前面几个工具更偏“查询”：
 * - getCurrentTime：读取服务器当前时间。
 * - calculate：计算表达式。
 * - queryUserById：查询数据库。
 * - queryOrderStatus：调用内部 REST API 查询订单。
 *
 * sendNotification 不一样，它代表“执行一个动作”。
 * 真实业务里，这类动作可能是：
 * - 发送短信。
 * - 发送邮件。
 * - 推送站内信。
 * - 创建工单。
 * - 修改订单状态。
 *
 * 学习阶段先不接真实短信/邮件服务，只做模拟发送。
 * 这样可以先理解动作型工具的参数设计、校验和审计边界，
 * 避免模型误触发真实外部副作用。
 *
 * 重要边界：
 * 当前工具只是模拟发送，所以可以直接执行。
 * 如果以后接入真实短信、邮件、付款、删数据、改状态，
 * 必须先加入“人工确认步骤”，不能让模型一句话就直接执行。
 */
@Component
@RequiredArgsConstructor
public class SendNotificationTool implements AiTool {

    private static final Set<String> ALLOWED_CHANNELS = Set.of("IN_APP", "EMAIL", "SMS");
    private static final Set<String> ALLOWED_TEMPLATE_CODES = Set.of(
            "ORDER_SHIPPED",
            "ORDER_DELIVERED",
            "ORDER_REFUND_APPROVED",
            "GENERAL_NOTICE"
    );
    private static final int MAX_RECIPIENT_LENGTH = 100;
    private static final int MAX_MESSAGE_LENGTH = 300;

    private final ObjectMapper objectMapper;

    @Override
    public String name() {
        // 工具名要稳定。
        // 模型会在 tool_calls.function.name 中返回这个值，
        // ToolRegistry 也会用这个名字找到当前 Java 工具。
        return "sendNotification";
    }

    @Override
    public String description() {
        // description 是写给模型看的“选择工具说明”。
        // 这里明确它是模拟发送，避免模型误以为已经接入真实短信/邮件平台。
        return "模拟发送业务通知。当用户明确要求通知某个用户、发送订单状态提醒或发送业务消息时使用。当前只模拟发送，不会真实发送短信或邮件。";
    }

    @Override
    public boolean isActionTool() {
        // sendNotification 是动作型工具，需要人工确认后才执行。
        // 查询型工具（如 getCurrentTime、queryOrderStatus）不需要确认。
        return true;
    }

    @Override
    public String buildConfirmMessage(JsonNode arguments) {
        // 生成一段人类可读的确认提示。
        // 这段文字会通过 ChatResponse 返回给用户，让用户决定是确认还是取消。
        String recipient = arguments.path("recipient").asText("（未指定）");
        String channel = arguments.path("channel").asText("（未指定）");
        String message = arguments.path("message").asText("（未指定）");

        return String.format(
                "即将执行发送通知操作：\n" +
                "  接收人：%s\n" +
                "  渠道：%s\n" +
                "  内容：%s\n" +
                "请确认是否执行？",
                recipient, channel, message
        );
    }

    @Override
    public Map<String, Object> parametersSchema() {
        // 这是模型生成参数时看到的 JSON Schema。
        //
        // 对动作型工具，参数要尽量结构化，不要只给一个自由文本 prompt。
        // 结构化参数的好处：
        // 1. 后端可以逐字段校验。
        // 2. 审计日志能清楚记录发给谁、用什么渠道、什么模板、什么内容。
        // 3. 后续接真实服务时，字段可以直接映射到短信/邮件/站内信接口。
        return Map.of(
                "type", "object",
                "properties", Map.of(
                        "recipient", Map.of(
                                "type", "string",
                                "description", "通知接收人。可以是用户 ID、用户名、脱敏手机号或邮箱，例如 user:1、张三、138****5678。"
                        ),
                        "channel", Map.of(
                                "type", "string",
                                "description", "通知渠道，只能是 IN_APP、EMAIL、SMS 之一。学习阶段只是模拟渠道，不会真实发送。"
                        ),
                        "templateCode", Map.of(
                                "type", "string",
                                "description", "通知模板编码，只能是 ORDER_SHIPPED、ORDER_DELIVERED、ORDER_REFUND_APPROVED、GENERAL_NOTICE 之一。"
                        ),
                        "message", Map.of(
                                "type", "string",
                                "description", "通知正文，必须是已经确认过的业务事实，不要编造订单状态、时间或用户信息。"
                        )
                ),
                "required", List.of("recipient", "channel", "templateCode", "message"),
                "additionalProperties", false
        );
    }

    @Override
    public String execute(JsonNode arguments) {
        // execute 是后端真正执行动作的地方。
        //
        // 注意学习重点：
        // tools schema 只是告诉模型“应该怎么传参数”，
        // 但模型输出仍然是不可信外部输入。
        // 所以后端必须重新读取、校验和规范化每个字段。
        NotificationCommand command = readAndValidateCommand(arguments);

        // 当前阶段只模拟发送，不调用真实外部服务。
        //
        // 为什么仍然返回 notificationId：
        // 企业系统里动作型工具通常需要一个业务流水号，
        // 方便后续查日志、查状态、排查“到底有没有执行过”。
        Map<String, Object> result = Map.of(
                "sent", true,
                "simulation", true,
                "notificationId", "mock_notify_" + UUID.randomUUID(),
                "recipient", command.recipient(),
                "channel", command.channel(),
                "templateCode", command.templateCode(),
                "message", command.message(),
                "sentAt", LocalDateTime.now().toString(),
                "warning", "当前为学习阶段模拟发送，未调用真实短信、邮件或站内信服务"
        );

        return writeJson(result);
    }

    /**
     * 读取并校验模型生成的工具参数。
     *
     * 这里特意拆成一个方法，是为了让你阅读时能清楚看到动作型工具的固定套路：
     * 1. 读取必填字段。
     * 2. 对字符串做 trim。
     * 3. 对枚举字段做白名单校验。
     * 4. 对自由文本做长度限制。
     * 5. 返回一个后端内部使用的命令对象。
     */
    private NotificationCommand readAndValidateCommand(JsonNode arguments) {
        String recipient = readRequiredText(arguments, "recipient", MAX_RECIPIENT_LENGTH);
        String channel = readRequiredText(arguments, "channel", 20).toUpperCase(Locale.ROOT);
        String templateCode = readRequiredText(arguments, "templateCode", 50).toUpperCase(Locale.ROOT);
        String message = readRequiredText(arguments, "message", MAX_MESSAGE_LENGTH);

        if (!ALLOWED_CHANNELS.contains(channel)) {
            throw new IllegalArgumentException("sendNotification 工具参数 channel 只能是 IN_APP、EMAIL、SMS");
        }

        if (!ALLOWED_TEMPLATE_CODES.contains(templateCode)) {
            throw new IllegalArgumentException("sendNotification 工具参数 templateCode 不支持：" + templateCode);
        }

        return new NotificationCommand(recipient, channel, templateCode, message);
    }

    /**
     * 读取必填字符串字段。
     *
     * 这里没有相信 JSON Schema 的 required。
     * 原因是：Schema 是给模型看的约束，后端校验才是真正的业务边界。
     */
    private String readRequiredText(JsonNode arguments, String fieldName, int maxLength) {
        JsonNode field = arguments.path(fieldName);
        if (!field.isTextual() || !StringUtils.hasText(field.asText())) {
            throw new IllegalArgumentException("sendNotification 工具缺少必填参数 " + fieldName);
        }

        String value = field.asText().trim();
        if (value.length() > maxLength) {
            throw new IllegalArgumentException("sendNotification 工具参数 " + fieldName + " 长度不能超过 " + maxLength);
        }

        return value;
    }

    private String writeJson(Map<String, Object> result) {
        try {
            return objectMapper.writeValueAsString(result);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("通知工具结果序列化失败", exception);
        }
    }

    /**
     * 后端内部命令对象。
     *
     * 它和模型传入的 JsonNode 不是一回事：
     * - JsonNode 是外部输入，不能直接信任。
     * - NotificationCommand 是校验后的内部数据，可以放心交给后续业务逻辑。
     */
    private record NotificationCommand(
            String recipient,
            String channel,
            String templateCode,
            String message
    ) {
    }
}
