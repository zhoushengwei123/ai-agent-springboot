package com.example.aiagent.customer.rag.config;

import com.example.aiagent.customer.rag.queryrewrite.dto.RewriteStrategy;
import jakarta.validation.constraints.Min;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

import java.time.Duration;
import java.util.Arrays;
import java.util.List;

/**
 * 客服 RAG Query 改写配置（阶段：query-rewrite）。
 *
 * <p><b>职责边界</b>：承载 Query 改写模块的所有可调参数——总开关、Flash 小模型连接、
 * 决策门规则、两级缓存、熔断器。它不负责执行改写；真正编排在
 * {@code QueryRewriteService}。</p>
 *
 * <p><b>为什么独立成类</b>（对标 {@link CustomerRagRetrievalProperties} 的设计）：</p>
 * <ul>
 *   <li>改写是 RAG 的前置优化层，和检索/Rerank 的关注点完全不同，独立配置避免互相影响。</li>
 *   <li>改写参数敏感（温度、超时、熔断阈值），需要独立调参和灰度，不能和检索参数混着改。</li>
 *   <li>方便整体下线：{@code enabled=false} 时改写层完全旁路，图仍正常执行。</li>
 * </ul>
 *
 * <p><b>配置绑定约定</b>（对齐项目其它 ConfigurationProperties）：</p>
 * <ul>
 *   <li>camelCase Java 字段 ↔ kebab-case yaml key（如 {@code baseUrl} ↔ {@code base-url}）。</li>
 *   <li>{@code @Validated} 启用 JSR-303 校验，启动时即发现配置错误（如超时为负）。</li>
 *   <li>无需 {@code @EnableConfigurationProperties}——{@code AiAgentApplication} 已开
 *       {@code @ConfigurationPropertiesScan}，会自动扫到本类。</li>
 * </ul>
 */
@Validated
@ConfigurationProperties(prefix = "customer.rag.query-rewrite")
public class CustomerRagQueryRewriteProperties {

    /** 总开关。false 时改写层完全旁路，图仍正常执行（query_rewrite 节点直接透传原句）。 */
    private boolean enabled = true;

    /** Flash 小模型 base-url。复用主模型配置（${LLM_CHAT_BASE_URL}）。 */
    private String baseUrl = "http://127.0.0.1:8080/v1";

    /** Flash 小模型 api-key。复用主模型 key（同一 GLM 账号可调所有模型）。 */
    private String apiKey = "local";

    /** Flash 小模型名。glm-4.5-flash 延迟低、成本低，专门给改写这种轻量任务用。 */
    private String model = "glm-4.5-flash";

    /** 0.0：确定性改写。同 query 每次结果相同，配合缓存可复现、可排查。 */
    private double temperature = 0.0;

    /** 单句口语化改写的输出预算。128 足够表达完整检索 Query，又避免 Flash 模型闲聊。 */
    @Min(value = 32, message = "customer.rag.query-rewrite.rewrite-max-tokens 不能小于 32")
    private int rewriteMaxTokens = 128;

    /** 指代消解会携带历史摘要，输出仍是一句，但为歧义消解保留更安全的空间。 */
    @Min(value = 32, message = "customer.rag.query-rewrite.decompress-max-tokens 不能小于 32")
    private int decompressMaxTokens = 192;

    /** 多意图拆分最多返回 3 条独立检索 Query；64 Token 在中文场景容易截断最后一条。 */
    @Min(value = 64, message = "customer.rag.query-rewrite.decompose-max-tokens 不能小于 64")
    private int decomposeMaxTokens = 256;

    /** 1500ms：改写是检索前置，不能吃掉检索的延迟预算（客服 P95 < 3s）。 */
    @Min(value = 200, message = "customer.rag.query-rewrite.timeout-ms 不能小于 200")
    private int timeoutMs = 1500;

    /** 决策门：query 长度小于此值视为太短（"hi""谢谢"无语义），跳过改写。 */
    @Min(value = 1, message = "customer.rag.query-rewrite.min-length 不能小于 1")
    private int minLength = 4;

    /** 决策门：query 长度大于此值视为太长（已富信息），改写收益低且易丢信息，跳过。 */
    @Min(value = 50, message = "customer.rag.query-rewrite.max-length 不能小于 50")
    private int maxLength = 200;

    /**
     * 决策门：命中即跳过改写的业务编号正则。订单号、长数字串、电话等必须原样透传给检索/SQL，
     * 改写无意义且可能截断（如把"RO-000001"改成"RO-1"）。
     */
    private List<String> passThroughRegex = Arrays.asList(
            "\\bRO-\\d{6}\\b",   // 客服系统订单号
            "\\d{10,}"           // 长数字串（运单号/手机号等）
    );

    /** 两级缓存配置。 */
    private Cache cache = new Cache();

    /** 熔断器配置。 */
    private CircuitBreaker circuitBreaker = new CircuitBreaker();

    // ============================================================
    // 嵌套配置类
    // ============================================================

    /** 两级缓存：L1 Caffeine（本地）+ L2 Redis（分布式）。 */
    public static class Cache {
        /** 缓存总开关。 */
        private boolean enabled = true;
        /** L1 Caffeine 最大条目数。客服热门 query 远小于 5 万。 */
        @Min(value = 100, message = "l1-max-size 不能小于 100")
        private int l1MaxSize = 50000;
        /** L1 TTL（小时）。政策类 query 相对稳定，24h 合理。 */
        @Min(value = 1, message = "l1-ttl-hours 不能小于 1")
        private int l1TtlHours = 24;
        /** L2 Redis TTL（小时）。和 L1 保持一致，避免多实例缓存不同步太久。 */
        @Min(value = 1, message = "l2-ttl-hours 不能小于 1")
        private int l2TtlHours = 24;

