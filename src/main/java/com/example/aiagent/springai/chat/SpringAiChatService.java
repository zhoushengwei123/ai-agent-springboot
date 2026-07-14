package com.example.aiagent.springai.chat;

import com.example.aiagent.config.ChatModelProperties;
import com.example.aiagent.model.ChatMessage;
import com.example.aiagent.service.ConversationService;
import com.example.aiagent.springai.chat.dto.SpringAiChatResponse;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;

/**
 * Spring AI 版聊天服务（第 1 阶段核心）。
 *
 * 职责：
 *   用 Spring AI 2.0 的 {@link ChatClient} 重写"普通聊天"能力，
 *   对接现有的 {@link ConversationService} 做会话持久化，实现多轮对话。
 *
 * 和手写版 {@link com.example.aiagent.service.ChatService} 的关系（双轨并存）：
 *   ┌─────────────────────────────────────────────────────────────┐
 *   │ 手写版 ChatService                  SpringAiChatService     │
 *   │   ├─ RestClient 直调 OpenAI HTTP     ├─ ChatClient（框架）  │
 *   │   ├─ 手动拼 messages（Map.of）       ├─ 用 Message 对象      │
 *   │   ├─ 手动解析 JsonNode.choices[0]    ├─ .call().content()    │
 *   │   └─ /api/chat                       └─ /api/v2/chat         │
 *   │                  ↘ 共用 ConversationService（会话历史互通）↙ │
 *   └─────────────────────────────────────────────────────────────┘
 *
 *   两套服务共用同一个 ConversationService，意味着：
 *   - 用 /api/chat 聊的上下文，用 /api/v2/chat 继续聊时，模型仍记得历史
 *   - 这是"双轨并存"策略的关键：框架版不是另起炉灶，而是逐步迁移
 *
 * Spring AI 2.0 ChatClient 的关键认知（对比手写）：
 *   1. ChatClient 封装了 HTTP 调用、请求体组装、响应解析——手写版这些都要自己做
 *   2. ChatClient 内部走 Advisor 链（2.0 默认会注册 ToolCallingAdvisor，本阶段不碰工具）
 *   3. ChatClient 的 fluent API：prompt().user().call().content() 一行拿到答案
 *   4. 多模型差异（OpenAI/DeepSeek/通义）由 ChatClient 抹平，业务代码不变
 *
 * 协作：
 *   - ChatClient.Builder：Spring AI 自动装配注入（读 spring.ai.openai.*）
 *   - ConversationService：复用手写版的会话持久化（存 MySQL）
 */
@Service
public class SpringAiChatService {

    /**
     * ChatClient 是 Spring AI 的 fluent API 入口（不可变，线程安全）。
     *
     * 构造时通过 builder.defaultSystem(...) 设置默认 system prompt，
     * 之后每次调用都会自动带上这个 system（不用每次手动传）。
     * 这是 ChatClient 相比手写 RestClient 的一个便利点：
     * 手写版每次都要在 buildConversationMessages 里手动塞 system。
     */
    private final ChatClient chatClient;

    /**
     * 复用手写版的会话服务（双轨并存的关键）。
     * 不新建第二套会话表，保证 /api/chat 和 /api/v2/chat 历史互通。
     */
    private final ConversationService conversationService;

    /**
     * 构造注入。
     *
     * @param chatClientBuilder  Spring AI 自动装配注入的 Builder（prototype scope）
     * @param conversationService 现有会话服务（复用，双轨并存）
     * @param chatModelProperties 手写版的模型配置（复用其 systemPrompt，保证双轨人设一致）
     *
     * 为什么注入的是 Builder 而不是 ChatClient：
     *   ChatClient.Builder 是 Spring AI 官方推荐的注入点，它已经被 auto-configuration
     *   绑定好了底层 ChatModel（OpenAiChatModel）和配置。我们用它来定制（设 defaultSystem），
     *   然后 build() 出一个配置好的 ChatClient 单例。
     */
    public SpringAiChatService(ChatClient.Builder chatClientBuilder,
                               ConversationService conversationService,
                               ChatModelProperties chatModelProperties) {
        this.conversationService = conversationService;

        // 第 1 步：用 Builder 设置默认 system prompt 后构建 ChatClient。
        //
        // 为什么用 defaultSystem 而不是每次调用时 .system(...)：
        //   - system prompt 是全局固定的（项目统一的人设/规则），放构造时一次性设置更清晰
        //   - 运行时若有特殊 system 再用 .system(...) 覆盖（本阶段不需要）
        //
        // system prompt 内容：复用手写版的 ChatModelProperties.systemPrompt()，
        // 保证 /api/chat 和 /api/v2/chat 给模型同样的人设，行为可对比。
        this.chatClient = chatClientBuilder
                .defaultSystem(chatModelProperties.systemPrompt())
                .build();
    }

