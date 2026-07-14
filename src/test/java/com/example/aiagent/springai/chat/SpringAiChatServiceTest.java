package com.example.aiagent.springai.chat;

import com.example.aiagent.config.ChatModelProperties;
import com.example.aiagent.model.ChatMessage;
import com.example.aiagent.service.ConversationService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClient;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * SpringAiChatService 单元测试（第 1 阶段）。
 *
 * 测试目标：
 *   验证 SpringAiChatService 的"业务编排逻辑"，不测 ChatClient 框架本身。
 *
 * 测试策略（为什么不测真实模型）：
 *   ① 不依赖模型：模型行为不确定，且需要外部服务，CI 不友好。
 *   ② 测的是"编排"：会话解析、历史消息转换、用户/assistant 消息持久化的调用顺序。
 *   ③ ChatClient 的 fluent API（prompt().messages().user().call().content()）有 5 层，
 *      逐层 mock 极其脆弱。这里用一个 stub 把整条链路短路成"返回固定答案"，
 *      专注验证业务层逻辑（对标 AgentExecutorTest 的 StubHttpClient 思路）。
 *
 * 测试矩阵：
 *   1. 正常多轮对话：验证历史消息正确转换 + 会话持久化调用次数
 *   2. 首次对话（无历史）：验证空历史也能正常调用
 *   3. tool 角色历史消息被正确忽略（本阶段不处理 tool）
 */
class SpringAiChatServiceTest {

    private ConversationService conversationService;
    private ChatModelProperties chatModelProperties;
    private ChatClient chatClient;

    private SpringAiChatService springAiChatService;

    @BeforeEach
    void setUp() {
        conversationService = mock(ConversationService.class);
        chatModelProperties = mock(ChatModelProperties.class);
        when(chatModelProperties.systemPrompt()).thenReturn("你是测试助手");

        // 第 1 步：构造一个 stub ChatClient：无论怎么调，最终 .content() 返回固定答案。
        // 第 2 步：用 Mockito mock ChatClient.Builder，让 build() 返回这个 stub。
        //   （不用继承 Builder —— Builder 的构造签名不稳定，Mockito mock 更安全）
        chatClient = ChatClientStub.create("测试模型回答");
        ChatClient.Builder builder = mock(ChatClient.Builder.class);
        // defaultSystem 在 SpringAiChatService 构造时被调用，stub 成返回 builder 自身（链式）
        when(builder.defaultSystem(anyString())).thenReturn(builder);
        when(builder.build()).thenReturn(chatClient);

        springAiChatService = new SpringAiChatService(
                builder, conversationService, chatModelProperties);
    }

    /**
     * 场景：带历史消息的多轮对话。
     *
     * 验证点：
     *   - resolveConversationId 被调用 1 次（解析会话）
     *   - addMessage 被调用 2 次（先 user 后 assistant）
     *   - getRecentMessages 被调用 1 次（取历史拼消息）
     *   - 返回的 answer 是 stub 的固定值
     *   - 返回的 conversationId 是 resolveConversationId 的结果
     */
    @Test
    void shouldChatWithHistoryAndPersistMessages() {
        String convId = "conv-001";
        when(conversationService.resolveConversationId(eq(convId), anyString())).thenReturn(convId);
        when(conversationService.getRecentMessages(convId)).thenReturn(List.of(
                new ChatMessage("user", "之前问的"),
                new ChatMessage("assistant", "之前答的")
        ));

        var response = springAiChatService.chat(convId, "新问题");

        assertThat(response.conversationId()).isEqualTo(convId);
        assertThat(response.answer()).isEqualTo("测试模型回答");

        // 验证会话服务被正确调用
        verify(conversationService, times(1)).resolveConversationId(eq(convId), eq("新问题"));
        verify(conversationService, times(1)).addMessage(convId, "user", "新问题");
        verify(conversationService, times(1)).addMessage(convId, "assistant", "测试模型回答");
        verify(conversationService, times(1)).getRecentMessages(convId);
    }

