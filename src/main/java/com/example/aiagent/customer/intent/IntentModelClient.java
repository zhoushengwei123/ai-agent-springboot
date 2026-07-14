package com.example.aiagent.customer.intent;

import lombok.extern.slf4j.Slf4j;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.client.RestClient;

import java.util.List;
import java.util.Map;

/**
 * Python 意图分类模型 HTTP 客户端。
 *
 * <p>这个类只做一件事：把用户文本 POST 到 FastAPI 推理服务，并把响应反序列化成
 * {@link IntentPredictionResult}。它不做业务兜底、不决定风险等级、不写数据库。
 * 这些职责分别由 {@link ModelBackedIntentRouter}、{@link IntentDecisionPolicy}
 * 和 {@link IntentAnalysisService} 负责。</p>
 *
 * <p>为什么不用裸 {@code RestClient.builder()}：
 * 本项目 Boot 4 + Jackson 2/3 双轨并存，统一使用容器注入的 {@link RestClient.Builder}，
 * 可以复用 {@code RestClientConfig} 中已经配置好的 Jackson 2 message converters。</p>
 */
@Slf4j
@Component
public class IntentModelClient {

    private final IntentModelProperties properties;
    private final RestClient restClient;

    public IntentModelClient(IntentModelProperties properties, RestClient.Builder restClientBuilder) {
        this.properties = properties;
        SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
        requestFactory.setConnectTimeout(properties.getConnectTimeout());
        requestFactory.setReadTimeout(properties.getReadTimeout());
        this.restClient = restClientBuilder
                .clone()
                .baseUrl(properties.getBaseUrl())
                .requestFactory(requestFactory)
                .build();
    }

    /**
     * 调用 Python 模型服务预测用户意图。
     *
     * <p>messageText 表示用户原始消息；返回值是模型原始概率输出。
     * 副作用：发起一次 HTTP 请求。调用方必须捕获异常并回退旧链路，不能让模型服务抖动影响客服主流程。</p>
     */
    public IntentPredictionResult predict(String messageText) {
        if (!StringUtils.hasText(messageText)) {
            throw new IllegalArgumentException("messageText 不能为空");
        }
        Map<String, Object> request = Map.of(
                "text", messageText,
                "history", List.of()
        );
        IntentPredictionResult result = restClient.post()
                .uri(properties.getPredictPath())
                .contentType(MediaType.APPLICATION_JSON)
                .body(request)
                .retrieve()
                .body(IntentPredictionResult.class);
        if (result == null) {
            throw new IllegalStateException("模型服务返回空响应");
        }
        log.debug("Intent model predicted intent={}, confidence={}, modelVersion={}, latencyMs={}",
                result.primaryIntent(), result.confidence(), result.modelVersion(), result.latencyMs());
        return result;
    }
}
