package com.example.aiagent.springai.memory;

import com.example.aiagent.springai.chat.dto.SpringAiChatRequest;
import com.example.aiagent.springai.chat.dto.SpringAiChatResponse;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Spring AI 版带记忆聊天接口（第 3 阶段）。
 *
 * 职责：
 *   暴露 /api/v2/chat/memory，用 ChatMemory Advisor 实现多轮对话记忆。
 *
 * 路由设计（三轨对照）：
 *   - /api/chat           手写版（ConversationService + RestClient）
 *   - /api/v2/chat        Spring AI 版无记忆（第 1 阶段，手动拼历史）
 *   - /api/v2/chat/memory Spring AI 版 ChatMemory Advisor（本阶段，自动记忆）
 *
 * 三者共享 chat_message 表，记忆互通。
 */
@RestController
@RequestMapping("/api/v2/chat/memory")
@RequiredArgsConstructor
public class SpringAiMemoryChatController {

    private final SpringAiMemoryChatService springAiMemoryChatService;

    /**
     * 带记忆的多轮聊天接口。
     *
     * @param request 聊天请求（conversationId 可空首次自动创建，message 必填）
     * @return 会话 ID 和模型回答
     */
    @PostMapping
    public SpringAiChatResponse chat(@Valid @RequestBody SpringAiChatRequest request) {
        return springAiMemoryChatService.chat(request.conversationId(), request.message());
    }
}
