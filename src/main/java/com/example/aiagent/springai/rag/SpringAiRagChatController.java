package com.example.aiagent.springai.rag;

import com.example.aiagent.dto.RagChatRequest;
import com.example.aiagent.dto.RagChatResponse;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Spring AI Advisor 版 RAG HTTP 入口。
 *
 * <p>路径使用 /api/v2/rag/chat，不覆盖手写版 /api/chat/rag。
 * 这符合本项目"双轨并存"策略：旧链路作为底层原理和回归基准，新链路展示框架化写法。
 */
@RestController
@RequestMapping("/api/v2/rag")
public class SpringAiRagChatController {

    private final SpringAiRagChatService ragChatService;

    public SpringAiRagChatController(SpringAiRagChatService ragChatService) {
        this.ragChatService = ragChatService;
    }

    /**
     * Advisor 版 RAG 问答接口。
     *
     * @param request question 必填，conversationId/topK 可选
     * @return 模型回答和引用来源
     */
    @PostMapping("/chat")
    public RagChatResponse chat(@Valid @RequestBody RagChatRequest request) {
        return ragChatService.chat(request);
    }
}
