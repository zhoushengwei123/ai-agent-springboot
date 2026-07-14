package com.example.aiagent.service.rerank;

import com.example.aiagent.config.ChatModelProperties;
import com.example.aiagent.config.RerankProperties;
import com.example.aiagent.dto.RerankCandidate;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * LLM-as-judge Rerank Provider —— 用现有大模型当裁判打分（降级方案）。
 *
 * <h3>这个 Provider 是什么</h3>
 * 不引入任何新基建，直接用当前 Qwen3.6-27B Q3_K_M（llm.chat 配置），
 * 让大模型对每个 (问题, chunk) pair 输出一个 0~10 的相关性分数，
 * 再除以 10 归一化到 0~1。
 *
 * <h3>LLM-as-judge 的算法（面试常问）</h3>
 * <pre>
 *   Prompt 设计：
 *     "判断以下文档和问题的相关性，只输出 0-10 的整数分数，不要输出任何其他内容。"
 *     "10=完全直接回答了问题，0=完全无关。"
 *     "问题：{query}"
 *     "文档：{chunk}"
 *
 *   关键约束（含 GLM5.2 思考模式适配，详见 scoreOne() 内的踩坑记录）：
 *     thinking.type=disabled ← 关闭 GLM5.2 默认思考模式（思考会让 content 空）
 *     temperature=0.1        ← 不能用 0（GLM 思考模式要求非零），0.1 仍能稳定打分
 *     max_tokens=32          ← 留余量给一个数字；max_tokens=5 在 GLM 下会被思考耗光
 *     要求"只输出数字"        ← 防止模型啰嗦，解析也简单
 *
 *   解析：
 *     用正则提取第一个数字（兼容模型偶尔输出"分数：8"或"8 分"的情况）
 * </pre>
 *
 * <h3>和真正的 Cross-Encoder 对比（取舍）</h3>
 * <pre>
 *                  LLM-as-judge        Cross-Encoder(TEI)
 *   精度           中等(够用)          高(SOTA)
 *   速度           慢(20条×1秒=20秒)   快(批量并行，几百毫秒)
 *   成本           高(按 token 计费)   低(GPU 一次性)
 *   基建           无(复用现有 LLM)    要 GPU 服务
 *   可解释性       强(能让模型说理由)   弱(黑盒分数)
 *   分数稳定性     中(温度0下较好)     高
 * </pre>
 *
 * <h3>为什么这个方案值得学</h3>
 * ① 它是 Cross-Encoder 不可用时的标准降级路径；
 * ② 它是"评测"场景的常用判官（步骤 7 会再次用到 LLM-as-judge 判断答案对错）；
 * ③ 它让你在没有 GPU 的情况下也能跑通完整 Rerank 链路，学习算法和架构。
 *
 * <h3>为什么必须用容器注入的 RestClient.Builder（重要修复）</h3>
 * <p>早期写法是 {@code RestClient.builder()} 直接造 RestClient（裸 Builder），在 Boot 4 +
 * Spring AI 2.0 环境下会触发 Jackson 2 / Jackson 3 双轨冲突：</p>
 * <ol>
 *   <li>Boot 4 默认 HTTP 转换器链里反序列化 JSON 的是 <b>Jackson 3</b>（tools.jackson.*）</li>
 *   <li>本项目的 {@code JsonNode} 是 <b>Jackson 2</b>（com.fasterxml.jackson.databind.*）的抽象类</li>
 *   <li>Jackson 3 不认识 Jackson 2 的 JsonNode，反序列化时报：
 *       {@code Type definition error: [simple type, class com.fasterxml.jackson.databind.JsonNode]}</li>
 *   <li>这条错误会被 {@code catch (Exception e)} 抓住，每个候选都"用原始分数兜底"，
 *       导致 rerank 整层静默失效——日志看似无害，但 rerank 实际上没起任何作用</li>
 * </ol>
 * <p>修复：通过 {@link RequiredArgsConstructor} 注入 {@link RestClient.Builder}。
 * 该 Bean 由 {@code RestClientConfig} 注册，已带上 {@code Jackson2WebConfig} 注入的
 * Jackson 2 转换器。本地再覆盖 baseUrl / requestFactory / header 不会影响转换器链。</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class LlmJudgeRerankProvider implements RerankProvider {

    private final RerankProperties rerankProperties;
    private final ChatModelProperties chatModelProperties;
    private final ObjectMapper objectMapper;
    /**
     * 容器注入的 RestClient.Builder（修复 Jackson 2/3 双轨冲突的关键）。
     * <p>该 Bean 由 {@code RestClientConfig} 注册，已带上 Jackson 2 转换器链。
     * 千万不要改成 {@code RestClient.builder()}（裸 Builder）——裸 Builder 不拾取转换器链，
     * 会用 Boot 4 默认的 Jackson 3 反序列化 com.fasterxml 的 JsonNode，立即抛
     * {@code Type definition error}，导致 rerank 静默失效。</p>
     */
    private final RestClient.Builder restClientBuilder;

    /** 提取 0-10 分数的正则，兼容"8"、"8分"、"分数：8"等输出。 */
    private static final Pattern SCORE_PATTERN = Pattern.compile("(\\d+(?:\\.\\d+)?)");

    @Override
    public String name() {
        return "llm-judge";
    }

    @Override
    public List<RerankCandidate> rerank(String query, List<RerankCandidate> candidates) {
        if (candidates.isEmpty()) {
            return candidates;
        }

        RerankProperties.LlmJudgeProperties cfg = rerankProperties.getLlmJudge();

        // 构造带超时的 RestClient（LLM 可能卡住，必须设超时）。
        // 关键：从注入的 restClientBuilder 派生，而不是 RestClient.builder()。
        // .requestFactory() / .baseUrl() / .defaultHeader() 都是覆盖在 Builder 之上的配置，
        // 不会影响 Builder 内置的 messageConverters（Jackson 2 转换器链）。
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofMillis(cfg.getTimeoutMs()));
        factory.setReadTimeout(Duration.ofMillis(cfg.getTimeoutMs()));

        RestClient restClient = restClientBuilder
                .baseUrl(chatModelProperties.baseUrl())
                .requestFactory(factory)
                .defaultHeader("Authorization", "Bearer " + chatModelProperties.apiKey())
                .defaultHeader("Content-Type", MediaType.APPLICATION_JSON_VALUE)
                .build();

        // 逐个候选打分（LLM 单次只能评一个 pair，不能像 TEI 那样批量）
        // 单条失败不中断整体，失败的候选保留 originalScore 兜底
        int failCount = 0;
        for (RerankCandidate c : candidates) {
            try {
                double score = scoreOne(restClient, query, truncate(c.getContent(), cfg.getMaxChunkChars()));
                c.setRerankScore(clamp01(score));
            } catch (Exception e) {
                // 兜底：这条打分失败，保持 originalScore，不让整体中断
                c.setRerankScore(clamp01(c.getOriginalScore()));
                failCount++;
                log.warn("LLM 打分失败（chunkId={}），用原始分数兜底：{}", c.getChunkId(), e.getMessage());
            }
        }

        if (failCount > 0) {
            log.warn("LLM-as-judge 完成：query='{}', 候选={} 个, 失败={} 个（已用原始分数兜底）",
                    query, candidates.size(), failCount);
        } else {
            log.debug("LLM-as-judge 完成：query='{}', 候选={} 个", query, candidates.size());
        }
        return candidates;
    }

    /**
     * 调用 LLM 对单个 (query, chunk) pair 打分。
     *
     * @return 0~1 的相关性分数（LLM 输出的 0-10 除以 10）
     */
    private double scoreOne(RestClient restClient, String query, String chunk) {
        // 用文本块构造 Prompt（清晰的多行格式）
        String userPrompt = """
                判断以下文档和问题的相关性，只输出 0 到 10 的整数分数，不要输出任何其他内容。
                评分标准：
                  10 = 文档直接、完整地回答了问题
                   7 = 文档部分回答了问题，或高度相关
                   5 = 文档和问题话题相关，但未直接回答
                   2 = 文档和问题弱相关
                   0 = 完全无关

                问题：%s
                文档：%s
                """.formatted(query, chunk);

        // ============ 参数选择的踩坑记录（重要，不要乱改）============
        // 历史 1：早期用 temperature=0.0 + max_tokens=5（给 Qwen 等非思考模型用，没问题）。
        // 历史 2：切到 GLM5.2 后这两个参数会触发"空 content"故障——
        //   - GLM5.2 默认开启「思考模式」：模型先输出 reasoning_content（思考过程），
        //     再输出 content（最终答案）。max_tokens 限制的是「思考 + 答案」总长度。
        //   - max_tokens=5 时思考阶段就把预算耗光，content 被截断成空字符串。
        //   - 同时 GLM 思考模式要求 temperature≠0，传 0 也可能导致空输出。
        //   - 现象：日志报 "LLM 未输出数字，原文：" 后面是空的（content=""）。
        // 修复（三重保险，互不冲突）：
        //   ① thinking.type=disabled：GLM5.2 官方关闭思考模式的标准参数。
        //      其它供应商（如 OpenAI、Qwen）不识别该字段会忽略，OpenAI 兼容协议宽松，安全。
        //   ② max_tokens 提到 32：即使思考模式没关干净或换模型，也留够余量给一个数字。
        //   ③ temperature 设为 0.1（而非 0.0）：兼容思考模式要求；同时 0.1 足够低，
        //      保证 rerank 打分稳定（实测同 query 多次跑分数一致）。
        // ------------------------------------------------------------
        Map<String, Object> requestBody = Map.of(
                "model", chatModelProperties.model(),
                "temperature", 0.1,
                "max_tokens", 32,
                "stream", false,
                // 关闭 GLM5.2 的思考模式（思考模式会让 content 为空，详见上面踩坑记录）
                "thinking", Map.of("type", "disabled"),
                "messages", List.of(
                        Map.of("role", "system",
                                "content", "你是一个严格的相关性评分器。只输出一个 0 到 10 的整数。"),
                        Map.of("role", "user", "content", userPrompt)
                )
        );

        JsonNode response = restClient.post()
                .uri("/chat/completions")
                .body(requestBody)
                .retrieve()
                .body(JsonNode.class);

        JsonNode content = response.path("choices").path(0).path("message").path("content");
        if (content.isMissingNode() || !content.isTextual()) {
            throw new IllegalStateException("LLM 响应格式异常：" + response);
        }

        // 解析分数：用正则提取第一个数字，兼容各种输出格式
        String text = content.asText().trim();
        Matcher m = SCORE_PATTERN.matcher(text);
        if (!m.find()) {
            throw new IllegalStateException("LLM 未输出数字，原文：" + text);
        }

        double raw = Double.parseDouble(m.group(1));
        // 钳制到 0-10 再归一化到 0-1
        if (raw < 0) raw = 0;
        if (raw > 10) raw = 10;
        return raw / 10.0;
    }

    private String truncate(String text, int maxLen) {
        if (text == null) return "";
        return text.length() > maxLen ? text.substring(0, maxLen) : text;
    }

    private double clamp01(double v) {
        if (v < 0) return 0;
        if (v > 1) return 1;
        return v;
    }
}
