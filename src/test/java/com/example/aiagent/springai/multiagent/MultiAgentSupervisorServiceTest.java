package com.example.aiagent.springai.multiagent;

import com.example.aiagent.config.AgentProperties;
import com.example.aiagent.entity.AgentRunEntity;
import com.example.aiagent.mapper.AgentRunMapper;
import com.example.aiagent.service.AgentRunService;
import com.example.aiagent.service.ConversationService;
import com.example.aiagent.springai.multiagent.dto.MultiAgentSupervisorRequest;
import com.example.aiagent.springai.multiagent.dto.MultiAgentSupervisorResponse;
import com.example.aiagent.springai.multiagent.dto.MultiAgentTraceStep;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 第九阶段 Multi-Agent 最小 supervisor 模式单元测试。
 *
 * <p>这组测试不验证 LangGraph4j 框架本身，而是验证我们自己定义的工程约束有没有生效：
 * 1. supervisor 必须串起 `Planner -> Retriever -> Tool -> Reviewer` 的最小协作闭环；
 * 2. reviewer 通过时，最终答案只能由 reviewer 或 supervisor 收口；
 * 3. 达到最大协作轮数时，supervisor 必须主动刹车，而不是无限继续分派。</p>
 */
class MultiAgentSupervisorServiceTest {

    private ConversationService conversationService;
    private AgentRunService agentRunService;
    private MultiAgentToolFacade toolFacade;
    private MultiAgentLlmService llmService;
    private AgentRunMapper agentRunMapper;
    private ObjectMapper objectMapper;

    private AgentRunEntity runEntity;

    private MultiAgentSupervisorService supervisorService;

    @BeforeEach
    void setUp() throws Exception {
        conversationService = mock(ConversationService.class);
        agentRunService = mock(AgentRunService.class);
        toolFacade = mock(MultiAgentToolFacade.class);
        llmService = mock(MultiAgentLlmService.class);
        agentRunMapper = mock(AgentRunMapper.class);
        objectMapper = new ObjectMapper();

        runEntity = new AgentRunEntity();
        runEntity.setId(10L);
        runEntity.setConversationId("conv-multi-001");
        runEntity.setStatus(AgentRunService.STATUS_RUNNING);
        runEntity.setCreatedAt(LocalDateTime.now());
        runEntity.setUpdatedAt(LocalDateTime.now());

        when(conversationService.resolveConversationId(any(), anyString())).thenReturn("conv-multi-001");
        when(agentRunService.createRun("conv-multi-001")).thenReturn(runEntity);
        when(agentRunMapper.selectById(10L)).thenAnswer(invocation -> runEntity);

        when(agentRunService.getById(10L)).thenReturn(runEntity);
        doAnswer(invocation -> {
            AgentRunEntity updated = invocation.getArgument(0);
            copyRun(updated, runEntity);
            return 1;
        }).when(agentRunMapper).updateById(any(AgentRunEntity.class));

        doAnswer(invocation -> {
            runEntity.setStatus(invocation.getArgument(1));
            runEntity.setFinalAnswer(invocation.getArgument(2));
            runEntity.setErrorMessage(invocation.getArgument(3));
            return null;
        }).when(agentRunService).markFinished(any(), anyString(), any(), any());

        AgentProperties agentProperties = new AgentProperties();
        agentProperties.setMaxIterations(4);

        MultiAgentCheckpointStore checkpointStore = new MultiAgentCheckpointStore(agentRunMapper, objectMapper);
        MultiAgentCheckpointSaver checkpointSaver = new MultiAgentCheckpointSaver(checkpointStore);

        supervisorService = new MultiAgentSupervisorService(
                conversationService,
                agentRunService,
                toolFacade,
                llmService,
                checkpointSaver,
                checkpointStore,
                agentProperties,
                objectMapper
        );
    }

