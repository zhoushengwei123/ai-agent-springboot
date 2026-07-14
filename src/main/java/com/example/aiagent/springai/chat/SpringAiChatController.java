package com.example.aiagent.springai.chat;

import com.example.aiagent.springai.chat.dto.SpringAiChatRequest;
import com.example.aiagent.springai.chat.dto.SpringAiChatResponse;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Spring AI 版聊天接口控制器（第 1 阶段）。
 *
 * 职责（和所有 Controller 一样）：
 *   接收 HTTP 请求 → 转交 Service → 返回结果。不写业务逻辑。
 *
 * 路由设计（双轨并存的核心体现）：
 *   - /api/chat     → 手写版 ChatController + ChatService（RestClient 直调）
 *   - /api/v2/chat  → 本类 + SpringAiChatService（ChatClient 框架）
 *   两个接口并存，前端可自由切换，便于对比两套实现的差异。
 *
 * 为什么不直接覆盖 /api/chat：
 *   - 双轨并存策略要求手写版永不删（对照基准）
 *   - 覆盖会丢失对比能力，面试时讲不清"迁移前后差异"
 *   - 新接口用 /v2 前缀，是业界迁移的常见做法
 *
 * 协作：
 *   - SpringAiChatService：实际的 ChatClient 调用逻辑
 *   - @Valid：触发 SpringAiChatRequest 的 @NotBlank 校验
 */
@RestController
@RequestMapping("/api/v2/chat")
@RequiredArgsConstructor
public class SpringAiChatController {

    private final SpringAiChatService springAiChatService;

    /**
     * Spring AI 版普通聊天接口。
     *
     * 与 /api/chat 的请求/响应结构完全一致（conversationId + message），
     * 这样前端切换成本最低。
     *
     * @param request 聊天请求体（conversationId 可空，message 必填）
     * @return 会话 ID 和模型回答
     */
    @PostMapping
    public SpringAiChatResponse chat(@Valid @RequestBody SpringAiChatRequest request) {
        return springAiChatService.chat(request.conversationId(), request.message());
    }
}
