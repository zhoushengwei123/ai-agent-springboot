package com.example.aiagent.springai.review;

import com.example.aiagent.dto.RagChatResponse;
import com.example.aiagent.springai.review.dto.ReviewVerifyRequest;
import com.example.aiagent.springai.review.dto.ReviewVerifyResponse;
import org.springframework.ai.chat.client.ChatClientRequest;
import org.springframework.ai.chat.client.ChatClientResponse;
import org.springframework.ai.chat.client.advisor.api.CallAdvisor;
import org.springframework.ai.chat.client.advisor.api.CallAdvisorChain;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.stereotype.Service;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 第八阶段 review 独立验收服务。
 *
 * <p>为什么专门做这层：
 * 主纲要求每阶段都要能通过 HTTP API + 断点验证核心概念。
 * 如果只把 ReviewAdvisor 挂到真实业务链路里，你每次都得先构造完整 RAG / Agent 请求，
 * 才能验证某一条门禁规则，调试效率太低。
 *
 * <p>所以这里专门提供一个“只验证门禁”的轻量入口：
 * - 输入：问题、候选答案、事实上下文
 * - 输出：是否通过、失败原因、兜底答案
 *
 * 这非常适合第八阶段学习：
 * 先把门禁规则看清，再去看它如何嵌进真实链路。
 */
@Service
public class ReviewVerificationService {

    private final ReviewAdvisor reviewAdvisor;

    public ReviewVerificationService(ReviewAdvisor reviewAdvisor) {
        this.reviewAdvisor = reviewAdvisor;
    }

    /**
     * 执行一次独立的 review 验证。
     */
    public ReviewVerifyResponse verify(ReviewVerifyRequest request) {
        ChatClientRequest advisorRequest = ChatClientRequest.builder()
                .prompt(new Prompt(request.getQuestion()))
                .context(buildContext(request))
                .build();

        ChatClientResponse reviewed = reviewAdvisor.adviseCall(
                advisorRequest,
                new StaticAnswerChain(request.getAnswer())
        );

        ReviewResult reviewResult = (ReviewResult) reviewed.context().get(ReviewAdvisor.REVIEW_RESULT);
        ReviewVerifyResponse response = new ReviewVerifyResponse();
        response.setApproved(reviewResult.approved());
        response.setFinalAnswer(reviewed.chatResponse().getResult().getOutput().getText());
        response.setFallbackAnswer(reviewResult.fallbackAnswer());
        response.setFindings(reviewResult.findings().stream().map(ReviewFinding::message).toList());
        response.setJudgeSummary(reviewResult.judgeSummary());
        return response;
    }

    private Map<String, Object> buildContext(ReviewVerifyRequest request) {
        // 这里不用 Map.of(...)，因为调试接口里多个字段允许为空。
        // Map.of 遇到 null 会直接抛 NullPointerException，不利于学习阶段做最小验证。
        Map<String, Object> context = new LinkedHashMap<>();
        context.put(ReviewAdvisorContext.CHAIN_TYPE, request.getChainType() == null ? "rag" : request.getChainType());
        context.put(ReviewAdvisorContext.USER_QUESTION, request.getQuestion() == null ? "" : request.getQuestion());
        context.put(ReviewAdvisorContext.REQUIRE_REFERENCES, request.isRequireReferences());
        context.put(ReviewAdvisorContext.REQUIRE_JSON, request.isRequireJson());
        context.put(ReviewAdvisorContext.HAS_PENDING_ACTION, request.isHasPendingAction());
        context.put(ReviewAdvisorContext.PENDING_TOOL_NAME,
                request.getPendingToolName() == null ? "" : request.getPendingToolName());
        context.put(ReviewAdvisorContext.PENDING_CONFIRM_MESSAGE,
                request.getPendingConfirmMessage() == null ? "" : request.getPendingConfirmMessage());
        context.put(ReviewAdvisorContext.ENABLE_LLM_JUDGE, request.isEnableLlmJudge());
        context.put(ReviewAdvisorContext.REFERENCES, List.of(
                new RagChatResponse.Reference(1L, "示例内容", "员工手册-年假", 0.91)
        ));
        context.put(ReviewAdvisorContext.NO_CONTEXT, false);
        return context;
    }

    /**
     * 一个最小的 CallAdvisorChain stub。
     *
     * <p>用途和测试里的 stub 一样：
     * 我们这里只想验证 ReviewAdvisor 自身的行为，不想真的再调一次模型。
     */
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
