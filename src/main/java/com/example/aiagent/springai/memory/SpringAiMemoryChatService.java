package com.example.aiagent.springai.memory;

import com.example.aiagent.config.ChatModelProperties;
import com.example.aiagent.springai.chat.dto.SpringAiChatResponse;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.advisor.MessageChatMemoryAdvisor;
import org.springframework.ai.chat.memory.ChatMemory;
import org.springframework.stereotype.Service;

/**
 * Spring AI 版带记忆的聊天服务（第 3 阶段核心：ChatMemory Advisor）。
 *
 * 职责：
 *   用 ChatClient + MessageChatMemoryAdvisor 实现多轮对话记忆。
 *   记忆通过自定义 Repository 落在现有 chat_message 表（双轨互通）。
 *
 * 和手写版会话管理的对照（双轨并存）：
 *   ┌──────────────────────────────────────────────────────────────┐
 *   │ 手写版 ConversationService          Spring AI 版本类          │
 *   │   手动 addMessage / getRecentMessages  ChatMemory.add/get      │
 *   │   手动拼 messages 发给模型            MessageChatMemoryAdvisor  │
 *   │   手动 compressMessages（近似裁剪）   MessageWindowChatMemory   │
 *   │                                       （精确配对裁剪）          │
 *   └──────────────────────────────────────────────────────────────┘
 *   两者底层都落在 chat_message 表，按 conversationId 隔离，记忆互通。
 *
 * MessageChatMemoryAdvisor 的工作原理（第 3 阶段核心认知）：
 *   1. 请求前（before）：从 ChatMemory 加载历史，注入到请求的 messages
 *   2. 响应后（after）：把本轮的 user + assistant 消息存回 ChatMemory
 *   3. MessageWindowChatMemory 自动保证窗口大小 + 精确配对
 *
 *   对比手写版 SpringAiChatService（第 1 阶段，手动拼历史）：
 *   - 第 1 阶段：buildHistoryMessages() 手动取历史 + 手动拼进 .messages()
 *   - 第 3 阶段：MessageChatMemoryAdvisor 自动加载/保存，代码更干净
 *
 * conversationId 隔离（关键）：
 *   通过 .param(ChatMemory.CONVERSATION_ID, convId) 传入。
 *   Advisor 用它从 ChatMemory 取对应会话的历史，不同会话互不干扰。
 */
@Service
public class SpringAiMemoryChatService {

    /**
     * 带 Memory Advisor 的 ChatClient。
     * 构造时把 MessageChatMemoryAdvisor 注册进默认 Advisor 链。
     */
    private final ChatClient chatClient;

    private final com.example.aiagent.service.ConversationService conversationService;

    public SpringAiMemoryChatService(ChatClient.Builder chatClientBuilder,
                                     ChatModelProperties chatModelProperties,
                                     ChatMemory chatMemory,
                                     com.example.aiagent.service.ConversationService conversationService) {
        this.conversationService = conversationService;

        // 第 1 步：构造 MessageChatMemoryAdvisor，绑定 ChatMemory。
        // ChatMemory 内部是 MessageWindowChatMemory（精确配对 + 窗口裁剪）。
        MessageChatMemoryAdvisor memoryAdvisor = MessageChatMemoryAdvisor.builder(chatMemory).build();

        // 第 2 步：把 Memory Advisor 注册进 ChatClient 默认链。
        // 之后每次调用都自动：请求前加载历史，响应后保存本轮。
        // 复用手写版 system prompt，保证双轨人设一致。
        this.chatClient = chatClientBuilder
                .defaultSystem(chatModelProperties.systemPrompt())
                .defaultAdvisors(memoryAdvisor)
                .build();
    }

    /**
     * 带记忆的多轮聊天。
     *
     * 对比第 1 阶段 SpringAiChatService.chat（手动拼历史）：
     *   第 1 阶段：buildHistoryMessages() 手动取 + .messages(history) 手动拼
     *   第 3 阶段：只传 conversationId + .user(msg)，Advisor 自动管理历史
     *
     * 第 1 步：解析/创建会话（复用 ConversationService，保证 chat_session 表一致）。
     * 第 2 步：存用户消息（和手写版一致，双轨共享）。
     * 第 3 步：ChatClient 调用，传 conversationId 给 Memory Advisor。
     * 第 4 步：存 assistant 回复。
     *
     * @param conversationId 会话 ID（可空，首次自动创建）
     * @param userMessage    用户问题
     * @return 会话 ID 和模型回答
     */
    public SpringAiChatResponse chat(String conversationId, String userMessage) {
        // 第 1 步：解析/创建会话（复用 ConversationService，保证 chat_session 表记录存在）。
        // 关键：只创建会话本身，消息存储交给 MessageChatMemoryAdvisor（避免重复存储）。
        String resolvedConversationId = conversationService.resolveConversationId(conversationId, userMessage);

        // 第 2 步：ChatClient 调用。
        //
        // 关键：.param(ChatMemory.CONVERSATION_ID, convId) 把会话 ID 传给 Memory Advisor。
        // Advisor 工作流（自动完成，不用手写）：
        //   - before：从 ChatMemory 加载该会话历史，注入请求 messages
        //   - 调模型
        //   - after：把本轮 user + assistant 消息存回 ChatMemory（→ Repository → chat_message 表）
        //
        // 对比第 1 阶段 SpringAiChatService（手动拼历史 + 手动存消息）：
        //   第 1 阶段：buildHistoryMessages() 手动取 + addMessage 手动存
        //   第 3 阶段：Advisor 自动取 + 自动存，service 只管"传个 ID"
        //
        // 注意：消息持久化完全由 Advisor + Repository 负责，这里不再手动 addMessage，
        //       否则会和 Advisor 的存储重复（同一条消息存两遍）。
        String answer = chatClient.prompt()
                .user(userMessage)
                .advisors(advisorSpec -> advisorSpec.param(
                        ChatMemory.CONVERSATION_ID, resolvedConversationId))
                .call()
                .content();

        return new SpringAiChatResponse(resolvedConversationId, answer);
    }
}
