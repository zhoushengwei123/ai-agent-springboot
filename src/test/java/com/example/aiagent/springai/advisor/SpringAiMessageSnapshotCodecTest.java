package com.example.aiagent.springai.advisor;

import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.messages.UserMessage;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * SpringAiMessageSnapshotCodec 单元测试。
 *
 * <p>第六阶段恢复链路最依赖的，不是“某个业务工具有没有执行”，
 * 而是“assistant tool_calls + tool response 这两段协议结构有没有被完整保存并恢复”。
 * 如果快照协议错了，confirm 后就只能重跑，不可能做到真正恢复。
 *
 * 所以这个测试专门覆盖最关键的一条 round-trip：
 * Message 列表 -> Map 快照 -> Message 列表
 * 并验证 tool_calls / tool response 没有在中间丢失。</p>
 */
class SpringAiMessageSnapshotCodecTest {

    private final SpringAiMessageSnapshotCodec codec = new SpringAiMessageSnapshotCodec();

    @Test
    void shouldRoundTripAssistantToolCallsAndToolResponses() {
        AssistantMessage assistantToolCall = AssistantMessage.builder()
                .content("我需要先发通知。")
                .toolCalls(List.of(new AssistantMessage.ToolCall(
                        "call_notify_1",
                        "function",
                        "sendNotification",
                        "{\"recipient\":\"user:1\",\"channel\":\"IN_APP\",\"templateCode\":\"GENERAL_NOTICE\",\"message\":\"测试通知\"}"
                )))
                .build();

        ToolResponseMessage toolResponseMessage = ToolResponseMessage.builder()
                .responses(List.of(new ToolResponseMessage.ToolResponse(
                        "call_notify_1",
                        "sendNotification",
                        "{\"sent\":true,\"notificationId\":\"mock_notify_1\"}"
                )))
                .build();

        List<Message> originalMessages = List.of(
                new SystemMessage("你是测试 Agent"),
                new UserMessage("帮我发通知"),
                assistantToolCall,
                toolResponseMessage
        );

        List<Map<String, Object>> snapshot = codec.toSnapshot(originalMessages);
        List<Message> restoredMessages = codec.fromSnapshot(snapshot);

        assertThat(restoredMessages).hasSize(4);
        assertThat(restoredMessages.get(0)).isInstanceOf(SystemMessage.class);
        assertThat(restoredMessages.get(1)).isInstanceOf(UserMessage.class);
        assertThat(restoredMessages.get(2)).isInstanceOf(AssistantMessage.class);
        assertThat(restoredMessages.get(3)).isInstanceOf(ToolResponseMessage.class);

        AssistantMessage restoredAssistant = (AssistantMessage) restoredMessages.get(2);
        assertThat(restoredAssistant.getText()).isEqualTo("我需要先发通知。");
        assertThat(restoredAssistant.getToolCalls()).hasSize(1);
        assertThat(restoredAssistant.getToolCalls().get(0).id()).isEqualTo("call_notify_1");
        assertThat(restoredAssistant.getToolCalls().get(0).name()).isEqualTo("sendNotification");
        assertThat(restoredAssistant.getToolCalls().get(0).arguments()).contains("\"recipient\":\"user:1\"");

        ToolResponseMessage restoredToolResponse = (ToolResponseMessage) restoredMessages.get(3);
        assertThat(restoredToolResponse.getResponses()).hasSize(1);
        assertThat(restoredToolResponse.getResponses().get(0).id()).isEqualTo("call_notify_1");
        assertThat(restoredToolResponse.getResponses().get(0).name()).isEqualTo("sendNotification");
        assertThat(restoredToolResponse.getResponses().get(0).responseData()).contains("\"sent\":true");
    }
}
