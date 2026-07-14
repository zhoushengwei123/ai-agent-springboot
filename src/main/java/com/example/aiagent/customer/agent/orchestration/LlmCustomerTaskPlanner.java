package com.example.aiagent.customer.agent.orchestration;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 使用 Spring AI 2.0 Structured Output 的多意图语义 Planner。
 *
 * <p>本类只负责“把一句用户消息解释成候选 TaskDraft”，不查数据库、不调用 Tool、不决定 Spring Bean，
 * 也不拥有最终安全决策。模型输出随后必须经过 {@link CustomerTaskCompletenessGate} 和
 * {@link CustomerTaskDispatcher}，这体现“LLM 负责语义候选，后端负责权限和状态”的生产边界。</p>
 */
@Component
public class LlmCustomerTaskPlanner {

    private final CustomerMultiIntentProperties properties;
    private final ChatClient chatClient;

    /**
     * 构造多意图 Planner 专用 ChatClient。
     *
     * @param properties 多意图配置。
     * @param chatClientBuilder Spring AI 自动配置的 Builder；此处构造独立 system prompt，避免普通对话 Prompt 污染规划。
     */
    public LlmCustomerTaskPlanner(CustomerMultiIntentProperties properties,
                                  ChatClient.Builder chatClientBuilder) {
        this.properties = properties;
        this.chatClient = chatClientBuilder.defaultSystem(buildSystemPrompt()).build();
    }

    /**
     * 调用模型生成结构化候选计划。
     *
     * @param originalQuery 用户原文。
     * @param rewrittenQuery Query Rewrite 后文本。
     * @param overallIntent 前置整体意图。
     * @param memorySummary 会话摘要，只用于指代理解，不能成为订单授权来源。
     * @param allowedOrderNos 后端可信订单白名单。
     * @return 已做基础清洗的候选计划；完整性和 Agent 路由尚未完成。
     */
    public CustomerTaskPlan plan(String originalQuery,
                                 String rewrittenQuery,
                                 String overallIntent,
                                 String memorySummary,
                                 List<String> allowedOrderNos) {
        // 第 1 步：通过 entity(...) 强制收敛到 Java record。
        // validateSchema 会在结构错误时让 Spring AI 自动携带校验错误重试，避免手写 JSON 剥壳代码。
        PlannerDraft draft = chatClient.prompt()
                .user(buildUserPrompt(originalQuery, rewrittenQuery, overallIntent, memorySummary, allowedOrderNos))
                .options(OpenAiChatOptions.builder().temperature(properties.getTemperature()))
                .call()
                .entity(PlannerDraft.class, spec -> {
                    spec.validateSchema();
                    if (properties.isUseProviderStructuredOutput()) {
                        spec.useProviderStructuredOutput();
                    }
                });

        if (draft == null || draft.tasks() == null || draft.tasks().isEmpty()) {
            throw new IllegalStateException("Planner 没有返回任何 task，禁止静默进入执行");
        }

        // 第 2 步：把模型草稿转换为项目协议。taskId、Agent 和 Tool 都由后端生成，不采信模型字符串。
        List<CustomerTaskSpec> tasks = new ArrayList<>();
        int index = 1;
        for (TaskDraft task : draft.tasks()) {
            if (task == null || task.taskType() == null || !StringUtils.hasText(task.normalizedQuery())) {
                continue;
            }
            CustomerTaskType type = task.taskType();
            boolean requiresApproval = isAction(type);
            boolean requiresOrderNo = requiresOrderNo(type);
            String orderNo = selectAllowedOrderNo(task.orderNos(), allowedOrderNos);

            Map<String, String> businessKeys = new LinkedHashMap<>();
            if (orderNo != null) {
                businessKeys.put("orderNo", orderNo);
            }
            CustomerTaskStatus status = type == CustomerTaskType.UNKNOWN
                    || task.confidence() < properties.getMinTaskConfidence()
                    || (requiresOrderNo && orderNo == null)
                    ? CustomerTaskStatus.NEED_CLARIFICATION
                    : CustomerTaskStatus.PENDING;

            tasks.add(new CustomerTaskSpec(
                    "task-" + index,
                    index,
                    safeText(task.sourceSpan(), task.normalizedQuery()),
                    type,
                    CustomerAgentRole.UNASSIGNED,
                    task.normalizedQuery().trim(),
                    requiresOrderNo ? List.of("orderNo") : List.of(),
                    Map.copyOf(businessKeys),
                    requiresApproval,
                    clamp(task.confidence()),
                    status,
                    List.of(),
                    safeText(task.reason(), "LLM 结构化拆分")
            ));
            index++;
        }
        if (tasks.isEmpty()) {
            throw new IllegalStateException("Planner 返回的 task 均不合法，禁止继续执行");
        }

        return new CustomerTaskPlan(
                "v1",
                originalQuery,
                tasks.size() > 1,
                "LLM",
                clamp(draft.confidence()),
                false,
                List.of("等待 TaskCompletenessGate 校验原始诉求覆盖"),
                List.copyOf(tasks)
        );
    }

