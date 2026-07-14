package com.example.aiagent.springai.workflow;

import com.example.aiagent.config.AgentProperties;
import com.example.aiagent.entity.AgentRunEntity;
import com.example.aiagent.entity.PendingActionEntity;
import com.example.aiagent.mapper.AgentRunMapper;
import com.example.aiagent.service.AgentRunService;
import com.example.aiagent.service.ConversationService;
import com.example.aiagent.service.PendingActionService;
import com.example.aiagent.springai.workflow.dto.OrderRefundWorkflowRequest;
import com.example.aiagent.springai.workflow.dto.OrderRefundWorkflowResponse;
import com.example.aiagent.springai.workflow.dto.WorkflowStepTrace;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 第七阶段 Workflow Orchestrator 单元测试。
 *
 * <p>测试重点不是 LangGraph4j 框架本身，而是我们这层“工程编排”有没有按主纲要求工作：</p>
 * <ul>
 *   <li>可退款时，必须在 send_notification 前阻断，而不是直接执行动作</li>
 *   <li>确认后，必须从 checkpoint 恢复，而不是从头重跑整条链路</li>
 *   <li>不满足退款条件时，应该直接收尾，并把后续节点标成 SKIPPED</li>
 * </ul>
 */
class OrderRefundWorkflowServiceTest {

    private ConversationService conversationService;
    private AgentRunService agentRunService;
    private PendingActionService pendingActionService;
    private OrderRefundWorkflowToolFacade toolFacade;
    private OrderRefundWorkflowLlmService llmService;
    private AgentRunMapper agentRunMapper;
    private ObjectMapper objectMapper;

    private AgentRunEntity runEntity;
    private PendingActionEntity pendingActionEntity;

    private OrderRefundWorkflowService workflowService;

    @BeforeEach
    void setUp() throws Exception {
        conversationService = mock(ConversationService.class);
        agentRunService = mock(AgentRunService.class);
        pendingActionService = mock(PendingActionService.class);
        toolFacade = mock(OrderRefundWorkflowToolFacade.class);
        llmService = mock(OrderRefundWorkflowLlmService.class);
        agentRunMapper = mock(AgentRunMapper.class);
        objectMapper = new ObjectMapper();

        runEntity = new AgentRunEntity();
        runEntity.setId(1L);
        runEntity.setConversationId("conv-001");
        runEntity.setStatus(AgentRunService.STATUS_RUNNING);
        runEntity.setCreatedAt(LocalDateTime.now());
        runEntity.setUpdatedAt(LocalDateTime.now());

        pendingActionEntity = new PendingActionEntity();
        pendingActionEntity.setId(99L);
        pendingActionEntity.setAgentRunId(1L);
        pendingActionEntity.setConversationId("conv-001");
        pendingActionEntity.setStatus("PENDING");
        pendingActionEntity.setConfirmMessage("请确认发送退款通知");

        when(conversationService.resolveConversationId(any(), anyString())).thenReturn("conv-001");
        when(agentRunService.createRun("conv-001")).thenReturn(runEntity);
        when(agentRunService.getById(1L)).thenAnswer(invocation -> runEntity);
        when(agentRunMapper.selectById(1L)).thenAnswer(invocation -> runEntity);
        when(agentRunMapper.updateById(any(AgentRunEntity.class))).thenAnswer(invocation -> {
            AgentRunEntity updated = invocation.getArgument(0);
            copyRun(updated, runEntity);
            return 1;
        });

        doAnswer(invocation -> {
            runEntity.setStatus(AgentRunService.STATUS_BLOCKED);
            return null;
        }).when(agentRunService).markBlockedOnConfirm(1L);

        doAnswer(invocation -> {
            runEntity.setStatus(AgentRunService.STATUS_RUNNING);
            return null;
        }).when(agentRunService).markRunning(1L);

        doAnswer(invocation -> {
            runEntity.setStatus(invocation.getArgument(1));
            runEntity.setFinalAnswer(invocation.getArgument(2));
            runEntity.setErrorMessage(invocation.getArgument(3));
            return null;
        }).when(agentRunService).markFinished(eq(1L), anyString(), any(), any());

        when(pendingActionService.createPendingForRun(
                eq("conv-001"),
                eq(1L),
                anyString(),
                eq("sendNotification"),
                anyString(),
                anyString()
        )).thenReturn(pendingActionEntity);
        when(pendingActionService.getLatestPendingByRunId(1L)).thenReturn(pendingActionEntity);

        AgentProperties agentProperties = new AgentProperties();
        agentProperties.setMaxIterations(6);

        OrderRefundWorkflowCheckpointStore checkpointStore =
                new OrderRefundWorkflowCheckpointStore(agentRunMapper, objectMapper);
        OrderRefundWorkflowCheckpointSaver checkpointSaver =
                new OrderRefundWorkflowCheckpointSaver(checkpointStore);

        workflowService = new OrderRefundWorkflowService(
                conversationService,
                agentRunService,
                pendingActionService,
                toolFacade,
                llmService,
                checkpointSaver,
                checkpointStore,
                agentProperties,
                objectMapper
        );
    }

    @Test
    void shouldBlockBeforeSendNotificationWhenRefundEligible() {
        stubEligibleHappyPath();

        OrderRefundWorkflowResponse response = workflowService.start(
                new OrderRefundWorkflowRequest(null, "O1001", "帮我看一下订单 O1001 是否能退款，如果能就通知客户。")
        );

        assertThat(response.status()).isEqualTo(AgentRunService.STATUS_BLOCKED);
        assertThat(response.finished()).isFalse();
        assertThat(response.requiresConfirmation()).isTrue();
        assertThat(response.pendingActionId()).isEqualTo(99L);
        assertThat(response.answer()).isEqualTo("请确认发送退款通知");
        assertThat(findStep(response.steps(), OrderRefundWorkflowService.STEP_SEND_NOTIFICATION).status())
                .isEqualTo("BLOCKED");

        verify(conversationService).addMessage("conv-001", "user", "帮我看一下订单 O1001 是否能退款，如果能就通知客户。");
        verify(conversationService).addMessage("conv-001", "assistant", "请确认发送退款通知");
        verify(agentRunService).markBlockedOnConfirm(1L);
    }

