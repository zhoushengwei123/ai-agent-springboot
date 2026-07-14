package com.example.aiagent.customer.rag;

import com.example.aiagent.customer.rag.config.CustomerRagRetrievalProperties;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * KnowledgeAgent 的多路召回路由器。
 *
 * <p>它只决定“本次检索该走哪些受控通道、要不要增加查询变体”，不直接访问数据库或 Elasticsearch。
 * 这样知识检索的成本策略集中在一个位置，而不是让 InvoiceAgent、AfterSalesAgent 各自再写一套 RAG。
 * 所有通道仍由下游 SQL/ES 强制 tenantId、knowledgeSpaceId 和 ACTIVE 状态过滤。</p>
 *
 * <p>本阶段的 Multi-Query 采用确定性轻量改写，而不是额外调用 LLM：客服的高频短语可以用稳定同义表达
 * 补召回，且不会增加模型超时、注入面和 token 成本。复杂 LLM 改写仍由已有 query-rewrite 链路承担。</p>
 */
@Component
public class CustomerKnowledgeRetrievalRouter {

    private static final Pattern EXACT_TOKEN = Pattern.compile("(?i)([a-z]{2,12}[-_]?[0-9]{2,}|第\\s*\\d+\\s*条|[A-Z]{2,8}-\\d{3,})");

    private final CustomerRagRetrievalProperties properties;

    public CustomerKnowledgeRetrievalRouter(CustomerRagRetrievalProperties properties) {
        this.properties = properties;
    }

    /**
     * 根据问题生成不可伪造的检索计划。
     *
     * @param question 已由上游校验非空的知识问题。
     * @return 原查询、有限变体和可选精确 token；变体数绝不会超过配置预算。
     */
    public RetrievalRoutePlan plan(String question) {
        String normalized = question == null ? "" : question.trim();
        LinkedHashSet<String> queries = new LinkedHashSet<>();
        queries.add(normalized);

        Matcher matcher = EXACT_TOKEN.matcher(normalized);
        String exactToken = matcher.find() ? matcher.group(1).replaceAll("\\s+", "") : null;

        // 第 1 步：只有明确开启、没有精确编号且问题足够短时才扩大查询。
        // 含编号的问题应优先保留原样走 Exact/Sparse，随意改写反而可能破坏业务编号。
        if (properties.isMultiQueryEnabled() && exactToken == null
                && normalized.length() <= properties.getMultiQueryMaxQuestionChars()) {
            addDeterministicVariants(normalized, queries);
        }

        // 第 2 步：硬截断，确保一次客服请求不会无限扩散为多次 embedding/ES 调用。
        List<String> bounded = queries.stream().limit(properties.getMultiQueryMaxQueries()).toList();
        return new RetrievalRoutePlan(bounded, exactToken);
    }

    /** 只添加高频、含义不扩张的客服同义表达；它不是通用语义改写器。 */
    private void addDeterministicVariants(String question, LinkedHashSet<String> queries) {
        String normalized = question.toLowerCase(Locale.ROOT);
        if (normalized.contains("退款") && (normalized.contains("多久") || normalized.contains("到账"))) {
            queries.add("退款到账时效");
        }
        if (normalized.contains("退货") && (normalized.contains("条件") || normalized.contains("能退") || normalized.contains("可以退"))) {
            queries.add("退货退款申请条件");
        }
        if (normalized.contains("发票") || normalized.contains("开票")) {
            queries.add("电子发票 开票申请规则");
        }
        if (normalized.contains("物流") && (normalized.contains("异常") || normalized.contains("没更新"))) {
            queries.add("物流异常 未更新 处理规则");
        }
    }

    /**
     * 多路召回计划。
     *
     * @param retrievalQueries 先原句、后变体；用于 Dense/Sparse 的独立召回。
     * @param exactToken 可用于 Exact Recall 的业务编号/条款号；为空时不启用该通道。
     */
    public record RetrievalRoutePlan(List<String> retrievalQueries, String exactToken) {
        public boolean usesMultiQuery() {
            return retrievalQueries.size() > 1;
        }

        public boolean usesExactRecall() {
            return StringUtils.hasText(exactToken);
        }
    }
}
