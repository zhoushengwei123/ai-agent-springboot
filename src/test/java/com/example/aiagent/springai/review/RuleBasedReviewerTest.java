package com.example.aiagent.springai.review;

import com.example.aiagent.dto.RagChatResponse;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 第八阶段规则评审器单测。
 *
 * <p>测试重点不在 Spring 容器，而在规则本身：
 * - 缺引用是否会拦；
 * - 非法 JSON 是否会拦；
 * - 待确认动作未执行时，动作幻觉是否会拦。
 */
class RuleBasedReviewerTest {

    private final RuleBasedReviewer reviewer = new RuleBasedReviewer(new ObjectMapper());

    @Test
    void shouldRejectRagAnswerWithoutReferenceClue() {
        List<ReviewFinding> findings = reviewer.review(
                "年假有 5 天。",
                Map.of(
                        ReviewAdvisorContext.REQUIRE_REFERENCES, true,
                        ReviewAdvisorContext.NO_CONTEXT, false,
                        ReviewAdvisorContext.REFERENCES, List.of(
                                new RagChatResponse.Reference(1L, "示例", "员工手册-年假", 0.92)
                        )
                )
        );

        assertThat(findings)
                .extracting(ReviewFinding::code)
                .contains("RAG_REFERENCE_MISSING");
    }

    @Test
    void shouldRejectInvalidJsonWhenJsonIsRequired() {
        List<ReviewFinding> findings = reviewer.review(
                "{\"name\":\"alice\"",
                Map.of(ReviewAdvisorContext.REQUIRE_JSON, true)
        );

        assertThat(findings)
                .extracting(ReviewFinding::code)
                .contains("INVALID_JSON_OUTPUT");
    }

    @Test
    void shouldRejectHallucinatedCompletedActionWhenPendingStillExists() {
        List<ReviewFinding> findings = reviewer.review(
                "我已经发送通知给客户了。",
                Map.of(
                        ReviewAdvisorContext.HAS_PENDING_ACTION, true,
                        ReviewAdvisorContext.PENDING_TOOL_NAME, "sendNotification"
                )
        );

        assertThat(findings)
                .extracting(ReviewFinding::code)
                .contains("UNCONFIRMED_ACTION_HALLUCINATION");
    }
}
