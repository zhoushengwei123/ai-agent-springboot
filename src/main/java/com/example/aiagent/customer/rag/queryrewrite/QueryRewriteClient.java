package com.example.aiagent.customer.rag.queryrewrite;

import com.example.aiagent.customer.rag.config.CustomerRagQueryRewriteProperties;
import com.example.aiagent.customer.rag.queryrewrite.dto.RewriteStrategy;
import com.fasterxml.jackson.databind.JsonNode;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Query 改写专用的 LLM 客户端（调 Flash 小模型）。
 *
 * <p><b>职责</b>：根据策略（REWRITE/DECOMPRESS/DECOMPOSE）构造对应 prompt，调用 Flash 小模型，
 * 解析返回的改写后 query。它是改写模块唯一和 LLM 交互的地方。</p>
 *
 * <h3>为什么不复用 Spring AI 的 ChatClient</h3>
 * <ol>
 *   <li><b>模型不同</b>：ChatClient 走主模型（GLM5.2），改写要走 Flash 小模型（glm-4.5-flash），
 *       两者 base-url/api-key 相同但 model 不同，自建 RestClient 最直接。</li>
 *   <li><b>GLM 思考模式兼容</b>：Spring AI 的 OpenAI 客户端不原生支持智谱的 {@code thinking} 字段，
 *       自建 RestClient 用 Map.of 构造 body 能直接塞 {@code thinking.type=disabled}。</li>
 *   <li><b>隔离故障域</b>：改写是检索前置，不能和主模型共用 RestClient 状态（如超时配置）。</li>
 * </ol>
 *
 * <h3>⚠️ 关键修复：必须用容器注入的 RestClient.Builder</h3>
 * <p>早期 LlmJudgeRerankProvider 用裸 {@code RestClient.builder()} 触发过 Jackson 2/3 双轨冲突
 * （Boot 4 默认 Jackson 3 不认识 com.fasterxml 的 JsonNode），必须注入容器里的 Builder
 * 才能带上 Jackson2WebConfig 注册的 Jackson 2 转换器链。详见 LlmJudgeRerankProvider 类注释
 * 的"踩坑记录"。</p>
 *
 * <h3>GLM 思考模式陷阱</h3>
 * <p>GLM5.2/Flash 默认开思考模式，会先输出 reasoning_content 再输出 content。
 * 改写是轻量任务，思考会浪费 token 和延迟（max_tokens 可能被思考阶段耗光导致 content 空）。
 * 所以请求体必须加 {@code thinking.type=disabled}。详见 LlmJudgeRerankProvider 修复记录。</p>
 */
@Slf4j
@Component
public class QueryRewriteClient {

    private final CustomerRagQueryRewriteProperties properties;
    /** 容器注入的 Builder（带 Jackson 2 转换器链，修复双轨冲突的关键）。 */
    private final RestClient.Builder restClientBuilder;

    /** 改写结果里多 query 的分隔符（DECOMPOSE 策略 LLM 可能返回多行）。 */
    private static final String QUERY_SEPARATOR = "\n";

    /** 提取改写结果的清洗正则：去掉首尾引号、句号、前缀"改写后:"等噪声。 */
    private static final Pattern CLEAN_PATTERN = Pattern.compile(
            "^[\"'“”『』「」《》\\s]*(改写后[:：]|改写[:：]|结果[:：])?[\"'“”『」「》\\s]*(.+?)[\"'“”『』「」《》。.\\s]*$"
    );

    public QueryRewriteClient(CustomerRagQueryRewriteProperties properties,
                              RestClient.Builder restClientBuilder) {
        this.properties = properties;
        this.restClientBuilder = restClientBuilder;
    }

