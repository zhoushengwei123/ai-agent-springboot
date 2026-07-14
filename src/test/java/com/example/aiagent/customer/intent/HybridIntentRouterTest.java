package com.example.aiagent.customer.intent;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * HybridIntentRouter 单元测试。
 *
 * <p>测试重点不是模型本身，而是“双路编排决策”：
 * 规则什么时候可以直通，什么时候要调 LLM，LLM 覆盖后如何保守合并风险，
 * 以及 LLM 失败时是否能安全回退规则层。</p>
 */
class HybridIntentRouterTest {

    private CustomerIntentProperties intentProperties;
    private RuleBasedIntentRouter ruleBasedIntentRouter;
    private LlmIntentRouter llmIntentRouter;
    private HybridIntentRouter hybridIntentRouter;

    @BeforeEach
    void setUp() {
        intentProperties = new CustomerIntentProperties();
        ruleBasedIntentRouter = mock(RuleBasedIntentRouter.class);
        llmIntentRouter = mock(LlmIntentRouter.class);
        hybridIntentRouter = new HybridIntentRouter(intentProperties, ruleBasedIntentRouter, llmIntentRouter);
    }

    @Test
    void shouldAcceptRuleDirectlyWhenRuleIsStable() {
        RuleIntentAnalysisSnapshot snapshot = snapshot(
                response("REFUND", "RETAIL", "NEGATIVE", "MEDIUM", "HUMAN_QUEUE",
                        false, 0.91, List.of("退款", "退货"), "RULE", "规则命中退款"),
                1,
                2,
                null,
                List.of("REFUND")
        );
        when(ruleBasedIntentRouter.analyzeWithDiagnostics(1L, "我要退款退货")).thenReturn(snapshot);

        IntentAnalysisResponse result = hybridIntentRouter.analyze(1L, "我要退款退货");

        assertThat(result.analysisSource()).isEqualTo("HYBRID_RULE_ACCEPTED");
        assertThat(result.intentCode()).isEqualTo("REFUND");
        verifyNoInteractions(llmIntentRouter);
    }

    @Test
    void shouldCallLlmWhenRuleReturnsUnknown() {
        RuleIntentAnalysisSnapshot snapshot = snapshot(
                response("UNKNOWN", "GENERAL", "NEUTRAL", "NONE", "HUMAN_QUEUE",
                        false, 0.35, List.of(), "RULE", "规则未命中"),
                0,
                0,
                null,
                List.of()
        );
        when(ruleBasedIntentRouter.analyzeWithDiagnostics(1L, "这个订单超过七天质量问题还能退吗")).thenReturn(snapshot);
        when(llmIntentRouter.analyze(1L, "这个订单超过七天质量问题还能退吗")).thenReturn(
                response("REFUND", "RETAIL", "NEGATIVE", "MEDIUM", "HUMAN_QUEUE",
                        false, 0.84, List.of("超过七天", "质量问题"), "LLM", "LLM 判断主诉求是售后退款")
        );

        IntentAnalysisResponse result = hybridIntentRouter.analyze(1L, "这个订单超过七天质量问题还能退吗");

        assertThat(result.intentCode()).isEqualTo("REFUND");
        assertThat(result.analysisSource()).isEqualTo("HYBRID_LLM_OVERRIDE");
        verify(llmIntentRouter).analyze(1L, "这个订单超过七天质量问题还能退吗");
    }

    @Test
    void shouldKeepHigherRiskAndEscalationWhenLlmOverridesIntent() {
        RuleIntentAnalysisSnapshot snapshot = snapshot(
                response("COMPLAINT", "COMPLAINT", "ANGRY", "HIGH", "ESCALATION_QUEUE",
                        true, 0.95, List.of("投诉", "12315"), "RULE", "规则把这条消息识别为投诉升级"),
                2,
                2,
                1,
                List.of("COMPLAINT", "LOGISTICS")
        );
        when(ruleBasedIntentRouter.analyzeWithDiagnostics(1L, "物流三天没更新，再不处理我就投诉到12315")).thenReturn(snapshot);
        when(llmIntentRouter.analyze(1L, "物流三天没更新，再不处理我就投诉到12315")).thenReturn(
                response("LOGISTICS", "RETAIL", "NEGATIVE", "NONE", "SELF_SERVICE",
                        false, 0.86, List.of("物流", "没更新"), "LLM", "LLM 认为主诉求是物流异常，投诉只是风险信号")
        );

        IntentAnalysisResponse result = hybridIntentRouter.analyze(1L, "物流三天没更新，再不处理我就投诉到12315");

        assertThat(result.intentCode()).isEqualTo("LOGISTICS");
        assertThat(result.riskLevel()).isEqualTo("HIGH");
        assertThat(result.routeTarget()).isEqualTo("ESCALATION_QUEUE");
        assertThat(result.shouldEscalate()).isTrue();
        assertThat(result.analysisSource()).isEqualTo("HYBRID_LLM_OVERRIDE");
    }

