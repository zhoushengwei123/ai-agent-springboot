package com.example.aiagent.customer.intent;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Primary;
import org.springframework.stereotype.Component;

/**
 * 模型接入后的总意图路由器。
 *
 * <p>这个类是当前 {@link IntentRouter} 的新主入口。它不删除原来的
 * {@link HybridIntentRouter}，而是把它作为稳定兜底链路保留下来，并在外层增加
 * MODEL / SHADOW 两种测试模式。</p>
 *
 * <p>为什么要在外层包一层，而不是直接改 {@link HybridIntentRouter}：
 * HybridIntentRouter 已经承载“规则 + LLM”的教学逻辑，如果把训练模型也塞进去，
 * 会让一个类同时处理三种机制、三套降级策略和三套 trace。外层编排后职责更清楚：
 * Hybrid 负责旧链路，ModelBacked 负责新模型灰度。</p>
 */
@Slf4j
@Primary
@Component
@RequiredArgsConstructor
public class ModelBackedIntentRouter implements IntentRouter {

    private final IntentModelProperties modelProperties;
    private final HybridIntentRouter hybridIntentRouter;
    private final IntentModelClient intentModelClient;
    private final IntentDecisionPolicy intentDecisionPolicy;

    /**
     * 按配置模式执行意图识别。
     *
     * <p>HYBRID：完全沿用旧链路；MODEL：模型作为主决策，失败回退旧链路；
     * SHADOW：旧链路作为真实结果，模型只旁路调用并写入 explanation 观察差异。</p>
     */
    @Override
    public IntentAnalysisResponse analyze(Long tenantId, String messageText) {
        return switch (modelProperties.getMode()) {
            case MODEL -> analyzeWithModelFallback(tenantId, messageText);
            case SHADOW -> analyzeWithShadow(tenantId, messageText);
            case HYBRID -> hybridIntentRouter.analyze(tenantId, messageText);
        };
    }

    private IntentAnalysisResponse analyzeWithModelFallback(Long tenantId, String messageText) {
        try {
            IntentPredictionResult prediction = intentModelClient.predict(messageText);
            return intentDecisionPolicy.toResponse(prediction, messageText, modelProperties);
        } catch (Exception exception) {
            log.warn("Intent model failed, fallback to hybrid router, error={}", exception.getMessage());
            IntentAnalysisResponse fallback = hybridIntentRouter.analyze(tenantId, messageText);
            return appendExplanation(fallback, "模型调用失败，已回退 HYBRID：" + exception.getMessage());
        }
    }

    private IntentAnalysisResponse analyzeWithShadow(Long tenantId, String messageText) {
        IntentAnalysisResponse actual = hybridIntentRouter.analyze(tenantId, messageText);
        try {
            IntentPredictionResult prediction = intentModelClient.predict(messageText);
            IntentAnalysisResponse modelResult = intentDecisionPolicy.toResponse(prediction, messageText, modelProperties);
            String shadowTrace = "；SHADOW 模型结果 intent=" + modelResult.intentCode()
                    + ", confidence=" + modelResult.confidence()
                    + ", modelVersion=" + prediction.modelVersion()
                    + ", datasetVersion=" + prediction.datasetVersion();
            return appendExplanation(actual, shadowTrace);
        } catch (Exception exception) {
            log.warn("Intent model shadow call failed, keep hybrid result, error={}", exception.getMessage());
            return appendExplanation(actual, "；SHADOW 模型调用失败：" + exception.getMessage());
        }
    }

    private IntentAnalysisResponse appendExplanation(IntentAnalysisResponse response, String suffix) {
        return new IntentAnalysisResponse(
                response.intentCode(),
                response.businessType(),
                response.sentiment(),
                response.riskLevel(),
                response.routeTarget(),
                response.shouldEscalate(),
                response.confidence(),
                response.matchedKeywords(),
                response.analysisSource(),
                response.explanation() + suffix
        );
    }
}