    /** Planner 的固定角色协议。 */
    private String buildSystemPrompt() {
        return """
                你是企业电商客服系统的 MultiIntentPlanner，只负责拆分任务，不回答用户、不调用工具、不决定 Java Bean。

                规则：
                1. 用户有几个可独立完成的诉求，就输出几个 task；最多输出 5 个，不能合并后遗漏。
                2. sourceSpan 必须摘录用户原文，normalizedQuery 才可以规范化。
                3. 只能选择 schema 中给定的 taskType；无法确认就选 UNKNOWN。
                4. “能退吗/是否可退”是 RETURN_ELIGIBILITY；“我要退/帮我退款”是 AFTER_SALES_ACTION。
                5. “退款多久到账”是 REFUND_POLICY；“帮我开发票”是 INVOICE_ACTION；“开票需要什么材料”是 INVOICE_QUERY。
                6. orderNos 只能复制后端提供的 allowedOrderNos，绝对不能猜订单号。
                7. 对每个诉求独立给 confidence 和 reason，低置信不要伪装确定。
                """;
    }

    /** 构造 Planner 输入，明确区分可信字段和仅供理解的自然语言。 */
    private String buildUserPrompt(String originalQuery,
                                   String rewrittenQuery,
                                   String overallIntent,
                                   String memorySummary,
                                   List<String> allowedOrderNos) {
        return """
                请按 schema 拆分下面这条客服消息。

                用户原文：%s
                Query Normalize 结果：%s
                前置整体意图：%s
                会话摘要（仅供指代理解，不代表实时事实）：%s
                后端已授权订单号（唯一可用订单来源）：%s
                """.formatted(
                safeText(originalQuery, ""),
                safeText(rewrittenQuery, ""),
                safeText(overallIntent, "UNKNOWN"),
                safeText(memorySummary, ""),
                allowedOrderNos == null ? List.of() : allowedOrderNos
        );
    }

    /** 只接受 allowedOrderNos 中的订单号；模型新增的合法格式订单号同样丢弃。 */
    private String selectAllowedOrderNo(List<String> proposed, List<String> allowedOrderNos) {
        List<String> allowed = allowedOrderNos == null ? List.of() : allowedOrderNos;
        boolean supplied = false;
        if (proposed != null) {
            for (String item : proposed) {
                if (StringUtils.hasText(item)) {
                    supplied = true;
                    String normalized = item.trim().toUpperCase(Locale.ROOT);
                    if (allowed.contains(normalized)) {
                        return normalized;
                    }
                }
            }
        }
        // 模型明确输出越权订单号时不能偷换成另一个授权订单；只有完全没给时才继承唯一上下文订单。
        return !supplied && allowed.size() == 1 ? allowed.get(0) : null;
    }

    private boolean isAction(CustomerTaskType type) {
        return type == CustomerTaskType.AFTER_SALES_ACTION
                || type == CustomerTaskType.INVOICE_ACTION
                || type == CustomerTaskType.COUPON_ACTION;
    }

    private boolean requiresOrderNo(CustomerTaskType type) {
        return switch (type) {
            case ORDER_DETAIL, LOGISTICS_QUERY, RETURN_ELIGIBILITY, AFTER_SALES_ACTION, INVOICE_ACTION -> true;
            default -> false;
        };
    }

    private double clamp(double value) {
        if (Double.isNaN(value) || Double.isInfinite(value)) {
            return 0.0;
        }
        return Math.max(0.0, Math.min(1.0, value));
    }

    private String safeText(String value, String fallback) {
        return StringUtils.hasText(value) ? value.trim() : fallback;
    }

    /** Spring AI Structured Output 的顶层 schema。 */
    private record PlannerDraft(
            @DecimalMin("0.0") @DecimalMax("1.0") double confidence,
            @NotNull @Size(min = 1, max = 5) List<TaskDraft> tasks
    ) {
    }

    /** 单个候选任务 schema；不包含 Agent/Tool 字段，防止模型越权路由。 */
    private record TaskDraft(
            @NotBlank String sourceSpan,
            @NotNull CustomerTaskType taskType,
            @NotBlank String normalizedQuery,
            @Size(max = 3) List<String> orderNos,
            @DecimalMin("0.0") @DecimalMax("1.0") double confidence,
            @NotBlank String reason
    ) {
    }
}