    /**
     * 执行改写调用。
     *
     * <p><b>不在本方法做 try-catch</b>——异常直接抛给 {@code QueryRewriteService} 的 fail-open 包装。
     * 本方法只负责"调成功就返回结果，调失败就抛异常"，让上层统一处理降级。</p>
     *
     * @param strategy      改写策略（决定用哪个 prompt）
     * @param originalQuery 用户原句
     * @param historyContext 多轮历史上下文（DECOMPRESS 用，其它策略可传 null）
     * @return 改写后的 query（DECOMPOSE 可能返回多个，用 \n 分隔）
     */
    public String rewrite(RewriteStrategy strategy, String originalQuery, String historyContext) {
        // 第 1 步：构造带超时的 RestClient。
        // 关键：从注入的 restClientBuilder 派生，而不是 RestClient.builder()。
        // .requestFactory() / .baseUrl() 都是覆盖在 Builder 之上的配置，不影响 messageConverters。
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(properties.timeoutDuration());
        factory.setReadTimeout(properties.timeoutDuration());
        RestClient restClient = restClientBuilder
                .baseUrl(properties.getBaseUrl())
                .requestFactory(factory)
                .defaultHeader("Authorization", "Bearer " + properties.getApiKey())
                .defaultHeader("Content-Type", MediaType.APPLICATION_JSON_VALUE)
                .build();

        // 第 2 步：按策略选 prompt。
        String systemPrompt = buildSystemPrompt(strategy);
        String userPrompt = buildUserPrompt(strategy, originalQuery, historyContext);

        // 第 3 步：构造请求体。
        // thinking.type=disabled 关闭 GLM 思考模式（改写不需要推理链，省 token 省延迟）。
        // temperature=0.0 确定性改写（配合缓存可复现）。
        // 输出上限按 REWRITE / DECOMPRESS / DECOMPOSE 分档。
        // 64 对单句改写经常够用，但多意图分解可能在最后一条 Query 截断；同时不能放大到
        // 主模型的 2048，否则轻量前处理会失去成本边界。
        Map<String, Object> requestBody = new LinkedHashMap<>();
        requestBody.put("model", properties.getModel());
        requestBody.put("temperature", properties.getTemperature());
        requestBody.put("max_tokens", properties.maxTokensFor(strategy));
        requestBody.put("stream", false);
        requestBody.put("thinking", Map.of("type", "disabled"));
        requestBody.put("messages", List.of(
                Map.of("role", "system", "content", systemPrompt),
                Map.of("role", "user", "content", userPrompt)
        ));

        // 第 4 步：发起请求。.body(JsonNode.class) 走容器注入的 Jackson 2 转换器链。
        JsonNode response = restClient.post()
                .uri("/chat/completions")
                .body(requestBody)
                .retrieve()
                .body(JsonNode.class);

        // 第 5 步：解析响应。
        JsonNode content = response.path("choices").path(0).path("message").path("content");
        if (content.isMissingNode() || !content.isTextual()) {
            throw new IllegalStateException("LLM 响应格式异常：choices[0].message.content 缺失或非文本");
        }

        String rawText = content.asText().trim();
        if (rawText.isEmpty()) {
            // 空 content 典型原因：思考模式没关掉，max_tokens 被思考阶段耗光。
            throw new IllegalStateException("LLM 返回空 content（可能 thinking.type=disabled 未生效）");
        }

        // 第 6 步：清洗结果（去引号、去前缀噪声）。
        return cleanRewriteResult(rawText);
    }

    // ============================================================
    // Prompt 构造
    // ============================================================

    /** 按策略构造系统提示。 */
    private String buildSystemPrompt(RewriteStrategy strategy) {
        return switch (strategy) {
            case REWRITE -> """
                    你是电商客服 RAG 系统的查询改写助手。
                    任务：把用户口语化的提问改写成适合在售后政策知识库检索的书面化查询。
                    要求：
                    1. 保持原意，不要增加或丢失信息
                    2. 用书面语、专有名词（如"退款到账时效"而非"退货的钱多久到"）
                    3. 只输出一行改写后的查询，不要解释、不要前缀
                    """;

            case DECOMPRESS -> """
                    你是电商客服 RAG 系统的指代消解助手。
                    任务：根据对话历史，把用户当前问题里的指代词（它/这个/那个）替换成具体对象。
                    要求：
                    1. 只替换指代词，不要改其它内容
                    2. 如果历史不足以消解，原样返回用户问题
                    3. 只输出一行消解后的查询，不要解释
                    """;

            case DECOMPOSE -> """
                    你是电商客服 RAG 系统的子问题分解助手。
                    任务：把用户的多意图问题拆成多个独立的检索查询，每个查询对应一个意图。
                    要求：
                    1. 每行一个查询，最多 3 个
                    2. 每个查询独立可检索（不要互相依赖）
                    3. 不要编号、不要解释，只输出查询本身
                    """;

            // SKIP 不会走到这里（决策门会直接返回，不调 LLM）
            case SKIP -> "不调用";
        };
    }

    /** 按策略构造用户提示。 */
    private String buildUserPrompt(RewriteStrategy strategy, String originalQuery, String historyContext) {
        return switch (strategy) {
            case REWRITE -> "用户问题：" + originalQuery;
            case DECOMPRESS -> """
                    对话历史：
                    %s

                    当前问题：%s
                    """.formatted(
                    historyContext == null ? "（无历史）" : historyContext,
                    originalQuery
            );
            case DECOMPOSE -> "用户问题：" + originalQuery;
            case SKIP -> "";
        };
    }

    // ============================================================
    // 结果清洗
    // ============================================================

    /**
     * 清洗 LLM 返回的改写结果。
     *
     * <p>LLM 经常输出"改写后：xxx"或带引号、句号，需要清洗成干净的 query。</p>
     */
    private String cleanRewriteResult(String raw) {
        // 多行的情况（DECOMPOSE），逐行清洗后用 \n 重新拼接
        String[] lines = raw.split(QUERY_SEPARATOR);
        StringBuilder sb = new StringBuilder();
        for (String line : lines) {
            String trimmed = line.trim();
            if (trimmed.isEmpty()) continue;
            String cleaned = cleanSingleLine(trimmed);
            if (cleaned.isEmpty()) continue;
            if (sb.length() > 0) sb.append(QUERY_SEPARATOR);
            sb.append(cleaned);
        }
        return sb.toString();
    }

    private String cleanSingleLine(String line) {
        Matcher m = CLEAN_PATTERN.matcher(line);
        if (m.matches()) {
            return m.group(2).trim();
        }
        return line;
    }
}