    @Test
    void shouldResumeFromCheckpointAfterApproval() {
        stubEligibleHappyPath();
        when(llmService.summarizeResult(any(OrderRefundWorkflowState.class)))
                .thenReturn("订单 O1001 符合退款条件，已完成客户通知。");

        workflowService.start(new OrderRefundWorkflowRequest(null, "O1001", "帮我看一下订单 O1001 是否能退款，如果能就通知客户。"));

        workflowService.resumeAfterApproval(
                1L,
                "workflow-send-notification-1",
                "sendNotification",
                "{\"sent\":true,\"notificationId\":\"mock_notify_001\"}"
        );

        OrderRefundWorkflowResponse response = workflowService.buildResponseFromRun(1L);

        assertThat(response.status()).isEqualTo(AgentRunService.STATUS_DONE);
        assertThat(response.finished()).isTrue();
        assertThat(response.requiresConfirmation()).isFalse();
        assertThat(response.answer()).isEqualTo("订单 O1001 符合退款条件，已完成客户通知。");
        assertThat(findStep(response.steps(), OrderRefundWorkflowService.STEP_SEND_NOTIFICATION).status())
                .isEqualTo("COMPLETED");
        assertThat(findStep(response.steps(), OrderRefundWorkflowService.STEP_SUMMARIZE).status())
                .isEqualTo("COMPLETED");

        verify(agentRunService).markRunning(1L);
        verify(conversationService).addMessage("conv-001", "assistant", "订单 O1001 符合退款条件，已完成客户通知。");
    }

    @Test
    void shouldFinishImmediatelyWhenRefundNotEligible() {
        when(toolFacade.queryOrder("O1002")).thenReturn(Map.of(
                "found", true,
                "orderNo", "O1002",
                "customerId", 2,
                "status", "DELIVERED",
                "statusText", "已签收，超过 7 天无理由退款窗口"
        ));
        when(toolFacade.queryRefundPolicyKnowledge()).thenReturn(Map.of(
                "found", true,
                "results", List.of(Map.of("content", "超过 7 天不支持无理由退款"))
        ));
        when(llmService.decideEligibility(anyString(), any(), any()))
                .thenReturn(new OrderRefundDecision(false, "订单已超过 7 天无理由退款窗口", List.of("签收时间超出规则窗口")));
        when(llmService.summarizeResult(any(OrderRefundWorkflowState.class)))
                .thenReturn("订单 O1002 当前不满足退款条件，原因是已超过 7 天无理由退款窗口。");

        OrderRefundWorkflowResponse response = workflowService.start(
                new OrderRefundWorkflowRequest(null, "O1002", "帮我看一下订单 O1002 是否能退款，如果能就通知客户。")
        );

        assertThat(response.status()).isEqualTo(AgentRunService.STATUS_DONE);
        assertThat(response.finished()).isTrue();
        assertThat(response.requiresConfirmation()).isFalse();
        assertThat(response.pendingActionId()).isNull();
        assertThat(response.answer()).isEqualTo("订单 O1002 当前不满足退款条件，原因是已超过 7 天无理由退款窗口。");
        assertThat(findStep(response.steps(), OrderRefundWorkflowService.STEP_QUERY_CUSTOMER).status())
                .isEqualTo("SKIPPED");
        assertThat(findStep(response.steps(), OrderRefundWorkflowService.STEP_SEND_NOTIFICATION).status())
                .isEqualTo("SKIPPED");

        verify(pendingActionService, never()).createPendingForRun(anyString(), anyLong(), anyString(), anyString(), anyString(), anyString());
    }

    private void stubEligibleHappyPath() {
        when(toolFacade.queryOrder("O1001")).thenReturn(Map.of(
                "found", true,
                "orderNo", "O1001",
                "customerId", 1,
                "status", "DELIVERED",
                "statusText", "已签收，仍在 7 天无理由退款窗口内"
        ));
        when(toolFacade.queryRefundPolicyKnowledge()).thenReturn(Map.of(
                "found", true,
                "results", List.of(Map.of("content", "签收后 7 天内可申请无理由退款"))
        ));
        when(llmService.decideEligibility(anyString(), any(), any()))
                .thenReturn(new OrderRefundDecision(true, "订单仍在退款窗口内，满足退款条件", List.of("签收时间在 7 天内")));
        when(toolFacade.queryUser(1L)).thenReturn(Map.of(
                "found", true,
                "id", 1,
                "name", "张三",
                "maskedPhone", "138****5678"
        ));
        when(toolFacade.queryNotificationTemplateKnowledge()).thenReturn(Map.of(
                "found", true,
                "results", List.of(Map.of("content", "模板编码 ORDER_REFUND_APPROVED"))
        ));
        when(llmService.buildNotificationPlan(anyString(), any(), any(), any(), any()))
                .thenReturn(new OrderRefundNotificationPlan(
                        "user:1",
                        "IN_APP",
                        "ORDER_REFUND_APPROVED",
                        "您的订单 O1001 已确认符合退款条件，客服会尽快联系您处理。"
                ));
    }

    private WorkflowStepTrace findStep(List<WorkflowStepTrace> steps, String stepCode) {
        return steps.stream()
                .filter(step -> step.stepCode().equals(stepCode))
                .findFirst()
                .orElseThrow();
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
