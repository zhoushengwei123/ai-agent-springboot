package com.example.aiagent.customer.agent.orchestration;

import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 多意图 Planner 的确定性规则兜底。
 *
 * <p>LLM 负责语义泛化，但不能成为核心接口唯一可用路径。本类识别电商客服中最常见、最明确的
 * “退货 + 退款时效 + 开票 + 物流”等组合，在 Planner 超时、返回非法结构或功能关闭时仍然生成
 * 可审计任务清单。规则没有把握的片段统一生成 UNKNOWN/NEED_CLARIFICATION，而不是吞掉。</p>
 *
 * <p>它同时为 {@link CustomerTaskCompletenessGate} 提供独立的覆盖参考：即使 LLM 漏掉一个明显
 * 子句，Gate 也可以把规则任务补回计划。规则和 LLM 相互校验，比让同一个模型“自我检查”更可靠。</p>
 */
@Component
public class RuleBasedCustomerTaskPlanner {

    private static final Pattern ORDER_NO_PATTERN = Pattern.compile("\\bRO-\\d{6}\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern CLAUSE_SEPARATOR = Pattern.compile(
            "[。！？!?；;，,]|(?:另外|还有|还要|并且|同时|顺便|以及|然后|再帮我|再给我|再查一下)");

    /**
     * 从用户原文生成确定性任务计划。
     *
     * @param originalQuery 用户原始消息，是覆盖判断的唯一事实源。
     * @param rewrittenQuery Query Rewrite 的规范化文本；只用于单子句 normalizedQuery，不替代原文。
     * @param overallIntent 前置 IntentRisk 输出的整体主意图，规则无法分类时用于兜底。
     * @param allowedOrderNos 后端已经提取的订单白名单，规则不得生成列表外订单号。
     * @param maxTasks 一轮最大子任务数。
     * @return 至少包含一个任务的规则计划。
     */
    public CustomerTaskPlan plan(String originalQuery,
                                 String rewrittenQuery,
                                 String overallIntent,
                                 List<String> allowedOrderNos,
                                 int maxTasks) {
        // 第 1 步：只从用户原文切显式诉求。rewrittenQuery 可能是 LLM 生成文本，不能反过来当授权来源。
        String normalizedOriginal = StringUtils.hasText(originalQuery) ? originalQuery.trim() : "";
        List<String> clauses = splitClauses(normalizedOriginal);
        if (clauses.isEmpty()) {
            clauses = List.of(normalizedOriginal);
        }

        // 第 2 步：逐子句分类。超过最大任务数时把剩余原文合成一个 UNKNOWN 任务，确保“不处理”也是显式结果。
        List<CustomerTaskSpec> tasks = new ArrayList<>();
        List<String> findings = new ArrayList<>();
        int executableSlots = Math.max(1, maxTasks);
        for (int i = 0; i < clauses.size(); i++) {
            if (tasks.size() >= executableSlots) {
                String remaining = String.join("；", clauses.subList(i, clauses.size()));
                CustomerTaskSpec displaced = tasks.get(executableSlots - 1);
                tasks.set(executableSlots - 1, buildUnknownTask(
                        executableSlots,
                        displaced.sourceSpan() + "；" + remaining,
                        "用户诉求超过 maxTasks=" + maxTasks + "，需要确认后分批处理"));
                findings.add("诉求数量超过上限，最后一项改为 NEED_CLARIFICATION，未静默丢弃剩余内容");
                break;
            }
            tasks.add(buildTask(tasks.size() + 1, clauses.get(i), rewrittenQuery,
                    overallIntent, allowedOrderNos));
        }

        // 第 3 步：规则切分失败时仍保证至少一个 UNKNOWN 任务，Graph 后续可以安全追问。
        if (tasks.isEmpty()) {
            tasks.add(buildUnknownTask(1, normalizedOriginal, "无法从空消息生成业务任务"));
        }

        double confidence = tasks.stream().mapToDouble(CustomerTaskSpec::confidence).average().orElse(0.35);
        return new CustomerTaskPlan(
                "v1",
                normalizedOriginal,
                tasks.size() > 1,
                "RULE",
                confidence,
                true,
                List.copyOf(findings),
                List.copyOf(tasks)
        );
    }

