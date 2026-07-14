package com.example.aiagent.springai.advisor;

import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Spring AI Message 快照编解码器。
 *
 * <p>第 5 阶段的 SpringAiAgentService 为了先跑通 v2 Agent，只把 Message 快照“降级”
 * 成了 {messageType, text} 这种最小结构，够做调试，但不够做恢复。
 *
 * 第 6 阶段要支持“确认后从快照恢复”，这时必须把两类协议细节完整保留下来：
 * 1. AssistantMessage 里的 toolCalls；
 * 2. ToolResponseMessage 里的 tool response。
 *
 * 原因很关键：
 * OpenAI / Spring AI 的工具调用协议要求：
 * assistant(tool_calls) 之后，必须紧跟对应的 tool response。
 * 如果快照里把这两个结构丢了，恢复时模型就失去“上一次到底调了什么工具、结果是什么”
 * 的上下文，只能从头重跑，这正是第六阶段要避免的。</p>
 *
 * <p>设计取舍：
 * 这里没有直接序列化整个 Message 实现类对象，而是手写一份稳定的 Map 协议。
 * 这样做的原因：
 * - 不依赖 Spring AI 内部序列化细节；
 * - 快照 JSON 可读，方便学习和 debug；
 * - 后续如果框架内部字段变动，我们只需要维护这一个编解码器。</p>
 */
@Component
public class SpringAiMessageSnapshotCodec {

    /**
     * Spring AI Message -> 可 JSON 落库的 Map 快照。
     *
     * @param messages 运行时 Message 列表
     * @return 可交给 AgentRunService.saveSnapshot(...) 的结构化快照
     */
    public List<Map<String, Object>> toSnapshot(List<Message> messages) {
        List<Map<String, Object>> snapshot = new ArrayList<>();
        for (Message message : messages) {
            snapshot.add(encodeMessage(message));
        }
        return snapshot;
    }

    /**
     * Map 快照 -> Spring AI Message 列表。
     *
     * @param snapshot 从 agent_run.messages_snapshot 反序列化出来的结构
     * @return 可直接喂给 ChatClient.prompt().messages(...) 的 Message 列表
     */
    public List<Message> fromSnapshot(List<Map<String, Object>> snapshot) {
        List<Message> messages = new ArrayList<>();
        for (Map<String, Object> item : snapshot) {
            messages.add(decodeMessage(item));
        }
        return messages;
    }

    private Map<String, Object> encodeMessage(Message message) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("messageType", message.getMessageType().name());
        item.put("text", message.getText());

        if (message instanceof AssistantMessage assistantMessage && assistantMessage.hasToolCalls()) {
            List<Map<String, Object>> toolCalls = new ArrayList<>();
            for (AssistantMessage.ToolCall toolCall : assistantMessage.getToolCalls()) {
                Map<String, Object> toolCallItem = new LinkedHashMap<>();
                toolCallItem.put("id", toolCall.id());
                toolCallItem.put("type", toolCall.type());
                toolCallItem.put("name", toolCall.name());
                toolCallItem.put("arguments", toolCall.arguments());
                toolCalls.add(toolCallItem);
            }
            item.put("toolCalls", toolCalls);
        }

        if (message instanceof ToolResponseMessage toolResponseMessage) {
            List<Map<String, Object>> responses = new ArrayList<>();
            for (ToolResponseMessage.ToolResponse response : toolResponseMessage.getResponses()) {
                Map<String, Object> responseItem = new LinkedHashMap<>();
                responseItem.put("id", response.id());
                responseItem.put("name", response.name());
                responseItem.put("responseData", response.responseData());
                responses.add(responseItem);
            }
            item.put("responses", responses);
        }

        return item;
    }

    @SuppressWarnings("unchecked")
    private Message decodeMessage(Map<String, Object> item) {
        String messageType = readString(item.get("messageType"));
        String text = readString(item.get("text"));

        return switch (messageType) {
            case "SYSTEM" -> new SystemMessage(text);
            case "USER" -> new UserMessage(text);
            case "ASSISTANT" -> {
                List<Map<String, Object>> toolCalls =
                        item.get("toolCalls") instanceof List<?> list
                                ? (List<Map<String, Object>>) list
                                : List.of();
                if (toolCalls.isEmpty()) {
                    yield new AssistantMessage(text);
                }

                List<AssistantMessage.ToolCall> restoredToolCalls = new ArrayList<>();
                for (Map<String, Object> toolCall : toolCalls) {
                    restoredToolCalls.add(new AssistantMessage.ToolCall(
                            readString(toolCall.get("id")),
                            readString(toolCall.getOrDefault("type", "function")),
                            readString(toolCall.get("name")),
                            readString(toolCall.getOrDefault("arguments", "{}"))
                    ));
                }
                yield AssistantMessage.builder()
                        .content(text)
                        .toolCalls(restoredToolCalls)
                        .build();
            }
            case "TOOL" -> {
                List<Map<String, Object>> responses =
                        item.get("responses") instanceof List<?> list
                                ? (List<Map<String, Object>>) list
                                : List.of();
                List<ToolResponseMessage.ToolResponse> restoredResponses = new ArrayList<>();
                for (Map<String, Object> response : responses) {
                    restoredResponses.add(new ToolResponseMessage.ToolResponse(
                            readString(response.get("id")),
                            readString(response.get("name")),
                            readString(response.get("responseData"))
                    ));
                }
                yield ToolResponseMessage.builder().responses(restoredResponses).build();
            }
            default -> throw new IllegalStateException("不支持恢复的 Spring AI messageType：" + messageType);
        };
    }

    private String readString(Object value) {
        if (value == null) {
            return "";
        }
        String text = String.valueOf(value);
        return StringUtils.hasText(text) ? text : "";
    }
}
