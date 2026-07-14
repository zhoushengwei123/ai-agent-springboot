package com.example.aiagent.service.rerank;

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
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * TEI（Text Embeddings Inference）Rerank Provider —— 真正的 Cross-Encoder 实现。
 *
 * <h3>这个 Provider 是什么</h3>
 * 对接 HuggingFace 的 TEI 服务，跑 BGE-reranker-v2-m3 这类 Cross-Encoder 重排模型。
 * 这是企业级 RAG 里"精排"的标准主力方案。
 *
 * <h3>TEI 的 /rerank 接口契约</h3>
 * TEI 暴露的 JSON API（参考 HuggingFace 文档）：
 * <pre>
 *   POST {tei-base-url}/rerank
 *   Content-Type: application/json
 *
 *   {
 *     "query": "年假有几天",
 *     "texts": ["年假当年未休自动作废", "病假工资按..."],
 *     "raw_scores": false     // false=返回 0~1 sigmoid 分，true=返回原始 logit
 *   }
 *
 *   响应（按 score 降序，但 index 指向原 texts 数组）：
 *   [
 *     { "index": 0, "score": 0.94 },
 *     { "index": 1, "score": 0.31 }
 *   ]
 * </pre>
 *
 * <h3>关键设计点</h3>
 * <ol>
 *   <li><b>批量请求</b>：一次把所有候选的文本发给 TEI，由 TEI 内部并行打分，
 *       比循环单条调用快得多（Cross-Encoder 单次前向也要几百毫秒，20 条串行会到 10 秒级）</li>
 *   <li><b>超时控制</b>：用 SimpleClientHttpRequestFactory 设连接+读取超时，
 *       TEI 卡住时及时失败，让门面降级到 LLM-as-judge</li>
 *   <li><b>不改变候选顺序</b>：TEI 返回的是按 score 排序的，但我们要按原 index 回填，
 *       保持候选列表的原始顺序（排序交给门面统一做）</li>
 * </ol>
 *
 * <h3>为什么必须用容器注入的 RestClient.Builder（重要修复）</h3>
 * <p>早期写法是 {@code RestClient.builder()}（裸 Builder）+ 上面那段"为什么不直接用注入"的解释。
 * 那段解释是<b>错误的判断</b>——它担心注入的 Builder 会"锁住 baseUrl"，但实际上
 * {@code .baseUrl()} / {@code .requestFactory()} 都是覆盖在 Builder 之上的配置，
 * Builder 真正注入的是 <b>messageConverters 转换器链</b>。</p>
 * <p>用裸 Builder 的真实后果：在 Boot 4 + Spring AI 2.0 环境下，裸 Builder 不拾取
 * {@code Jackson2WebConfig} 注入的 Jackson 2 转换器，导致 {@code .retrieve().body(JsonNode.class)}
 * 走 Boot 默认的 <b>Jackson 3</b>，撞上 com.fasterxml 的 JsonNode 抽象类立即抛
 * {@code Type definition error}，rerank 整层静默失效。</p>
 * <p>正确写法见 {@link LlmJudgeRerankProvider}——注入 {@link RestClient.Builder}
 * 后再覆盖本地配置。</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class TeiRerankProvider implements RerankProvider {

    private final RerankProperties rerankProperties;
    private final ObjectMapper objectMapper;
    /**
     * 容器注入的 RestClient.Builder（修复 Jackson 2/3 双轨冲突的关键）。
     * <p>千万不要改回 {@code RestClient.builder()}（裸 Builder）——详细原因见类级注释。
     * 这个 Provider 虽然不是默认 provider（默认是 llm-judge），但一旦切换 provider
     * 到 tei，同样会触发 Type definition error，所以必须前置修复。</p>
     */
    private final RestClient.Builder restClientBuilder;

    @Override
    public String name() {
        return "tei";
    }

    @Override
    public List<RerankCandidate> rerank(String query, List<RerankCandidate> candidates) {
        if (candidates.isEmpty()) {
            return candidates;
        }

        RerankProperties.TeiProperties tei = rerankProperties.getTei();

        // 1. 构造 TEI 的 texts 数组（按候选顺序）
        List<String> texts = new ArrayList<>(candidates.size());
        for (RerankCandidate c : candidates) {
            // 截断：Cross-Encoder 有最大 token 限制，长文本要截断
            // 这里按字符数粗略截断（更精确应该按 token，但学习阶段字符数够用）
            String content = c.getContent();
            if (content != null && content.length() > 2000) {
                content = content.substring(0, 2000);
            }
            texts.add(content);
        }

        // 2. 构造请求体
        // raw_scores=false：TEI 内部已经做了 sigmoid，返回的就是 0~1 的相关性概率，
        // 直接当 rerankScore 用，量纲和 min-score 阈值一致。
        Map<String, Object> requestBody = new LinkedHashMap<>();
        requestBody.put("query", query);
        requestBody.put("texts", texts);
        requestBody.put("raw_scores", false);

        // 3. 构造带超时的 RestClient（从注入的 Builder 派生，保留 Jackson 2 转换器链）。
        // SimpleClientHttpRequestFactory 是 JDK HttpURLConnection 的封装，
        // 轻量、够用。生产可换 Reactor Netty（异步非阻塞）。
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofMillis(tei.getTimeoutMs()));
        factory.setReadTimeout(Duration.ofMillis(tei.getTimeoutMs()));

        RestClient restClient = restClientBuilder
                .baseUrl(tei.getBaseUrl())
                .requestFactory(factory)
                .defaultHeader("Content-Type", MediaType.APPLICATION_JSON_VALUE)
                .build();

        // 4. 调用 TEI 的 /rerank 端点
        // 注意：如果 TEI 服务没起来，这里会抛异常，由 RerankService 门面 catch 并降级。
        // 本方法内部不 catch，把异常往上传——这是"让能处理的人处理"原则。
        JsonNode response;
        try {
            response = restClient.post()
                    .uri("/rerank")
                    .body(requestBody)
                    .retrieve()
                    .body(JsonNode.class);
        } catch (Exception e) {
            log.warn("TEI Rerank 调用失败（query='{}'），将触发降级：{}", query, e.getMessage());
            throw e;
        }

        if (response == null || !response.isArray() || response.isEmpty()) {
            log.warn("TEI Rerank 返回空响应，候选保持原始分数");
            return candidates;
        }

        // 5. 解析响应：TEI 返回 [{index, score}]，按 score 降序
        // 我们要按 index 映射回原候选列表，把 score 填进 rerankScore
        double[] scoreByIndex = new double[texts.size()];
        for (JsonNode item : response) {
            int idx = item.path("index").asInt(-1);
            double score = item.path("score").asDouble(0.0);
            if (idx >= 0 && idx < scoreByIndex.length) {
                scoreByIndex[idx] = score;
            }
        }

        // 6. 回填 rerankScore（保持原顺序）
        for (int i = 0; i < candidates.size(); i++) {
            double score = scoreByIndex[i];
            // 可选归一化：TEI 默认已 sigmoid 到 0~1，一般不需要
            if (tei.isNormalize()) {
                score = normalize(score, response);
            }
            candidates.get(i).setRerankScore(clamp01(score));
        }

        log.debug("TEI Rerank 完成：query='{}', 候选={} 个", query, candidates.size());
        return candidates;
    }

    /**
     * 简单归一化（占位实现，TEI 默认不需要）。
     * 真正的归一化应该 min-max，但这里 response 数组已是有序的，
     * 学习阶段直接返回原值即可。
     */
    private double normalize(double score, JsonNode response) {
        return score;
    }

    /**
     * 把分数钳制到 [0, 1]。
     * 防止某些异常返回（如负数 logit）污染排序。
     */
    private double clamp01(double v) {
        if (v < 0) return 0;
        if (v > 1) return 1;
        return v;
    }
}
