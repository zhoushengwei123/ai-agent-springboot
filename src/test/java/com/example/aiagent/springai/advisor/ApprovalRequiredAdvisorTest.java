package com.example.aiagent.springai.advisor;

import com.example.aiagent.agent.tool.ToolGateway;
import com.example.aiagent.agent.tool.ToolRiskLevel;
import com.example.aiagent.entity.PendingActionEntity;
import com.example.aiagent.service.PendingActionService;
import com.example.aiagent.tool.AiTool;
import com.example.aiagent.tool.ToolRegistry;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClientRequest;
import org.springframework.ai.chat.client.ChatClientResponse;
import org.springframework.ai.chat.client.advisor.api.CallAdvisor;
import org.springframework.ai.chat.client.advisor.api.CallAdvisorChain;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallingChatOptions;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * ApprovalRequiredAdvisor 单元测试。
 *
 * <p>测试目标只聚焦第六阶段最关键的阻断点：
 * 当模型返回动作型工具 `sendNotification` 时，Advisor 是否会：
 * 1. 在工具真正执行前创建 pending_action；
 * 2. 抛出携带完整中断上下文的异常；
 * 3. 快照里包含 assistant tool_calls（保证后续可恢复）。</p>
 */
class ApprovalRequiredAdvisorTest {

    private PendingActionService pendingActionService;
    private ToolGateway toolGateway;
    private ToolRegistry toolRegistry;
    private ApprovalRequiredAdvisor advisor;

    @BeforeEach
    void setUp() {
        pendingActionService = mock(PendingActionService.class);
        toolGateway = mock(ToolGateway.class);
        toolRegistry = mock(ToolRegistry.class);
        advisor = new ApprovalRequiredAdvisor(
                pendingActionService,
                toolGateway,
                toolRegistry,
                new ObjectMapper()
        );
    }

    @Test
    void shouldBlockActionToolBeforeExecutionAndCreatePendingAction() {
        when(toolGateway.riskLevelOf("sendNotification")).thenReturn(ToolRiskLevel.ACTION);

        AiTool tool = mock(AiTool.class);
        when(tool.buildConfirmMessage(any())).thenReturn("确认发送这条通知吗？");
        when(toolRegistry.getTool("sendNotification")).thenReturn(tool);

        PendingActionEntity pendingAction = new PendingActionEntity();
        pendingAction.setId(88L);
        when(pendingActionService.createPendingForRun(
                eq("conv-100"),
                eq(200L),
                eq("call_notify_1"),
                eq("sendNotification"),
                any(),
                eq("确认发送这条通知吗？")
        )).thenReturn(pendingAction);

        ChatClientRequest request = ChatClientRequest.builder()
                .prompt(new Prompt(
                        List.of(
                                new SystemMessage("你是测试 Agent"),
                                new UserMessage("帮我发通知")
                        ),
                        ToolCallingChatOptions.builder().toolCallbacks(List.of()).build()
                ))
                .context(java.util.Map.of(
                        ApprovalRequiredAdvisorContext.CONVERSATION_ID, "conv-100",
                        ApprovalRequiredAdvisorContext.AGENT_RUN_ID, 200L
                ))
                .build();

        AssistantMessage assistantMessage = AssistantMessage.builder()
                .content("我已经拿到通知内容，下一步要调用发送通知工具。")
                .toolCalls(List.of(new AssistantMessage.ToolCall(
                        "call_notify_1",
                        "function",
                        "sendNotification",
                        "{\"recipient\":\"user:1\",\"channel\":\"IN_APP\",\"templateCode\":\"GENERAL_NOTICE\",\"message\":\"测试通知\"}"
                )))
                .build();

        CapturingChain chain = new CapturingChain(assistantMessage);

        assertThatThrownBy(() -> advisor.adviseCall(request, chain))
                .isInstanceOf(ApprovalRequiredInterruptionException.class)
                .satisfies(ex -> {
                    ApprovalRequiredInterruptionException interruptionException =
                            (ApprovalRequiredInterruptionException) ex;
                    assertThat(interruptionException.interruption().pendingActionId()).isEqualTo(88L);
                    assertThat(interruptionException.interruption().confirmMessage()).isEqualTo("确认发送这条通知吗？");
                    assertThat(interruptionException.interruption().messagesSnapshot()).hasSize(3);
                    Message lastMessage = interruptionException.interruption().messagesSnapshot().get(2);
                    assertThat(lastMessage).isInstanceOf(AssistantMessage.class);
                    AssistantMessage snapshotAssistant = (AssistantMessage) lastMessage;
                    assertThat(snapshotAssistant.getToolCalls()).hasSize(1);
                    assertThat(snapshotAssistant.getToolCalls().get(0).name()).isEqualTo("sendNotification");
                });
    }

    private static class CapturingChain implements CallAdvisorChain {

        private final AssistantMessage assistantMessage;

        private CapturingChain(AssistantMessage assistantMessage) {
            this.assistantMessage = assistantMessage;
        }

        @Override
        public ChatClientResponse nextCall(ChatClientRequest request) {
            return new ChatClientResponse(
                    new ChatResponse(List.of(new Generation(assistantMessage))),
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
