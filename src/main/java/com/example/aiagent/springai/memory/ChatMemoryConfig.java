package com.example.aiagent.springai.memory;

import org.springframework.ai.chat.memory.ChatMemory;
import org.springframework.ai.chat.memory.ChatMemoryRepository;
import org.springframework.ai.chat.memory.MessageWindowChatMemory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * ChatMemory 配置（第 3 阶段：组装 MessageWindowChatMemory）。
 *
 * 职责：
 *   把自定义 Repository（复用 chat_message 表）和 MessageWindowChatMemory 组装起来。
 *
 * MessageWindowChatMemory 的核心能力（本阶段要验证的）：
 *   精确保证 assistant(tool_calls) + tool 结果的配对。
 *   当消息数超过 maxMessages 时，它会连同成对的 assistant+tool 一起丢弃，
 *   绝不会只丢一半导致 OpenAI 协议报 400。
 *
 *   对比手写版 compressMessages 的近似策略（保留前2条+后K*2条）：
 *   - compressMessages 用固定"2条/轮"估算，多 tool_calls 时会裁错配对
 *   - MessageWindowChatMemory 按消息类型精确配对，覆盖 100% 场景
 */
@Configuration
public class ChatMemoryConfig {

    /**
     * 上下文窗口大小（maxMessages）。
     *
     * 为什么是 20：
     *   - 和手写版 ConversationService.MAX_HISTORY_MESSAGES(20) 一致，便于对比
     *   - 20 条约 10 轮对话，够大多数场景，又不会 token 爆炸
     *   - 超过 20 条时，MessageWindowChatMemory 从最早的消息开始丢（保持配对）
     */
    private static final int MAX_MESSAGES = 20;

    /**
     * 创建 MessageWindowChatMemory Bean。
     *
     * @param chatMemoryRepository 自定义 Repository（复用 chat_message 表）
     * @return 配置好窗口大小的 ChatMemory
     */
    @Bean
    public ChatMemory chatMemory(ChatMemoryRepository chatMemoryRepository) {
        return MessageWindowChatMemory.builder()
                .chatMemoryRepository(chatMemoryRepository)
                .maxMessages(MAX_MESSAGES)
                .build();
    }
}
