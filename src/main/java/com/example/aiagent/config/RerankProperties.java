package com.example.aiagent.config;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Min;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * Rerank 精排配置（第五阶段步骤 6 新增）。
 *
 * <p>对应 application.yml 里的 {@code llm.rag.rerank} 节点。
 *
 * <h3>这个配置为什么独立于 {@link RagProperties}</h3>
 * RagProperties 装的是"检索阶段"参数（阈值、HNSW、RRF），
 * RerankProperties 装的是"精排阶段"参数（用哪个 Provider、候选上限、最低分）。
 * 两阶段职责不同、调参频率不同，分开配置更清晰，也方便以后单独替换某一段。
 *
 * <h3>Provider 三种取值（核心开关）</h3>
 * <ul>
 *   <li>{@code none} —— 关闭 Rerank，整个精排旁路，行为退回步骤 5（开发期可随时关掉对比效果）</li>
 *   <li>{@code llm-judge} —— 用现有 qwen 模型当裁判，让 LLM 给每个候选打分（零基建，开箱即跑）</li>
 *   <li>{@code tei} —— 对接 TEI 服务跑真正的 BGE-reranker-v2-m3 Cross-Encoder（精度最高，需 GPU 基建）</li>
 * </ul>
 *
 * <h3>企业里的真实用法</h3>
 * 不同环境用不同 Provider，一键切换：
 * <pre>
 *   本地开发 / CI：llm-judge（不需要 GPU）
 *   预发环境：tei（验证真实 Cross-Encoder 效果）
 *   生产环境：tei（主力）+ llm-judge（TEI 挂了自动降级）
 * </pre>
 */
@Validated
@ConfigurationProperties(prefix = "llm.rag.rerank")
public class RerankProperties {

    /**
     * Provider 开关：none / llm-judge / tei。
     *
     * <p>默认 {@code llm-judge}：开箱即跑，不依赖额外基建。
     * 学习阶段先用这个跑通整个链路；准备好 TEI 后切到 {@code tei}。
     */
    private String provider = "llm-judge";

    /**
     * 参与精排的候选上限。
     *
     * <p>含义：RRF 融合后，取前这么多个候选交给 Rerank 打分。
     * Rerank 是 Cross-Encoder，每个候选都要过一次前向传播，候选越多越慢越贵。
     *
     * <p>经验值：通常是最终 topK 的 5~10 倍。RAG 注入 topK=3 时，rerank 20 个候选是常见配置。
     * 太大（如 100）会让 LLM-as-judge 跑几十秒；太小（如 5）失去精排意义。
     */
    @Min(value = 1, message = "rerank.candidate-limit 不能小于 1")
    private int candidateLimit = 20;

    /**
     * Rerank 之后的最低分数阈值（0~1）。
     *
     * <p>含义：候选经 Rerank 打分后，分数低于这个值的会被丢弃，
     * 即使它进了 topK 也不注入 Prompt（防止把"勉强相关"的资料塞给模型，反而误导）。
     *
     * <p>注意：和向量检索的 min-similarity 是两套阈值，量纲不同：
     * <ul>
     *   <li>向量相似度：余弦相似度，范围 0~1（halfvec_cosine_ops 下 distance=1-sim）</li>
     *   <li>Rerank 分数：Cross-Encoder/LLM 输出的相关性分，范围 0~1（已归一化）</li>
     * </ul>
     * Rerank 分数通常比向量相似度更"克制"——真正不相关的会明显低（0.1~0.3），
     * 所以这个阈值可以比 min-similarity 设得低一些（如 0.3）。
     */
    @DecimalMin(value = "0.0", message = "rerank.min-score 不能小于 0")
    @DecimalMax(value = "1.0", message = "rerank.min-score 不能大于 1")
    private double minScore = 0.3;

    /**
     * TEI 服务地址（provider=tei 时生效）。
     *
     * <p>TEI（Text Embeddings Inference）是 HuggingFace 的推理服务，
     * 支持 /rerank 端点跑 BGE-reranker-v2-m3 这类 Cross-Encoder。
     * 典型本地部署：{@code http://127.0.0.1:8082}（注意和 chat/embedding 的 8080 错开）。
     */
    private TeiProperties tei = new TeiProperties();

    /**
     * LLM-as-judge 配置（provider=llm-judge 时生效）。
     */
    private LlmJudgeProperties llmJudge = new LlmJudgeProperties();

    /**
     * TEI 服务配置。
     */
    public static class TeiProperties {
        /** TEI 基础地址，默认本地 8082 端口。 */
        private String baseUrl = "http://127.0.0.1:8082";
        /** 调用 TEI 的超时时间（毫秒），超时降级到 llm-judge。 */
        private int timeoutMs = 5000;
        /** 是否对返回分数做归一化（TEI 默认输出 sigmoid 后的 0~1，一般不需要再归一化）。 */
        private boolean normalize = false;

        public String getBaseUrl() { return baseUrl; }
        public void setBaseUrl(String baseUrl) { this.baseUrl = baseUrl; }
        public int getTimeoutMs() { return timeoutMs; }
        public void setTimeoutMs(int timeoutMs) { this.timeoutMs = timeoutMs; }
        public boolean isNormalize() { return normalize; }
        public void setNormalize(boolean normalize) { this.normalize = normalize; }
    }

    /**
     * LLM-as-judge 配置。
     */
    public static class LlmJudgeProperties {
        /**
         * 复用哪个模型当裁判。
         * <ul>
         *   <li>{@code chat} —— 复用 llm.chat（当前 Qwen3.6-27B Q3_K_M，默认）</li>
         *   <li>（预留：未来可指向一个更轻量的判官模型）</li>
         * </ul>
         */
        private String modelRef = "chat";
        /** 单次评分请求超时（毫秒），防止 LLM 卡住拖垮整个检索。 */
        private int timeoutMs = 10000;
        /**
         * 每个 chunk 的最大输入字符数（截断）。
         * LLM 打分不需要看完整长文，截断到 500 字足够判断相关性，省 token。
         */
        private int maxChunkChars = 500;

        public String getModelRef() { return modelRef; }
        public void setModelRef(String modelRef) { this.modelRef = modelRef; }
        public int getTimeoutMs() { return timeoutMs; }
        public void setTimeoutMs(int timeoutMs) { this.timeoutMs = timeoutMs; }
        public int getMaxChunkChars() { return maxChunkChars; }
        public void setMaxChunkChars(int maxChunkChars) { this.maxChunkChars = maxChunkChars; }
    }

    // ============================================================
    // getter / setter
    // ============================================================

    public String getProvider() { return provider; }
    public void setProvider(String provider) { this.provider = provider; }

    public int getCandidateLimit() { return candidateLimit; }
    public void setCandidateLimit(int candidateLimit) { this.candidateLimit = candidateLimit; }

    public double getMinScore() { return minScore; }
    public void setMinScore(double minScore) { this.minScore = minScore; }

    public TeiProperties getTei() { return tei; }
    public void setTei(TeiProperties tei) { this.tei = tei; }

    public LlmJudgeProperties getLlmJudge() { return llmJudge; }
    public void setLlmJudge(LlmJudgeProperties llmJudge) { this.llmJudge = llmJudge; }

    /**
     * 是否启用 Rerank（provider != none）。
     * 调用方用它做短路，避免每次都判字符串。
     */
    public boolean isEnabled() {
        return provider != null && !"none".equalsIgnoreCase(provider.trim());
    }

    /**
     * 判断 provider 是否为指定值（大小写不敏感，trim）。
     */
    public boolean isProvider(String value) {
        return provider != null && provider.trim().equalsIgnoreCase(value);
    }
}
