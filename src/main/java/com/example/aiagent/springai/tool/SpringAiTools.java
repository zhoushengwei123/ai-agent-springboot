package com.example.aiagent.springai.tool;

import com.example.aiagent.dto.InternalOrderResponse;
import com.example.aiagent.dto.SearchResult;
import com.example.aiagent.entity.DemoUserEntity;
import com.example.aiagent.mapper.DemoUserMapper;
import com.example.aiagent.service.HybridSearchService;
import com.example.aiagent.tool.SendNotificationTool;
import com.example.aiagent.tool.SafeCalculator;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.client.RestClient;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Spring AI 版工具集合（第 2 阶段：用 @Tool 注解重写）。
 *
 * 职责：
 *   把手写版工具（GetCurrentTimeTool、CalculateTool）用 Spring AI 2.0 的 @Tool 注解重写，
 *   作为对照基准，理解框架如何抽象工具调用。
 *
 * 和手写版的对照（双轨并存的核心）：
 *   ┌──────────────────────────────────────────────────────────────┐
 *   │ 手写版（AiTool 接口）           Spring AI 版（@Tool 注解）     │
 *   │   name() 方法                   @Tool(name=...)               │
 *   │   description() 方法            @Tool(description=...)        │
 *   │   parametersSchema() 手写 Map   @ToolParam 自动生成 schema    │
 *   │   execute(JsonNode) 方法        普通方法，参数即 schema 参数  │
 *   │   返回 String（JSON）           返回任意对象，框架序列化      │
 *   │   → AgentExecutor 手动调用      → ToolCallingAdvisor 自动调用 │
 *   └──────────────────────────────────────────────────────────────┘
 *
 * Spring AI 2.0 @Tool 的关键认知：
 *   1. @Tool 注解在方法上，Spring AI 自动扫描并生成 JSON Schema
 *   2. 不用手写 parametersSchema() —— 方法参数就是 schema 参数
 *   3. @ToolParam 给参数加描述（写进 schema 的 description 字段）
 *   4. 返回值自动序列化（不用手动 objectMapper.writeValueAsString）
 *   5. ChatClient.tools(this) 把这些方法注册成 ToolCallback
 *   6. ToolCallingAdvisor 自动管理"模型决定调工具 → 执行 → 结果喂回模型"的循环
 *
 * 为什么执行逻辑复用手写版的 SafeCalculator：
 *   - SafeCalculator 是经过测试的安全表达式求值器（防注入）
 *   - 双轨共用核心逻辑，避免重复实现
 *   - 这体现"声明方式不同，执行逻辑一致"——工具的本质没变，变的只是声明方式
 *
 * 协作：
 *   - SafeCalculator：复用手写版的安全计算逻辑
 *   - ChatClient：通过 .tools(springAiTools) 注册这些 @Tool 方法
 */
@Component
public class SpringAiTools {

    private static final ZoneId DEFAULT_ZONE_ID = ZoneId.of("Asia/Shanghai");
    private static final DateTimeFormatter FORMATTER = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final int MAX_KNOWLEDGE_QUERY_LENGTH = 500;
    private static final int DEFAULT_TOP_K = 3;
    private static final int MAX_TOP_K = 5;
    private static final Pattern ORDER_NO_PATTERN = Pattern.compile("^[A-Za-z0-9_-]{3,40}$");
    private static final Set<String> ALLOWED_CHANNELS = Set.of("IN_APP", "EMAIL", "SMS");
    private static final Set<String> ALLOWED_TEMPLATE_CODES = Set.of(
            "ORDER_SHIPPED",
            "ORDER_DELIVERED",
            "ORDER_REFUND_APPROVED",
            "GENERAL_NOTICE"
    );

    private final ObjectMapper objectMapper;
    private final DemoUserMapper demoUserMapper;
    private final HybridSearchService hybridSearchService;
    private final RestClient.Builder restClientBuilder;
    private final com.example.aiagent.config.InternalApiProperties internalApiProperties;
    private final SendNotificationTool sendNotificationTool;

    public SpringAiTools(ObjectMapper objectMapper,
                         DemoUserMapper demoUserMapper,
                         HybridSearchService hybridSearchService,
                         RestClient.Builder restClientBuilder,
                         com.example.aiagent.config.InternalApiProperties internalApiProperties,
                         SendNotificationTool sendNotificationTool) {
        this.objectMapper = objectMapper;
        this.demoUserMapper = demoUserMapper;
        this.hybridSearchService = hybridSearchService;
        this.restClientBuilder = restClientBuilder;
        this.internalApiProperties = internalApiProperties;
        this.sendNotificationTool = sendNotificationTool;
    }

