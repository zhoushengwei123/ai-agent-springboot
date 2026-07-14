package com.example.aiagent.customer.intent;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Min;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

import java.time.Duration;

/**
 * 本地意图分类模型服务配置。
 *
 * <p>这个配置只负责“Java 如何调用 Python 推理服务”，不承载训练超参数。
 * 训练相关信息已经写在 {@code models/intent/.../metadata.json}；Java 运行期只需要知道：
 * 服务地址、预测接口、超时、最低置信度和接入模式。</p>
 *
 * <p>配置前缀选择 {@code customer.intent.model}，是为了和现有
 * {@link CustomerIntentProperties} 的规则/LLM Hybrid 参数放在同一个业务域下面。</p>
 */
@Validated
@ConfigurationProperties(prefix = "customer.intent.model")
public class IntentModelProperties {

    /**
     * 接入模式。默认 HYBRID，保证新增模型代码后不改变现有行为。
     */
    private IntentModelMode mode = IntentModelMode.HYBRID;

    /**
     * Python FastAPI 推理服务根地址。
     */
    private String baseUrl = "http://127.0.0.1:18081";

    /**
     * 预测接口路径。
     */
    private String predictPath = "/api/v1/intent/predict";

    /**
     * Java 调模型服务的连接超时。
     */
    private Duration connectTimeout = Duration.ofMillis(500);

    /**
     * Java 等模型服务响应的读取超时。
     */
    private Duration readTimeout = Duration.ofMillis(1500);

    /**
     * 模型结果可被主链路接受的最低置信度。
     */
    @DecimalMin(value = "0.0", message = "customer.intent.model.min-confidence 不能小于 0")
    @DecimalMax(value = "1.0", message = "customer.intent.model.min-confidence 不能大于 1")
    private double minConfidence = 0.55;

    /**
     * 返回给前端/trace 的分数数量上限。
     */
    @Min(value = 1, message = "customer.intent.model.max-score-items 不能小于 1")
    private int maxScoreItems = 5;

    public IntentModelMode getMode() {
        return mode;
    }

    public void setMode(IntentModelMode mode) {
        this.mode = mode;
    }

    public String getBaseUrl() {
        return baseUrl;
    }

    public void setBaseUrl(String baseUrl) {
        this.baseUrl = baseUrl;
    }

    public String getPredictPath() {
        return predictPath;
    }

    public void setPredictPath(String predictPath) {
        this.predictPath = predictPath;
    }

    public Duration getConnectTimeout() {
        return connectTimeout;
    }

    public void setConnectTimeout(Duration connectTimeout) {
        this.connectTimeout = connectTimeout;
    }

    public Duration getReadTimeout() {
        return readTimeout;
    }

    public void setReadTimeout(Duration readTimeout) {
        this.readTimeout = readTimeout;
    }

    public double getMinConfidence() {
        return minConfidence;
    }

    public void setMinConfidence(double minConfidence) {
        this.minConfidence = minConfidence;
    }

    public int getMaxScoreItems() {
        return maxScoreItems;
    }

    public void setMaxScoreItems(int maxScoreItems) {
        this.maxScoreItems = maxScoreItems;
    }
}