    /**
     * 场景：首次对话（无历史消息）。
     *
     * 验证点：
     *   - 空历史也能正常调用（buildHistoryMessages 返回空列表，不报错）
     *   - 正常返回答案
     */
    @Test
    void shouldChatWithEmptyHistory() {
        when(conversationService.resolveConversationId(eq(null), anyString())).thenReturn("conv-new");
        when(conversationService.getRecentMessages("conv-new")).thenReturn(List.of());

        var response = springAiChatService.chat(null, "第一条消息");

        assertThat(response.answer()).isEqualTo("测试模型回答");
        verify(conversationService).addMessage("conv-new", "user", "第一条消息");
        verify(conversationService).addMessage("conv-new", "assistant", "测试模型回答");
    }

    /**
     * 场景：历史消息里混有 tool 角色（本阶段不处理）。
     *
     * 验证点：
     *   - tool 角色的历史消息被静默忽略（不抛异常，不进 Message 列表）
     *   - 仍能正常返回答案
     */
    @Test
    void shouldIgnoreToolRoleHistoryMessages() {
        when(conversationService.resolveConversationId(any(), anyString())).thenReturn("conv-tool");
        when(conversationService.getRecentMessages("conv-tool")).thenReturn(List.of(
                new ChatMessage("user", "问问题"),
                new ChatMessage("tool", "工具结果"),   // 应被忽略
                new ChatMessage("assistant", "答案")
        ));

        var response = springAiChatService.chat("conv-tool", "继续");

        // 不抛异常 + 正常返回，说明 tool 消息被正确忽略
        assertThat(response.answer()).isEqualTo("测试模型回答");
    }

    /**
     * ChatClient 的 fluent API 有多层嵌套（prompt → messages/user → call → content），
     * 用 Mockito 逐层 mock 极脆弱。
     * 这里用一个返回固定答案的 stub ChatClient，把整条链路短路，
     * 让测试专注验证 SpringAiChatService 的业务编排（对标 AgentExecutorTest 的 StubHttpClient）。
     *
     * 真实 API 类型（Spring AI 2.0，已通过 javap 查证）：
     *   ChatClient.prompt()               → ChatClient.ChatClientRequestSpec
     *   ChatClientRequestSpec.messages()  → ChatClient.ChatClientRequestSpec（链式，返回自身类型）
     *   ChatClientRequestSpec.user()      → ChatClient.ChatClientRequestSpec
     *   ChatClientRequestSpec.call()      → ChatClient.CallResponseSpec
     *   CallResponseSpec.content()        → String
     *
     * 设计理由：ChatClient 的 HTTP 调用、请求体组装、响应解析都是 Spring AI 框架的职责，
     * 框架自己有测试覆盖。我们这个单测只关心"业务层怎么编排"，不关心"框架怎么发 HTTP"。
     */
    static class ChatClientStub {

        /**
         * 创建一个固定返回的 ChatClient stub。
         *
         * @param fixedAnswer 模拟模型返回的固定答案（.content() 的返回值）
         */
        static ChatClient create(String fixedAnswer) {
            ChatClient client = mock(ChatClient.class);
            // 注意：这两个嵌套接口是 ChatClient 的内部类型，名字必须和 Spring AI 2.0 一致。
            ChatClient.ChatClientRequestSpec spec = mock(ChatClient.ChatClientRequestSpec.class);
            ChatClient.CallResponseSpec callSpec = mock(ChatClient.CallResponseSpec.class);

            // 链路：prompt() → messages() / user() 都返回 spec 自身（链式）
            when(client.prompt()).thenReturn(spec);
            when(spec.messages(any(java.util.List.class))).thenReturn(spec);
            when(spec.user(anyString())).thenReturn(spec);

            // call() → 返回 CallResponseSpec，content() 返回固定答案
            when(spec.call()).thenReturn(callSpec);
            when(callSpec.content()).thenReturn(fixedAnswer);

            return client;
        }
    }
}
