package com.example.aiagent.springai.rag;

import com.example.aiagent.dto.RagChatResponse;
import com.example.aiagent.dto.SearchResult;
import com.example.aiagent.service.HybridSearchService;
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
import static org.mockito.Mockito.when;

/**
 * HybridRetrievalAdvisor 单元测试。
 *
 * <p>测试目标：
 * 只验证 Advisor 的编排职责：调用 HybridSearchService、增强 Prompt、把 references
 * 放进响应 context。不连真实模型、不连 pgvector，因为那些属于下层服务自己的测试范围。
 */
class HybridRetrievalAdvisorTest {

    @Test
    void shouldInjectRetrievedContextAndExposeReferences() {
        HybridSearchService hybridSearchService = mock(HybridSearchService.class);
        when(hybridSearchService.search("年假有几天", 2)).thenReturn(List.of(
                new SearchResult(10L, "入职满一年后可享受带薪年假。", "员工手册-年假", 0.92, 1),
                new SearchResult(11L, "年假申请需提前提交审批。", "员工手册-申请流程", 0.81, 2)
        ));

        HybridRetrievalAdvisor advisor = new HybridRetrievalAdvisor(hybridSearchService);
        CapturingChain chain = new CapturingChain();

        ChatClientRequest request = ChatClientRequest.builder()
                .prompt(new Prompt("年假有几天"))
                .context(Map.of(
                        SpringAiRagAdvisorContext.QUESTION, "年假有几天",
                        SpringAiRagAdvisorContext.TOP_K, 2
                ))
                .build();

        ChatClientResponse response = advisor.adviseCall(request, chain);

        String systemText = chain.capturedRequest.prompt().getSystemMessage().getText();
        assertThat(systemText).contains("【参考资料】");
        assertThat(systemText).contains("入职满一年后可享受带薪年假。");
        assertThat(systemText).contains("员工手册-年假");

        @SuppressWarnings("unchecked")
        List<RagChatResponse.Reference> references =
                (List<RagChatResponse.Reference>) response.context().get(SpringAiRagAdvisorContext.REFERENCES);

        assertThat(references).hasSize(2);
        assertThat(references.get(0).getChunkId()).isEqualTo(10L);
        assertThat(references.get(0).getSource()).isEqualTo("员工手册-年假");
    }

    /**
     * 最小 CallAdvisorChain stub。
     *
     * <p>它不真正调用模型，只记录 Advisor 增强后的 request，并返回一个固定 ChatResponse。
     */
    private static class CapturingChain implements CallAdvisorChain {
        private ChatClientRequest capturedRequest;

        @Override
        public ChatClientResponse nextCall(ChatClientRequest request) {
            this.capturedRequest = request;
            ChatResponse chatResponse = new ChatResponse(List.of(
                    new Generation(new AssistantMessage("测试回答"))
            ));
            return new ChatClientResponse(chatResponse, Map.of());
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