    /**
     * 查询当前时间工具（@Tool 版）。
     *
     * 对比手写版 GetCurrentTimeTool：
     *   手写：implements AiTool，重写 name()/description()/parametersSchema()/execute(JsonNode)
     *   本版：@Tool 注解描述工具，方法体就是 execute，无参数所以不用 @ToolParam
     *
     * 注意返回类型：手写版返回 String（JSON），@Tool 版返回 String，
     * ToolCallingAdvisor 会把它包成 tool 消息喂回模型。
     *
     * @return 当前时间的 JSON 字符串（timezone + currentTime）
     */
    @Tool(name = "getCurrentTime",
            description = "查询服务器当前时间。当用户询问现在几点、今天日期、当前时间时使用。")
    public String getCurrentTime() {
        LocalDateTime now = LocalDateTime.now(DEFAULT_ZONE_ID);

        // 复用手写版的返回结构（timezone + currentTime），保证双轨行为一致。
        ObjectNode result = objectMapper.createObjectNode();
        result.put("timezone", DEFAULT_ZONE_ID.getId());
        result.put("currentTime", now.format(FORMATTER));
        return result.toString();
    }

    /**
     * 四则运算工具（@Tool 版）。
     *
     * 对比手写版 CalculateTool：
     *   手写：parametersSchema() 手写 expression 参数的 Map schema
     *   本版：@ToolParam(description=...) 直接标注在方法参数上，框架自动生成 schema
     *
     * 关键差异（@Tool 的核心便利）：
     *   - 手写版要从 JsonNode 里手动取 expression 参数，还要校验类型/非空
     *   - @Tool 版方法参数 expression 直接就是 String，框架自动从模型参数反序列化
     *   - 参数校验（required 等）由框架从 @ToolParam 的 required 属性生成
     *
     * @param expression 四则运算表达式（参数即 schema 参数，@ToolParam 生成描述）
     * @return 计算结果的 JSON 字符串（expression + result）
     */
    @Tool(name = "calculate",
            description = "执行安全的四则运算。仅支持数字、加减乘除、小数和括号，例如 128 * 36 + 520。")
    public String calculate(
            @ToolParam(description = "要计算的四则运算表达式。只允许数字、+、-、*、/、小数点、空格和括号。")
            String expression) {

        // 第 1 步：复用手写版 SafeCalculator 的安全求值逻辑（防注入，不用 eval）。
        // 这是双轨共用的核心——声明方式变了，执行逻辑不变。
        SafeCalculator calculator = new SafeCalculator();
        BigDecimal result = calculator.calculate(expression);

        // 第 2 步：构造返回结果（和手写版结构一致：expression + result）。
        ObjectNode toolResult = objectMapper.createObjectNode();
        toolResult.put("expression", expression);
        toolResult.put("result", result.toPlainString());
        return toolResult.toString();
    }

