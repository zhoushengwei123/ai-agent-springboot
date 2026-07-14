package com.example.aiagent.springai.tool;

import com.example.aiagent.springai.chat.dto.SpringAiChatRequest;
import com.example.aiagent.springai.chat.dto.SpringAiChatResponse;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Spring AI 版工具调用接口（第 2 阶段）。
 *
 * 职责：
 *   暴露 /api/v2/agent/tools，让模型自主决定是否调工具（ToolCallingAdvisor 管理循环）。
 *
 * 路由设计（双轨并存）：
 *   - /api/chat/tools         手写版 ToolCallingChatService（固定两轮）
 *   - /api/v2/agent/tools     本类 + SpringAiToolChatService（ToolCallingAdvisor 自动循环）
 *
 * 验证场景：
 *   - "现在几点" → 模型应调 getCurrentTime 工具
 *   - "算一下 128*36+520" → 模型应调 calculate 工具
 *   - "你好" → 模型不调工具，直接回答
 */
@RestController
@RequestMapping("/api/v2/agent/tools")
@RequiredArgsConstructor
public class SpringAiToolChatController {

    private final SpringAiToolChatService springAiToolChatService;

    /**
     * 带工具的聊天接口。
     *
     * @param request 聊天请求（message 必填）
     * @return 模型最终答案（可能经过工具调用）
     */
    @PostMapping
    public SpringAiChatResponse chatWithTools(@Valid @RequestBody SpringAiChatRequest request) {
        return springAiToolChatService.chatWithTools(request.message());
    }
}