    /** 按标点和明确并列连接词切分，过滤只有语气词的空片段。 */
    private List<String> splitClauses(String query) {
        if (!StringUtils.hasText(query)) {
            return List.of();
        }
        String[] pieces = CLAUSE_SEPARATOR.split(query);
        List<String> clauses = new ArrayList<>();
        for (String piece : pieces) {
            String clause = piece == null ? "" : piece.trim();
            if (clause.length() >= 2) {
                clauses.add(clause);
            }
        }
        return clauses;
    }

    /**
     * 把一个明确子句分类成受控任务。
     *
     * <p>分类顺序刻意先识别“查询还是动作”：例如“开票需要什么材料”是知识查询，
     * “帮我开票”才是动作提议；否则动作词“开票”会把政策问题错误送入审批链。</p>
     */
    private CustomerTaskSpec buildTask(int index,
                                       String sourceSpan,
                                       String rewrittenQuery,
                                       String overallIntent,
                                       List<String> allowedOrderNos) {
        String text = sourceSpan == null ? "" : sourceSpan.trim();
        String compact = text.toLowerCase(Locale.ROOT).replaceAll("\\s+", "");
        boolean question = containsAny(compact, "吗", "么", "怎样", "怎么", "如何", "多久", "多少", "什么", "哪些", "能不能", "是否", "可不可以", "规则", "政策", "条件", "材料");

        CustomerTaskType type;
        if (containsAny(compact, "转人工", "人工客服", "找客服", "人工处理")) {
            type = CustomerTaskType.HUMAN_HANDOFF;
        } else if (containsAny(compact, "发票", "开票", "补票", "红冲")) {
            type = question ? CustomerTaskType.INVOICE_QUERY : CustomerTaskType.INVOICE_ACTION;
        } else if (containsAny(compact, "物流", "快递", "运单", "到哪", "到哪里", "没更新", "配送")) {
            type = CustomerTaskType.LOGISTICS_QUERY;
        } else if (containsAny(compact, "退款到账", "退款多久", "多久到账", "退款时效", "退款进度", "退款政策")) {
            type = CustomerTaskType.REFUND_POLICY;
        } else if (containsAny(compact, "能退", "可以退", "可退", "是否符合", "退货条件", "退款资格", "退货资格")) {
            type = CustomerTaskType.RETURN_ELIGIBILITY;
        } else if (containsAny(compact, "我要退", "申请退", "帮我退", "退货", "退款", "换货") && !question) {
            type = CustomerTaskType.AFTER_SALES_ACTION;
        } else if (containsAny(compact, "优惠券", "补偿券", "发券") && !question) {
            type = CustomerTaskType.COUPON_ACTION;
        } else if (containsAny(compact, "订单", "支付状态", "订单状态", "商品明细")) {
            type = CustomerTaskType.ORDER_DETAIL;
        } else if (containsAny(compact, "政策", "规则", "材料", "条件", "流程", "怎么办")) {
            type = CustomerTaskType.KNOWLEDGE_QUERY;
        } else {
            type = fallbackFromOverallIntent(overallIntent, question);
        }

        boolean requiresApproval = switch (type) {
            case AFTER_SALES_ACTION, INVOICE_ACTION, COUPON_ACTION -> true;
            default -> false;
        };
        boolean requiresOrderNo = switch (type) {
            case ORDER_DETAIL, LOGISTICS_QUERY, RETURN_ELIGIBILITY, AFTER_SALES_ACTION, INVOICE_ACTION -> true;
            default -> false;
        };

        // 订单号只允许从原文或后端白名单获取。即使 Planner 输出了其它合法格式订单号也不能采信。
        String orderNo = resolveAllowedOrderNo(text, allowedOrderNos);
        List<String> requiredSlots = requiresOrderNo ? List.of("orderNo") : List.of();
        Map<String, String> businessKeys = new LinkedHashMap<>();
        if (orderNo != null) {
            businessKeys.put("orderNo", orderNo);
        }

        CustomerTaskStatus status;
        double confidence;
        String reason;
        if (type == CustomerTaskType.UNKNOWN) {
            status = CustomerTaskStatus.NEED_CLARIFICATION;
            confidence = 0.35;
            reason = "规则无法可靠归类，必须追问而不是猜测";
        } else if (requiresOrderNo && orderNo == null) {
            status = CustomerTaskStatus.NEED_CLARIFICATION;
            confidence = 0.90;
            reason = "任务类型明确，但缺少已授权 orderNo";
        } else {
            status = CustomerTaskStatus.PENDING;
            confidence = 0.90;
            reason = "电商客服显式关键词规则命中";
        }

        String taskQuery = singleClauseOrFallback(text, rewrittenQuery);
        return new CustomerTaskSpec(
                "task-" + index,
                index,
                text,
                type,
                CustomerAgentRole.UNASSIGNED,
                taskQuery,
                requiredSlots,
                Map.copyOf(businessKeys),
                requiresApproval,
                confidence,
                status,
                List.of(),
                reason
        );
    }