    /**
     * Spring AI 版普通聊天：一次性返回完整答案，支持多轮对话。
     *
     * 执行流程（对比手写版 ChatService.chat）：
     *   手写版：拼 messages(Map) → RestClient.post → 解析 JsonNode
     *   本版：  拼 messages(Message) → chatClient.prompt().messages().user().call().content()
     *
     * 第 1 步：解析/创建会话（复用 ConversationService）。
     * 第 2 步：保存用户消息。
     * 第 3 步：从历史拼出 Spring AI 的 Message 列表（system 已由 defaultSystem 处理，这里只放历史+本轮）。
     * 第 4 步：用 ChatClient fluent API 调用模型，一行拿到纯文本答案。
     * 第 5 步：保存 assistant 回复并返回。
     *
     * @param conversationId 会话 ID，第一次可为空（后端自动创建）
     * @param userMessage    用户本次的问题
     * @return 会话 ID 和模型完整回答
     */
    public SpringAiChatResponse chat(String conversationId, String userMessage) {
        // 第 1 步：解析会话。第一次为空时 ConversationService 会创建新会话。
        String resolvedConversationId = conversationService.resolveConversationId(conversationId, userMessage);

        // 第 2 步：先把用户消息存进数据库（在调用模型前存，保证即使模型调用失败也有记录）。
        conversationService.addMessage(resolvedConversationId, "user", userMessage);

        // 第 3 步：把数据库里的历史消息转成 Spring AI 的 Message 对象。
        // 注意：system prompt 不在这里拼，因为构造 ChatClient 时已经用 defaultSystem 设过了，
        // ChatClient 每次调用会自动在最前面带上 system。
        List<Message> historyMessages = buildHistoryMessages(resolvedConversationId);

        // 第 4 步：ChatClient fluent API 调用。
        //
        // 链路拆解（这是本阶段的核心，对比手写版要讲清的）：
        //   .prompt()              —— 进入 fluent API（返回一个可配置的 prompt builder）
        //   .messages(history)     —— 注入多轮历史消息（user/assistant 交替）
        //   .user(userMessage)     —— 追加本次用户问题（Spring AI 会自动包成 UserMessage）
        //   .call()                —— 同步调用模型，返回 CallResponse（含 metadata）
        //   .content()             —— 直接取纯文本答案（choices[0].message.content）
        //
        // 手写版等价代码（对比）：
        //   restClient.post().uri("/chat/completions").body(requestBody).retrieve().body(JsonNode.class)
        //   再手动 response.path("choices").path(0).path("message").path("content").asText()
        //
        // ChatClient 把"拼请求体 + 发 HTTP + 解析响应"这三步全封装了，业务代码只剩"调谁、问什么"。
        String answer = chatClient.prompt()
                .messages(historyMessages)
                .user(userMessage)
                .call()
                .content();

        // 第 5 步：保存 assistant 回复到会话历史。
        conversationService.addMessage(resolvedConversationId, "assistant", answer);

        return new SpringAiChatResponse(resolvedConversationId, answer);
    }

    /**
     * 把数据库里的历史消息转成 Spring AI 的 Message 列表。
     *
     * 设计说明（为什么这样转）：
     *   - 手写版把历史存成 Map.of("role","user","content","...")，是裸 JSON 结构
     *   - Spring AI 用类型安全的 Message 体系：UserMessage / AssistantMessage / SystemMessage
     *   - 类型安全的好处：编译期就能发现 role 写错，不用等运行时
     *
     * 为什么不放 SystemMessage：
     *   system 已在构造 ChatClient 时用 defaultSystem 设置，每次调用自动带上，
     *   这里重复放会导致 system 出现两次（一次框架自动、一次手动）。
     *
     * @param conversationId 会话 ID
     * @return 按时间顺序的历史消息列表（不含 system）
     */
    private List<Message> buildHistoryMessages(String conversationId) {
        List<Message> messages = new ArrayList<>();
        for (ChatMessage history : conversationService.getRecentMessages(conversationId)) {
            // 按 role 映射到 Spring AI 对应的 Message 子类。
            // 这是 Spring AI 类型安全体系的体现：不同 role 用不同类，而非裸字符串。
            if ("user".equals(history.role())) {
                messages.add(new UserMessage(history.content()));
            } else if ("assistant".equals(history.role())) {
                messages.add(new AssistantMessage(history.content()));
            }
            // tool 角色的历史消息本阶段不处理（第 2 阶段引入工具后才需要）
        }
        return messages;
    }
}