    /**
     * 根据用户 ID 查询演示用户信息（@Tool 版）。
     *
     * <p>为什么第 5 阶段要把这个工具补进 SpringAiTools：
     * 单靠 getCurrentTime/calculate 只能演示“单步工具调用”，无法学习 ReAct Agent 的多步组合。
     * queryUserById + queryKnowledge + sendNotification 能组成典型业务链路：
     * 先查用户，再查制度，最后准备通知。</p>
     *
     * <p>安全边界：
     * 这里和手写 QueryUserByIdTool 保持一致，不把 DemoUserEntity 原样返回给模型，
     * 手机号和邮箱只返回脱敏字段。</p>
     */
    @Tool(name = "queryUserById",
            description = "根据用户 ID 查询演示用户信息。当用户明确提供用户 ID 并要求查询用户资料时使用。")
    public String queryUserById(
            @ToolParam(description = "要查询的用户 ID，必须是正整数。")
            Long userId) {
        if (userId == null || userId <= 0) {
            throw new IllegalArgumentException("queryUserById 工具参数 userId 必须是正整数");
        }

        DemoUserEntity user = demoUserMapper.selectById(userId);
        if (user == null) {
            return writeJson(Map.of(
                    "found", false,
                    "userId", userId,
                    "message", "未查询到该用户"
            ));
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("found", true);
        result.put("id", user.getId());
        result.put("name", user.getName());
        result.put("department", user.getDepartment());
        result.put("status", user.getStatus());
        result.put("maskedPhone", maskPhone(user.getPhone()));
        result.put("maskedEmail", maskEmail(user.getEmail()));
        return writeJson(result);
    }

    /**
     * 查询订单状态（@Tool 版）。
     *
     * <p>实现方式复用现有内部 REST API，而不是直接查数据库。
     * 这是为了保留“Agent 调用已有业务系统”的真实工程形态：很多企业系统里，
     * Agent 不应该越过服务边界直接读别的系统数据库。</p>
     */
    @Tool(name = "queryOrderStatus",
            description = "根据订单号查询订单状态。当用户明确提供订单号并询问订单进度、发货状态、签收状态时使用。")
    public String queryOrderStatus(
            @ToolParam(description = "订单号，例如 SO202604300001。只允许字母、数字、下划线和中划线。")
            String orderNo) {
        String normalizedOrderNo = readOrderNo(orderNo);

        RestClient restClient = restClientBuilder
                .baseUrl(internalApiProperties.baseUrl())
                .defaultHeader("Content-Type", MediaType.APPLICATION_JSON_VALUE)
                .build();

        InternalOrderResponse orderResponse = restClient.get()
                .uri(uriBuilder -> uriBuilder
                        .path("/internal/orders/{orderNo}")
                        .build(normalizedOrderNo))
                .retrieve()
                .body(InternalOrderResponse.class);

        if (orderResponse == null) {
            throw new IllegalStateException("订单系统响应为空");
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("found", orderResponse.found());
        result.put("orderNo", orderResponse.orderNo());
        if (!orderResponse.found()) {
            result.put("message", "未查询到该订单");
            return writeJson(result);
        }
        result.put("customerId", orderResponse.customerId());
        result.put("status", orderResponse.status());
        result.put("statusText", orderResponse.statusText());
        result.put("receiverMaskedName", orderResponse.receiverMaskedName());
        result.put("receiverMaskedPhone", orderResponse.receiverMaskedPhone());
        result.put("paidAt", orderResponse.paidAt());
        result.put("shippedAt", orderResponse.shippedAt());
        result.put("deliveredAt", orderResponse.deliveredAt());
        return writeJson(result);
    }

    /**
     * 查询公司知识库（@Tool 版）。
     *
     * <p>本工具把第 4 阶段的混合检索能力接进 Agent。
     * 区别在于：RAG chat 是“每次都先检索再回答”，Agent 工具是“模型判断需要时才检索”，
     * 因此更适合多步业务任务。</p>
     */
    @Tool(name = "queryKnowledge",
            description = "查询企业知识库（员工手册、考勤制度、请假制度、报销制度、售后退款规则、客户通知模板等）。当用户询问公司制度、年假天数、报销流程、考勤规则、薪酬福利、售后退款条件、客户通知措辞等问题时使用。")
    public String queryKnowledge(
            @ToolParam(description = "要查询的问题，例如'年假有几天'或'报销审批流程'。")
            String query,
            @ToolParam(required = false, description = "返回的检索结果数量，默认 3，最大 5。")
            Integer topK) {
        if (!StringUtils.hasText(query)) {
            throw new IllegalArgumentException("queryKnowledge 工具缺少必填参数 query");
        }
        String normalizedQuery = query.trim();
        if (normalizedQuery.length() > MAX_KNOWLEDGE_QUERY_LENGTH) {
            throw new IllegalArgumentException("queryKnowledge 工具参数 query 长度不能超过 "
                    + MAX_KNOWLEDGE_QUERY_LENGTH);
        }

        int normalizedTopK = topK == null ? DEFAULT_TOP_K : topK;
        if (normalizedTopK < 1) {
            normalizedTopK = DEFAULT_TOP_K;
        }
        if (normalizedTopK > MAX_TOP_K) {
            normalizedTopK = MAX_TOP_K;
        }

        List<SearchResult> results = hybridSearchService.search(normalizedQuery, normalizedTopK);
        Map<String, Object> output = new LinkedHashMap<>();
        output.put("query", normalizedQuery);
        output.put("found", results != null && !results.isEmpty());
        output.put("count", results == null ? 0 : results.size());

        if (results != null && !results.isEmpty()) {
            List<Map<String, Object>> items = new ArrayList<>();
            for (int i = 0; i < results.size(); i++) {
                SearchResult result = results.get(i);
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("rank", i + 1);
                item.put("source", result.getSource());
                item.put("content", result.getContent());
                item.put("similarity", Math.round(result.getSimilarity() * 10000) / 10000.0);
                items.add(item);
            }
            output.put("results", items);
        }
        return writeJson(output);
    }

    /**
     * 模拟发送通知（@Tool 版）。
     *
     * <p>注意：
     * 这是动作型工具。SpringAiReActExecutor 会在执行前识别 ToolGateway 的风险等级；
     * 默认配置 agent.allow-action-tool-in-loop=false 时不会直接调用本方法，而是创建
     * pending_action 等待用户确认。保留 @Tool 方法是为了让模型能“看见”这个工具，
     * 并生成结构化参数。</p>
     */
    @Tool(name = "sendNotification",
            description = "模拟发送业务通知。当用户明确要求通知某个用户、发送订单状态提醒或发送业务消息时使用。当前只模拟发送，不会真实发送短信或邮件。")
    public String sendNotification(
            @ToolParam(description = "通知接收人。可以是用户 ID、用户名、脱敏手机号或邮箱，例如 user:1、张三、138****5678。")
            String recipient,
            @ToolParam(description = "通知渠道，只能是 IN_APP、EMAIL、SMS 之一。")
            String channel,
            @ToolParam(description = "通知模板编码，只能是 ORDER_SHIPPED、ORDER_DELIVERED、ORDER_REFUND_APPROVED、GENERAL_NOTICE 之一。")
            String templateCode,
            @ToolParam(description = "通知正文，必须是已经确认过的业务事实，不要编造订单状态、时间或用户信息。")
            String message) {
        // 第 1 步：后端仍然做白名单校验。
        // @ToolParam 只是给模型看的 schema 描述，不是安全边界。
        String normalizedChannel = requireText(channel, "channel", 20).toUpperCase(Locale.ROOT);
        String normalizedTemplateCode = requireText(templateCode, "templateCode", 50).toUpperCase(Locale.ROOT);
        String normalizedRecipient = requireText(recipient, "recipient", 100);
        String normalizedMessage = requireText(message, "message", 300);

        if (!ALLOWED_CHANNELS.contains(normalizedChannel)) {
            throw new IllegalArgumentException("sendNotification 工具参数 channel 只能是 IN_APP、EMAIL、SMS");
        }
        if (!ALLOWED_TEMPLATE_CODES.contains(normalizedTemplateCode)) {
            throw new IllegalArgumentException("sendNotification 工具参数 templateCode 不支持：" + normalizedTemplateCode);
        }

        // 第 2 步：复用手写版 SendNotificationTool 的 execute 逻辑。
        // 这样 Spring AI 版和手写版的业务行为一致，只是工具声明方式不同。
        ObjectNode arguments = objectMapper.createObjectNode();
        arguments.put("recipient", normalizedRecipient);
        arguments.put("channel", normalizedChannel);
        arguments.put("templateCode", normalizedTemplateCode);
        arguments.put("message", normalizedMessage);
        return sendNotificationTool.execute(arguments);
    }

    /**
     * finish 工具：模型显式结束任务。
     *
     * <p>这个方法通常不会真的执行，因为 SpringAiReActExecutor 在看到 toolName=finish 时
     * 会直接读取 answer 并结束循环。仍然声明为 @Tool，是为了让 Spring AI 自动生成 schema
     * 并暴露给模型。</p>
     */
    @Tool(name = "finish",
            description = "当你已经收集到足够信息可以给用户最终回答时，调用此工具结束任务。")
    public String finish(
            @ToolParam(description = "给用户的最终自然语言回答。")
            String answer) {
        return writeJson(Map.of("answer", answer == null ? "" : answer));
    }

    private String readOrderNo(String orderNo) {
        if (!StringUtils.hasText(orderNo)) {
            throw new IllegalArgumentException("queryOrderStatus 工具缺少必填参数 orderNo");
        }
        String normalized = orderNo.trim();
        if (!ORDER_NO_PATTERN.matcher(normalized).matches()) {
            throw new IllegalArgumentException("queryOrderStatus 工具参数 orderNo 格式不合法");
        }
        return normalized;
    }

    private String requireText(String value, String fieldName, int maxLength) {
        if (!StringUtils.hasText(value)) {
            throw new IllegalArgumentException("sendNotification 工具缺少必填参数 " + fieldName);
        }
        String normalized = value.trim();
        if (normalized.length() > maxLength) {
            throw new IllegalArgumentException("sendNotification 工具参数 " + fieldName + " 长度不能超过 " + maxLength);
        }
        return normalized;
    }

    private String maskPhone(String phone) {
        if (phone == null || phone.length() < 7) {
            return null;
        }
        return phone.substring(0, 3) + "****" + phone.substring(phone.length() - 4);
    }

    private String maskEmail(String email) {
        if (email == null || !email.contains("@")) {
            return null;
        }
        int atIndex = email.indexOf('@');
        String namePart = email.substring(0, atIndex);
        String domainPart = email.substring(atIndex);
        if (namePart.length() <= 1) {
            return "*" + domainPart;
        }
        return namePart.charAt(0) + "***" + domainPart;
    }

    private String writeJson(Map<String, Object> result) {
        try {
            return objectMapper.writeValueAsString(result);
        } catch (Exception exception) {
            throw new IllegalStateException("Spring AI 工具结果序列化失败", exception);
        }
    }
}