        public boolean isEnabled() { return enabled; }
        public void setEnabled(boolean enabled) { this.enabled = enabled; }
        public int getL1MaxSize() { return l1MaxSize; }
        public void setL1MaxSize(int l1MaxSize) { this.l1MaxSize = l1MaxSize; }
        public int getL1TtlHours() { return l1TtlHours; }
        public void setL1TtlHours(int l1TtlHours) { this.l1TtlHours = l1TtlHours; }
        public int getL2TtlHours() { return l2TtlHours; }
        public void setL2TtlHours(int l2TtlHours) { this.l2TtlHours = l2TtlHours; }
    }

    /** Resilience4j 熔断器配置。LLM 持续不可用时跳过改写（fail-open）。 */
    public static class CircuitBreaker {
        /** 失败率阈值（百分比）。最近 N 次请求失败率超过此值时熔断。 */
        @Min(value = 1, message = "failure-rate-threshold 不能小于 1")
        private int failureRateThreshold = 50;
        /** 滑动窗口大小。统计最近多少次请求的失败率。 */
        @Min(value = 5, message = "sliding-window-size 不能小于 5")
        private int slidingWindowSize = 20;
        /** 熔断打开后等待多少秒再尝试半开恢复。 */
        @Min(value = 5, message = "wait-duration-in-open-state-seconds 不能小于 5")
        private int waitDurationInOpenStateSeconds = 30;

        public int getFailureRateThreshold() { return failureRateThreshold; }
        public void setFailureRateThreshold(int failureRateThreshold) { this.failureRateThreshold = failureRateThreshold; }
        public int getSlidingWindowSize() { return slidingWindowSize; }
        public void setSlidingWindowSize(int slidingWindowSize) { this.slidingWindowSize = slidingWindowSize; }
        public int getWaitDurationInOpenStateSeconds() { return waitDurationInOpenStateSeconds; }
        public void setWaitDurationInOpenStateSeconds(int waitDurationInOpenStateSeconds) { this.waitDurationInOpenStateSeconds = waitDurationInOpenStateSeconds; }
    }

    // ============================================================
    // 便捷方法
    // ============================================================

    /** 超时转 Duration（Resilience4j TimeLimiter 和 Future.get 都用 Duration）。 */
    public Duration timeoutDuration() {
        return Duration.ofMillis(timeoutMs);
    }

    // ============================================================
    // Getter / Setter
    // ============================================================

    public boolean isEnabled() { return enabled; }
    public void setEnabled(boolean enabled) { this.enabled = enabled; }

    public String getBaseUrl() { return baseUrl; }
    public void setBaseUrl(String baseUrl) { this.baseUrl = baseUrl; }

    public String getApiKey() { return apiKey; }
    public void setApiKey(String apiKey) { this.apiKey = apiKey; }

    public String getModel() { return model; }
    public void setModel(String model) { this.model = model; }

    public double getTemperature() { return temperature; }
    public void setTemperature(double temperature) { this.temperature = temperature; }

    public int getRewriteMaxTokens() { return rewriteMaxTokens; }
    public void setRewriteMaxTokens(int rewriteMaxTokens) { this.rewriteMaxTokens = rewriteMaxTokens; }
    public int getDecompressMaxTokens() { return decompressMaxTokens; }
    public void setDecompressMaxTokens(int decompressMaxTokens) { this.decompressMaxTokens = decompressMaxTokens; }
    public int getDecomposeMaxTokens() { return decomposeMaxTokens; }
    public void setDecomposeMaxTokens(int decomposeMaxTokens) { this.decomposeMaxTokens = decomposeMaxTokens; }

    /**
     * 按改写策略返回输出上限。
     *
     * <p>不能继续用一个全局 64：REWRITE、DECOMPRESS、DECOMPOSE 的输出结构不同。
     * 但也不让 Flash 模型继承主模型的 2048 Token，避免轻量前处理吞掉主链路成本。</p>
     */
    public int maxTokensFor(RewriteStrategy strategy) {
        return switch (strategy) {
            case REWRITE -> rewriteMaxTokens;
            case DECOMPRESS -> decompressMaxTokens;
            case DECOMPOSE -> decomposeMaxTokens;
            case SKIP -> 0;
        };
    }

    public int getTimeoutMs() { return timeoutMs; }
    public void setTimeoutMs(int timeoutMs) { this.timeoutMs = timeoutMs; }

    public int getMinLength() { return minLength; }
    public void setMinLength(int minLength) { this.minLength = minLength; }

    public int getMaxLength() { return maxLength; }
    public void setMaxLength(int maxLength) { this.maxLength = maxLength; }

    public List<String> getPassThroughRegex() { return passThroughRegex; }
    public void setPassThroughRegex(List<String> passThroughRegex) { this.passThroughRegex = passThroughRegex; }

    public Cache getCache() { return cache; }
    public void setCache(Cache cache) { this.cache = cache; }

    public CircuitBreaker getCircuitBreaker() { return circuitBreaker; }
    public void setCircuitBreaker(CircuitBreaker circuitBreaker) { this.circuitBreaker = circuitBreaker; }
}