    /** LLM/规则都不确定时构造显式追问任务，保留全部剩余原文。 */
    private CustomerTaskSpec buildUnknownTask(int index, String sourceSpan, String reason) {
        return new CustomerTaskSpec(
                "task-" + index,
                index,
                sourceSpan == null ? "" : sourceSpan.trim(),
                CustomerTaskType.UNKNOWN,
                CustomerAgentRole.UNASSIGNED,
                sourceSpan == null ? "" : sourceSpan.trim(),
                List.of(),
                Map.of(),
                false,
                0.20,
                CustomerTaskStatus.NEED_CLARIFICATION,
                List.of(),
                reason
        );
    }

    /** 根据前置整体意图提供保守兜底；动作意图仍要求原文有明确动作语气。 */
    private CustomerTaskType fallbackFromOverallIntent(String overallIntent, boolean question) {
        String intent = overallIntent == null ? "" : overallIntent.trim().toUpperCase(Locale.ROOT);
        return switch (intent) {
            case "LOGISTICS" -> CustomerTaskType.LOGISTICS_QUERY;
            case "INVOICE" -> question ? CustomerTaskType.INVOICE_QUERY : CustomerTaskType.INVOICE_ACTION;
            case "REFUND" -> question ? CustomerTaskType.RETURN_ELIGIBILITY : CustomerTaskType.AFTER_SALES_ACTION;
            case "POLICY_CONSULT" -> CustomerTaskType.KNOWLEDGE_QUERY;
            case "COMPLAINT" -> CustomerTaskType.HUMAN_HANDOFF;
            default -> CustomerTaskType.UNKNOWN;
        };
    }

    /** 优先使用子句显式订单号，否则只有一个授权订单号时继承它。 */
    private String resolveAllowedOrderNo(String sourceSpan, List<String> allowedOrderNos) {
        List<String> allowed = allowedOrderNos == null ? List.of() : allowedOrderNos;
        Matcher matcher = ORDER_NO_PATTERN.matcher(sourceSpan == null ? "" : sourceSpan);
        if (matcher.find()) {
            String candidate = matcher.group().toUpperCase(Locale.ROOT);
            return allowed.contains(candidate) ? candidate : null;
        }
        return allowed.size() == 1 ? allowed.get(0) : null;
    }

    /** 多意图文本不能把整段 rewrittenQuery 塞给每个任务；只有单句时才安全复用。 */
    private String singleClauseOrFallback(String sourceSpan, String rewrittenQuery) {
        if (StringUtils.hasText(rewrittenQuery) && splitClauses(rewrittenQuery).size() <= 1) {
            return rewrittenQuery.trim();
        }
        return sourceSpan;
    }

    private boolean containsAny(String text, String... keywords) {
        for (String keyword : keywords) {
            if (text.contains(keyword)) {
                return true;
            }
        }
        return false;
    }
}
