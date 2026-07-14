package com.example.aiagent.springai.rag;

import com.example.aiagent.config.ChatModelProperties;
import com.example.aiagent.dto.RagChatRequest;
import com.example.aiagent.dto.RagChatResponse;
import com.example.aiagent.service.ConversationService;
import com.example.aiagent.springai.review.ReviewAdvisor;
import com.example.aiagent.springai.review.ReviewAdvisorContext;
import com.example.aiagent.springai.review.ReviewFinding;
import com.example.aiagent.springai.review.ReviewResult;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.ChatClientResponse;
import org.springframework.ai.chat.client.advisor.MessageChatMemoryAdvisor;
import org.springframework.ai.chat.memory.ChatMemory;
import org.springframework.stereotype.Service;

import java.util.List;

/**
 * Spring AI Advisor 版 RAG 聊天服务（第 4 阶段入口服务）。
 *
 * <p>职责：
 * <ul>
 *   <li>负责 HTTP 请求之外的业务入口：解析 conversationId、调用 ChatClient、组装响应；</li>
 *   <li>不再手写"检索 + 拼 Prompt + 调模型"的大段编排；</li>
 *   <li>把 RAG 编排交给 {@link HybridRetrievalAdvisor}，把会话记忆交给
 *       {@link MessageChatMemoryAdvisor}。</li>
 * </ul>
 *
 * <p>和手写版 {@code RagChatService} 的关系：
 * 手写版保留不删，继续作为对照基准；本类新增为 /api/v2/rag/chat。
 * 面试时要讲清楚：Spring AI 版不是把 HybridSearchService 推倒重写，
 * 而是把它封装进 Advisor 链，让 RAG 成为 ChatClient 的可插拔能力。
 */
@Service
public class SpringAiRagChatService {

    private final ChatClient chatClient;
    private final ConversationService conversationService;
    private final HybridRetrievalAdvisor retrievalAdvisor;
    private final ReviewAdvisor reviewAdvisor;

    public SpringAiRagChatService(ChatClient.Builder chatClientBuilder,
                                  ChatModelProperties chatModelProperties,
                                  ChatMemory chatMemory,
                                  ConversationService conversationService,
                                  HybridRetrievalAdvisor retrievalAdvisor,
                                  ReviewAdvisor reviewAdvisor) {
        this.conversationService = conversationService;
        this.retrievalAdvisor = retrievalAdvisor;
        this.reviewAdvisor = reviewAdvisor;

        // 第 1 步：复用第 3 阶段的 MessageChatMemoryAdvisor。
        // RAG 和普通聊天一样需要多轮上下文，但本类不再手动 addMessage/getRecentMessages。
        // 记忆的加载和保存统一交给 Advisor，避免重复写 chat_message。
        MessageChatMemoryAdvisor memoryAdvisor = MessageChatMemoryAdvisor.builder(chatMemory).build();

        // 第 2 步：构造带默认 system prompt 和 Memory Advisor 的 ChatClient。
        // Retrieval Advisor 需要根据每次请求的 topK/question 动态取参数，所以在调用时按次传入。
        this.chatClient = chatClientBuilder
                .defaultSystem(chatModelProperties.systemPrompt())
                .defaultAdvisors(memoryAdvisor)
                .build();
    }

    /**
     * 执行 Advisor 版 RAG 问答。
     *
     * @param request question/topK/conversationId
     * @return answer + conversationId + references
     */
    public RagChatResponse chat(RagChatRequest request) {
        String question = request.getQuestion();

        // 第 1 步：只解析/创建会话，不手动保存消息。
        // 第 3 阶段已经把消息持久化交给 MessageChatMemoryAdvisor；
        // 如果这里也 addMessage，会导致同一轮 user/assistant 存两遍。
        String conversationId = conversationService.resolveConversationId(
                request.getConversationId(), question);

        // 第 2 步：调用 ChatClient，并给两个 Advisor 传参数：
        //   - ChatMemory.CONVERSATION_ID：给 Memory Advisor 按会话隔离历史；
        //   - springai.rag.*：给 Retrieval Advisor 检索知识库。
        ChatClientResponse clientResponse = chatClient.prompt()
                .user(question)
                .advisors(advisorSpec -> advisorSpec
                        .param(ChatMemory.CONVERSATION_ID, conversationId)
                        .param(SpringAiRagAdvisorContext.QUESTION, question)
                        .param(SpringAiRagAdvisorContext.TOP_K, request.getTopK())
                        // 第八阶段：告诉 ReviewAdvisor，这次链路需要做最终输出门禁。
                        // 这里先默认启用规则评审，LLM Judge 通过显式请求参数控制。
                        .param(ReviewAdvisorContext.CHAIN_TYPE, "rag")
                        .param(ReviewAdvisorContext.REQUIRE_REFERENCES, true)
                        .param(ReviewAdvisorContext.USER_QUESTION, question)
                        .param(ReviewAdvisorContext.ENABLE_LLM_JUDGE, request.isEnableLlmJudgeReview())
                        .advisors(retrievalAdvisor))
                .advisors(reviewAdvisor)
                .call()
                .chatClientResponse();

        String answer = clientResponse.chatResponse()
                .getResult()
                .getOutput()
                .getText();

        @SuppressWarnings("unchecked")
        List<RagChatResponse.Reference> references =
                (List<RagChatResponse.Reference>) clientResponse.context()
                        .getOrDefault(SpringAiRagAdvisorContext.REFERENCES, List.of());

        RagChatResponse response = new RagChatResponse();
        response.setAnswer(answer);
        response.setConversationId(conversationId);
        response.setHasReference(!references.isEmpty());
        response.setReferences(references);
        Object reviewResult = clientResponse.context().get(ReviewAdvisor.REVIEW_RESULT);
        if (reviewResult instanceof ReviewResult rr) {
            response.setReviewPassed(rr.approved());
            response.setReviewSummary(rr.findings().stream().map(ReviewFinding::message).toList());
        }
        return response;
    }
}