    @Test
    void shouldFinishWithReviewerAnswerAfterMinimalCollaboration() {
        when(llmService.decideNextAgent(any(MultiAgentSupervisorState.class)))
                .thenReturn("PLANNER", "RETRIEVER", "TOOL", "REVIEWER", "FINISH");
        when(llmService.buildPlan(any(MultiAgentSupervisorState.class)))
                .thenReturn(Map.of(
                        "objective", "判断订单是否满足退款条件并给出处理建议",
                        "tasks", List.of("查订单事实", "查退款规则", "复核后总结"),
                        "status", "PLANNED"
                ));
        when(toolFacade.queryRefundKnowledge("O1001")).thenReturn(Map.of(
                "found", true,
                "count", 2,
                "results", List.of(Map.of("content", "签收后 7 天内支持无理由退款"))
        ));
        when(toolFacade.queryOrder("O1001")).thenReturn(Map.of(
                "found", true,
                "orderNo", "O1001",
                "customerId", 1,
                "status", "DELIVERED",
                "statusText", "已签收，仍在退款窗口内"
        ));
        when(llmService.reviewAndSummarize(any(MultiAgentSupervisorState.class)))
                .thenReturn(Map.of(
                        "approved", true,
                        "reason", "订单事实和退款规则都已齐全，可以收口",
                        "finalAnswer", "订单 O1001 当前仍在退款窗口内，建议按退款流程处理。"
                ));

        MultiAgentSupervisorResponse response = supervisorService.run(
                new MultiAgentSupervisorRequest(null, "O1001", "帮我分析订单 O1001 当前是否满足退款条件，并给出处理建议。")
        );

        assertThat(response.status()).isEqualTo(AgentRunService.STATUS_DONE);
        assertThat(response.finished()).isTrue();
        assertThat(response.answer()).isEqualTo("订单 O1001 当前仍在退款窗口内，建议按退款流程处理。");
        assertThat(response.finalAgent()).isEqualTo("REVIEWER");
        assertThat(response.collaborationRounds()).isEqualTo(5);
        assertThat(response.trace()).extracting(MultiAgentTraceStep::actor)
                .contains("SUPERVISOR", "PLANNER", "RETRIEVER", "TOOL", "REVIEWER");

        verify(conversationService).addMessage("conv-multi-001", "assistant", "订单 O1001 当前仍在退款窗口内，建议按退款流程处理。");
    }

    @Test
    void shouldStopWhenMaxCollaborationRoundsReached() {
        when(llmService.decideNextAgent(any(MultiAgentSupervisorState.class)))
                .thenReturn("PLANNER", "RETRIEVER", "TOOL", "REVIEWER");
        when(llmService.buildPlan(any(MultiAgentSupervisorState.class)))
                .thenReturn(Map.of(
                        "objective", "判断订单是否满足退款条件并给出处理建议",
                        "tasks", List.of("查订单事实", "查退款规则", "复核后总结"),
                        "status", "PLANNED"
                ));
        when(toolFacade.queryRefundKnowledge("O1002")).thenReturn(Map.of(
                "found", true,
                "count", 1,
                "results", List.of(Map.of("content", "超过 7 天不支持无理由退款"))
        ));
        when(toolFacade.queryOrder("O1002")).thenReturn(Map.of(
                "found", true,
                "orderNo", "O1002",
                "customerId", 2,
                "status", "DELIVERED",
                "statusText", "已签收，超过退款窗口"
        ));
        when(llmService.reviewAndSummarize(any(MultiAgentSupervisorState.class)))
                .thenReturn(Map.of(
                        "approved", false,
                        "reason", "仍需更多上下文，这里故意不让 reviewer 收口",
                        "finalAnswer", ""
                ));

        MultiAgentSupervisorResponse response = supervisorService.run(
                new MultiAgentSupervisorRequest(null, "O1002", "帮我分析订单 O1002 当前是否满足退款条件，并给出处理建议。")
        );

        assertThat(response.status()).isEqualTo(AgentRunService.STATUS_DONE);
        assertThat(response.finished()).isTrue();
        assertThat(response.answer()).contains("最大协作轮数上限");
        assertThat(response.finalAgent()).isEqualTo("SUPERVISOR");
        assertThat(response.collaborationRounds()).isEqualTo(5);
        assertThat(response.trace().get(response.trace().size() - 1).action()).isEqualTo("stop-max-rounds");
    }

    private void copyRun(AgentRunEntity source, AgentRunEntity target) {
        target.setConversationId(source.getConversationId());
        target.setStatus(source.getStatus());
        target.setMessagesSnapshot(source.getMessagesSnapshot());
        target.setStepsSnapshot(source.getStepsSnapshot());
        target.setIterationOffset(source.getIterationOffset());
        target.setFinalAnswer(source.getFinalAnswer());
        target.setErrorMessage(source.getErrorMessage());
        target.setCreatedAt(source.getCreatedAt());
        target.setUpdatedAt(source.getUpdatedAt());
    }
}