    @Test
    void shouldFallbackToRuleWhenLlmFails() {
        RuleIntentAnalysisSnapshot snapshot = snapshot(
                response("POLICY_CONSULT", "GOVERNMENT", "NEUTRAL", "NONE", "SELF_SERVICE",
                        false, 0.83, List.of("材料"), "RULE", "规则只靠材料这个泛化词命中了政策咨询"),
                1,
                1,
                null,
                List.of("POLICY_CONSULT")
        );
        when(ruleBasedIntentRouter.analyzeWithDiagnostics(1L, "质量问题退货需要什么材料")).thenReturn(snapshot);
        when(llmIntentRouter.analyze(1L, "质量问题退货需要什么材料")).thenThrow(new IllegalStateException("模型不可用"));

        IntentAnalysisResponse result = hybridIntentRouter.analyze(1L, "质量问题退货需要什么材料");

        assertThat(result.intentCode()).isEqualTo("POLICY_CONSULT");
        assertThat(result.analysisSource()).isEqualTo("HYBRID_RULE_FALLBACK");
        assertThat(result.explanation()).contains("LLM 分类失败");
    }

    @Test
    void shouldFallbackToRuleWhenLlmStillReturnsUnknown() {
        RuleIntentAnalysisSnapshot snapshot = snapshot(
                response("TECH_SUPPORT", "SAAS_IT", "NEGATIVE", "MEDIUM", "HUMAN_QUEUE",
                        false, 0.85, List.of("登录不了", "500"), "RULE", "规则命中技术支持"),
                2,
                2,
                1,
                List.of("TECH_SUPPORT", "COMPLAINT")
        );
        when(ruleBasedIntentRouter.analyzeWithDiagnostics(1L, "系统登录不了，接口一直500")).thenReturn(snapshot);
        when(llmIntentRouter.analyze(1L, "系统登录不了，接口一直500")).thenReturn(
                response("UNKNOWN", "GENERAL", "NEUTRAL", "NONE", "HUMAN_QUEUE",
                        false, 0.40, List.of(), "LLM", "LLM 无法明确判断")
        );

        IntentAnalysisResponse result = hybridIntentRouter.analyze(1L, "系统登录不了，接口一直500");

        assertThat(result.intentCode()).isEqualTo("TECH_SUPPORT");
        assertThat(result.analysisSource()).isEqualTo("HYBRID_RULE_FALLBACK");
        assertThat(result.explanation()).contains("LLM 仍返回 UNKNOWN");
    }

    private RuleIntentAnalysisSnapshot snapshot(IntentAnalysisResponse result,
                                                int matchedRuleCount,
                                                int bestKeywordHitCount,
                                                Integer secondKeywordHitCount,
                                                List<String> candidateIntentCodes) {
        return new RuleIntentAnalysisSnapshot(
                result,
                matchedRuleCount,
                candidateIntentCodes,
                bestKeywordHitCount,
                secondKeywordHitCount
        );
    }

    private IntentAnalysisResponse response(String intentCode,
                                            String businessType,
                                            String sentiment,
                                            String riskLevel,
                                            String routeTarget,
                                            boolean shouldEscalate,
                                            double confidence,
                                            List<String> matchedKeywords,
                                            String analysisSource,
                                            String explanation) {
        return new IntentAnalysisResponse(
                intentCode,
                businessType,
                sentiment,
                riskLevel,
                routeTarget,
                shouldEscalate,
                confidence,
                matchedKeywords,
                analysisSource,
                explanation
        );
    }
}
