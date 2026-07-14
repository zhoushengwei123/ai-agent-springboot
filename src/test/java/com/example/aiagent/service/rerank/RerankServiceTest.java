package com.example.aiagent.service.rerank;

import com.example.aiagent.config.RerankProperties;
import com.example.aiagent.dto.RerankCandidate;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * RerankService 单元测试。
 *
 * <p>这次补测的重点不是 Provider 本身怎么打分，而是：
 * 当精排打分把所有候选都压到阈值以下时，门面层会不会把真实召回结果全部清空。
 * 第七阶段补售后知识库后，这个保护对 Workflow 很关键。</p>
 */
class RerankServiceTest {

    private RerankProperties rerankProperties;
    private TeiRerankProvider teiRerankProvider;
    private LlmJudgeRerankProvider llmJudgeRerankProvider;

    private RerankService rerankService;

    @BeforeEach
    void setUp() {
        rerankProperties = new RerankProperties();
        rerankProperties.setProvider("llm-judge");
        rerankProperties.setMinScore(0.3);

        teiRerankProvider = mock(TeiRerankProvider.class);
        llmJudgeRerankProvider = mock(LlmJudgeRerankProvider.class);
        when(llmJudgeRerankProvider.name()).thenReturn("llm-judge");

        rerankService = new RerankService(rerankProperties, teiRerankProvider, llmJudgeRerankProvider);
    }

    @Test
    void shouldFallbackToOriginalRankingWhenRerankFiltersEverything() {
        doAnswer(invocation -> {
            @SuppressWarnings("unchecked")
            List<RerankCandidate> candidates = invocation.getArgument(1);
            for (RerankCandidate candidate : candidates) {
                candidate.setRerankScore(0.05);
            }
            return candidates;
        }).when(llmJudgeRerankProvider).rerank(anyString(), anyList());

        List<RerankCandidate> candidates = List.of(
                new RerankCandidate(1L, "退款规则内容", "refund-policy", 0, 0.92, 1),
                new RerankCandidate(2L, "退款通知模板", "refund-template", 1, 0.88, 2)
        );

        RerankService.RerankResult result = rerankService.rerank("退款规则", candidates, 2);

        assertThat(result.getKept()).hasSize(2);
        assertThat(result.getUsedProvider()).isEqualTo("llm-judge(empty-fallback)");
        assertThat(result.getKept().get(0).getChunkId()).isEqualTo(1L);
        assertThat(result.getKept().get(0).getFinalScore()).isEqualTo(0.92);
        assertThat(result.getKept().get(1).getChunkId()).isEqualTo(2L);
        assertThat(result.getKept().get(1).getFinalScore()).isEqualTo(0.88);
    }
}
