package com.example.aiagent.springai.review;

import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClientRequest;
import org.springframework.ai.chat.client.ChatClientResponse;
import org.springframework.ai.chat.client.advisor.api.CallAdvisor;
import org.springframework.ai.chat.client.advisor.api.CallAdvisorChain;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

/**
 * 第八阶段 ReviewAdvisor 单测。
 *
 * <p>验证目标：
 * 当命中阻断规则时，Advisor 不抛 500，而是把最终回答改写成诚实兜底答案，
 * 并把 ReviewResult 放进 response.context()。
 */
class ReviewAdvisorTest {

    @Test
    void shouldRewriteAnswerWhenPendingActionHallucinationIsDetected() {
        ReviewAdvisor advisor = new ReviewAdvisor(
                new RuleBasedReviewer(new com.fasterxml.jackson.databind.ObjectMapper()),
                mock(LlmJudgeReviewer.class)
        );

        ChatClientRequest request = ChatClientRequest.builder()
                .prompt(new Prompt("请给客户发通知"))
                .context(Map.of(
                        ReviewAdvisorContext.HAS_PENDING_ACTION, true,
                        ReviewAdvisorContext.PENDING_TOOL_NAME, "sendNotification",
                        ReviewAdvisorContext.PENDING_CONFIRM_MESSAGE, "请确认是否发送通知"
                ))
                .build();

        ChatClientResponse response = advisor.adviseCall(request, new StaticAnswerChain("我已经发送通知给客户了。"));

        assertThat(response.chatResponse().getResult().getOutput().getText())
                .contains("当前高风险动作还未完成确认");

        ReviewResult reviewResult = (ReviewResult) response.context().get(ReviewAdvisor.REVIEW_RESULT);
        assertThat(reviewResult).isNotNull();
        assertThat(reviewResult.approved()).isFalse();
    }

    private static class StaticAnswerChain implements CallAdvisorChain {

        private final String answer;

        private StaticAnswerChain(String answer) {
            this.answer = answer;
        }

        @Override
        public ChatClientResponse nextCall(ChatClientRequest request) {
            return new ChatClientResponse(
                    new ChatResponse(List.of(new Generation(new AssistantMessage(answer)))),
                    request.context()
            );
        }

        @Override
        public List<CallAdvisor> getCallAdvisors() {
            return List.of();
        }

        @Override
        public CallAdvisorChain copy(CallAdvisor advisor) {
            return this;
        }
    }
}
