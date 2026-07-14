package com.example.aiagent.service;

import com.example.aiagent.config.ChatModelProperties;
import com.example.aiagent.dto.ChatResponse;
import com.example.aiagent.entity.PendingActionEntity;
import com.example.aiagent.model.ChatMessage;
import com.example.aiagent.tool.AiTool;
import com.example.aiagent.tool.ToolRegistry;
import com.example.aiagent.token.TokenBudgetManager;
import com.example.aiagent.token.TokenBudgetSnapshot;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import org.springframework.web.client.RestClient;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 支持 Tool Calling 的聊天业务层。
 *
 * 当前先做非流式版本，原因是 Tool Calling 的核心链路已经比普通聊天多一步：
 *
 * 用户问题
 * -> 后端把 tools schema 发给模型
 * -> 模型返回 tool_calls
 * -> 后端执行真实 Java 工具
 * -> 后端把工具结果作为 tool 消息再发给模型
 * -> 模型生成最终自然语言回答
 *
 * 等这个链路理解清楚后，再扩展流式工具调用会更稳。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ToolCallingChatService {

    private static final TypeReference<List<Map<String, Object>>> TOOL_CALLS_TYPE = new TypeReference<>() {
    };

    private final ChatModelProperties chatModelProperties;
    private final RestClient.Builder restClientBuilder;
    private final ConversationService conversationService;
    private final ToolCallLogService toolCallLogService;
    private final PendingActionService pendingActionService;
    private final ObjectMapper objectMapper;
    private final ToolRegistry toolRegistry;
    /** 手写 Tool Calling 链路的 Token 预算门禁与真实 usage 记录。 */
    private final TokenBudgetManager tokenBudgetManager;

    /**
     * 工具调用版聊天。
     *
     * 注意：模型不是每次都会调用工具。
     * 如果模型判断普通回答就够了，choices[0].message 里可能只有 content，没有 tool_calls。
     *
     * @param conversationId 会话 ID。第一次请求可以为 null 或空字符串，后端会自动创建新会话。
     * @param userMessage 用户本次输入。例如："现在几点？"
     * @return ChatResponse，包含 conversationId 和最终回答 answer。
     */
    public ChatResponse chatWithTools(String conversationId, String userMessage) {
        // 第 1 步：校验模型 API Key 配置。
        //
        // 本地 llama.cpp 一般不会真的校验 key，但 OpenAI 兼容协议通常要求 Authorization 头。
        // 所以项目里使用 local 作为占位值。
        //
        // 如果 apiKey 为空，后面请求模型时一定会出问题，
        // 这里提前失败，错误更清楚。
        if (!StringUtils.hasText(chatModelProperties.apiKey())) {
            throw new IllegalStateException("请先配置环境变量 LLM_CHAT_API_KEY，使用本地模型时可设置为 local");
        }

        // 第 2 步：解析会话 ID。
        //
        // 参数 conversationId：
        // - 如果 Apifox 第一次请求没传，conversationService 会创建 chat_session 记录。
        // - 如果 Apifox 传了已有 ID，conversationService 会检查数据库中是否存在。
        //
        // 参数 userMessage：
        // - 如果要新建会话，会用它生成会话标题，例如取前 30 个字符。
        //
        // 返回值 resolvedConversationId：
        // - 一定是可用的会话 ID。
        // - 后续保存 user/assistant 消息都用这个 ID。
        String resolvedConversationId = conversationService.resolveConversationId(conversationId, userMessage);

        // 第 3 步：先把用户消息保存到数据库。
        //
        // 为什么先保存：
        // 1. 保证本次问题进入上下文，后面 buildConversationMessages 能查到它。
        // 2. 即使后续模型调用失败，也能知道用户问过什么。
        //
        // 保存内容：
        // - session_id = resolvedConversationId
        // - role = "user"
        // - content = userMessage
        // - sequence_no = 当前会话内递增序号
        conversationService.addMessage(resolvedConversationId, "user", userMessage);

        // 第 4 步：构造 OpenAI 兼容 messages。
        //
        // 参数 resolvedConversationId：
        // - 用来查询当前会话最近 20 条历史消息。
        //
        // 返回值 messages 示例：
        // [
        //   {"role":"system","content":"系统规则 + 工具调用规则"},
        //   {"role":"user","content":"现在几点？"}
        // ]
        //
        // 注意：
        // 这里的 messages 还没有包含 tools。
        // tools 是请求体里的另一个字段，不是 messages 里的消息。
        List<Map<String, Object>> messages = buildConversationMessages(resolvedConversationId);

        // 第 5 步：第一次请求模型。
        //
        // 参数 messages：
        // - 当前会话上下文。
        //
        // 参数 withTools = true：
        // - 表示这次请求要把 tools schema 一起发给模型。
        // - 模型看到 tools 后，可以选择返回 tool_calls。
        //
        // 返回值 firstResponse：
        // - 是模型接口返回的完整 JSON。
        // - 可能包含普通 content。
        // - 也可能包含 tool_calls。
        JsonNode firstResponse = callModel(messages, true);

        // 第 6 步：从模型响应里取出 assistant message。
        //
        // OpenAI 兼容响应一般长这样：
        // {
        //   "choices": [
        //     {
        //       "message": {
        //         "role": "assistant",
        //         "content": null,
        //         "tool_calls": [...]
        //       }
        //     }
        //   ]
        // }
        //
        // path(...) 的好处：
        // - 字段不存在时不会直接抛 NullPointerException。
        // - 会返回 MissingNode，后面可以用 isArray/isTextual 判断。
        JsonNode assistantMessage = firstResponse.path("choices").path(0).path("message");

        // 第 7 步：读取模型是否要调用工具。
        //
        // tool_calls 是模型给后端的"工具调用指令"。
        // 它不是工具执行结果，也不是用户最终答案。
        //
        // 如果用户问"现在几点？"，理想情况下模型会返回：
        // "tool_calls": [
        //   {
        //     "id": "call_xxx",
        //     "type": "function",
        //     "function": {
        //       "name": "getCurrentTime",
        //       "arguments": "{}"
        //     }
        //   }
        // ]
        JsonNode toolCalls = assistantMessage.path("tool_calls");

        // 第 8 步：判断这次模型是否真的发起了工具调用。
        //
        // hasToolCalls = true 需要同时满足：
        // 1. tool_calls 是数组。
        // 2. 数组里至少有一个工具调用。
        //
        // 为什么不能只判断 isArray：
        // - 有些模型可能返回 "tool_calls": []，这表示没有工具要调用。
        //
        // 为什么要判断 isArray：
        // - 普通回答时可能根本没有 tool_calls 字段。
        // - 此时 assistantMessage.path("tool_calls") 是 MissingNode，不是数组。
        boolean hasToolCalls = toolCalls.isArray() && !toolCalls.isEmpty();

        if (!hasToolCalls) {
            // 第 8.1 步：没有工具调用，退化为普通聊天。
            //
            // 例如用户问："什么是 Spring Boot？"
            // 模型不需要调用 getCurrentTime，直接返回 content 即可。
            String directAnswer = extractAssistantContent(firstResponse);

            // 保存 assistant 普通回答，保证多轮对话历史完整。
            conversationService.addMessage(resolvedConversationId, "assistant", directAnswer);
            return new ChatResponse(resolvedConversationId, directAnswer);
        }

        // 第 9 步：把模型刚才的 assistant tool_calls 消息追加回 messages。
        //
        // 这是 OpenAI 兼容协议要求的消息顺序：
        // 1. user：用户问题
        // 2. assistant：模型说"我要调用某工具"，也就是 tool_calls
        // 3. tool：后端执行工具后的结果
        // 4. assistant：模型根据工具结果生成最终回答
        //
        // 如果缺少第 2 步，后面的 tool 消息就没有对应关系。
        messages.add(buildAssistantToolCallMessage(assistantMessage));

        // 第 10 步：逐个处理模型请求的工具。
        //
        // 这里是人工确认机制的核心拦截点。
        //
        // 两种处理方式：
        //   查询型工具（getCurrentTime、queryOrderStatus 等）→ 直接执行。
        //   动作型工具（sendNotification 等）→ 不执行，创建 pending_action，返回确认提示。
        //
        // 动作型工具拦截后，不再走"执行工具→再问模型"的流程。
        // 而是直接返回确认内容给用户，等用户调用确认接口后再真正执行。
        PendingActionEntity pendingAction = null;

        for (JsonNode toolCall : toolCalls) {
            String toolCallId = readToolCallId(toolCall);
            String toolName = readToolName(toolCall);
            JsonNode arguments = readToolArguments(toolCall);

            // ========== 关键判断：检查工具类型 ==========
            //
            // 通过 ToolRegistry 找到工具对象，然后调用 isActionTool()。
            // - 查询型工具（默认）→ isActionTool() 返回 false → 直接执行。
            // - 动作型工具 → isActionTool() 返回 true → 创建 pending_action。
            AiTool tool = toolRegistry.getTool(toolName);

            if (tool != null && tool.isActionTool()) {
                // 动作型工具：不直接执行，创建待确认记录。
                //
                // 为什么不在 for 循环里处理多个动作型工具：
                // 实际场景中一次对话一般只触发一个动作。
                // 如果未来需要支持多个动作，可以改为返回 pendingAction 列表。
                String confirmMessage = tool.buildConfirmMessage(arguments);
                String argumentsJson = toJsonString(arguments);

                pendingAction = pendingActionService.createPending(
                        resolvedConversationId,
                        toolCallId,
                        toolName,
                        argumentsJson,
                        confirmMessage
                );

                log.info("动作型工具已拦截, 创建待确认动作 id={}, toolName={}",
                        pendingAction.getId(), toolName);

                // 拦截后直接跳出循环，不再处理后续工具，也不再问模型。
                break;
            }

            // 查询型工具：直接执行。
            String toolResult = executeToolWithAudit(
                    resolvedConversationId,
                    toolCallId,
                    toolName,
                    arguments
            );

            messages.add(buildToolResultMessage(toolCallId, toolName, toolResult));
        }

        // 第 10.1 步：如果拦截了动作型工具，直接返回确认提示。
        //
        // 此时不会走"第二次请求模型"的流程。
        // 返回的 answer 是确认提示文字，前端展示给用户。
        // 前端拿到 pendingActionId，用户确认时调用确认接口。
        if (pendingAction != null) {
            conversationService.addMessage(
                    resolvedConversationId,
                    "assistant",
                    pendingAction.getConfirmMessage()
            );

            return new ChatResponse(
                    resolvedConversationId,
                    pendingAction.getConfirmMessage(),
                    true,
                    pendingAction.getId()
            );
        }

        // 第 11 步：第二次请求模型。
        //
        // 参数 withTools = false：
        // - 工具已经执行完了。
        // - 这次只需要模型根据 tool 消息生成最终回答。
        // - 不再继续开放工具，避免学习阶段出现循环工具调用。
        JsonNode finalResponse = callModel(messages, false);

        // 第 12 步：提取最终回答 content。
        //
        // 此时模型应该返回自然语言，例如：
        // "现在是 2026-04-29 00:30:00，时区为 Asia/Shanghai。"
        String finalAnswer = extractAssistantContent(finalResponse);

        // 第 13 步：保存 assistant 最终回答。
        //
        // 当前只保存用户可见的最终回答，不保存中间 tool_calls 和 tool 消息。
        // 后续如果要做审计，可以单独建 tool_call_log 表保存中间过程。
        conversationService.addMessage(resolvedConversationId, "assistant", finalAnswer);

        // 第 14 步：返回给 Apifox。
        //
        // 响应 JSON 示例：
        // {
        //   "conversationId": "xxx",
        //   "answer": "现在是 ..."
        // }
        return new ChatResponse(resolvedConversationId, finalAnswer);
    }

    /**
     * 调用 OpenAI 兼容 Chat Completions 接口。
     *
     * @param messages 当前要发给模型的消息列表。
     * @param withTools 是否把 tools schema 一起发给模型。
     *                  true：让模型判断是否调用工具。
     *                  false：只让模型生成普通回答。
     * @return 模型返回的完整 JSON。
     */
    private JsonNode callModel(List<Map<String, Object>> messages, boolean withTools) {
        // 使用 LinkedHashMap 是为了让 JSON 字段顺序更稳定，方便学习阶段观察请求体。
        //
        // 最终请求体大致是：
        // {
        //   "model": "Qwen3.6-27B-Q3_K_M.gguf",
        //   "temperature": 0.1,
        //   "stream": false,
        //   "messages": [...],
        //   "tools": [...],
        //   "tool_choice": "auto"
        // }
        List<Map<String, Object>> schemas = withTools ? toolRegistry.getOpenAiToolSchemas() : List.of();
        TokenBudgetSnapshot budgetSnapshot = tokenBudgetManager.requireMapMessages(
                "handwritten-tool-chat", messages, schemas.size());

        Map<String, Object> requestBody = new LinkedHashMap<>();

        // model：使用哪个模型，来自 application.yml 的 llm.chat.model。
        requestBody.put("model", chatModelProperties.model());

        // temperature：随机性参数。
        // 工具调用、JSON、RAG 这类严肃场景通常设置低一点，减少乱答。
        requestBody.put("temperature", chatModelProperties.temperature());
        requestBody.put("max_tokens", chatModelProperties.maxOutputTokens());

        // stream=false：当前工具调用接口先做非流式版本。
        // 流式工具调用要处理"边流式边出现 tool_calls"的复杂情况，后面再学。
        requestBody.put("stream", false);

        // messages：system/user/assistant/tool 消息列表。
        requestBody.put("messages", messages);

        if (withTools) {
            // tools：告诉模型后端有哪些工具可以调用。
            //
            // 这里会调用 ToolRegistry.getOpenAiToolSchemas()
            // -> 遍历所有 AiTool
            // -> 调用每个工具的 toOpenAiToolSchema()
            // -> 生成 OpenAI 兼容 tools 数组。
            requestBody.put("tools", schemas);

            // tool_choice=auto：
            // 让模型自己决定是否调用工具。
            //
            // 以后也可以强制指定某个工具，例如只允许调用 getCurrentTime。
            requestBody.put("tool_choice", "auto");
        }

        // 构造 RestClient。
        //
        // baseUrl 示例：http://127.0.0.1:8080/v1
        // 最终请求地址会是：http://127.0.0.1:8080/v1/chat/completions
        RestClient restClient = restClientBuilder
                .baseUrl(chatModelProperties.baseUrl())
                .defaultHeader("Authorization", "Bearer " + chatModelProperties.apiKey())
                .defaultHeader("Content-Type", MediaType.APPLICATION_JSON_VALUE)
                .build();

        // 发送 HTTP POST 请求到模型服务。
        //
        // .uri("/chat/completions")：拼到 baseUrl 后面。
        // .body(requestBody)：把 Map 自动序列化成 JSON。
        // .retrieve().body(JsonNode.class)：把模型返回 JSON 解析成 Jackson JsonNode。
        JsonNode response = restClient.post()
                .uri("/chat/completions")
                .body(requestBody)
                .retrieve()
                .body(JsonNode.class);

        if (response == null) {
            throw new IllegalStateException("大模型响应为空");
        }

        tokenBudgetManager.recordOpenAiCompatibleUsage("handwritten-tool-chat", response, budgetSnapshot);

        return response;
    }

    /**
     * 执行工具并写入审计日志。
     *
     * 这个方法是本节学习重点：
     * - 工具成功：记录 arguments、result、costMs、status=SUCCESS。
     * - 工具失败：记录 arguments、errorMessage、costMs、status=FAILED，然后继续抛出异常。
     *
     * 为什么失败后还要继续抛出异常：
     * 工具执行失败说明本次用户请求没有正常完成，不能假装成功返回。
     */
    private String executeToolWithAudit(String conversationId,
                                        String toolCallId,
                                        String toolName,
                                        JsonNode arguments) {
        long startTime = System.currentTimeMillis();
        String argumentsJson = toJsonString(arguments);

        try {
            String toolResult = toolRegistry.execute(toolName, arguments);
            long costMs = System.currentTimeMillis() - startTime;

            toolCallLogService.recordSuccess(
                    conversationId,
                    toolCallId,
                    toolName,
                    argumentsJson,
                    toolResult,
                    costMs
            );

            return toolResult;
        } catch (Exception exception) {
            long costMs = System.currentTimeMillis() - startTime;

            toolCallLogService.recordFailed(
                    conversationId,
                    toolCallId,
                    toolName,
                    argumentsJson,
                    exception.getMessage(),
                    costMs
            );

            throw exception;
        }
    }

    /**
     * 把 JsonNode 转成 JSON 字符串，方便保存到数据库。
     *
     * 正常情况下 JsonNode 一定能序列化成功。
     * 这里仍然做兜底，是为了避免审计字段转换失败影响工具调用主流程。
     */
    private String toJsonString(JsonNode jsonNode) {
        try {
            return objectMapper.writeValueAsString(jsonNode);
        } catch (JsonProcessingException exception) {
            return "{}";
        }
    }

    /**
     * 构造给工具调用使用的 messages。
     *
     * 和普通聊天相比，这里额外加了一段工具规则：
     * - 遇到实时信息，不要靠模型猜。
     * - 能调用工具就先调用工具。
     */
    private List<Map<String, Object>> buildConversationMessages(String conversationId) {
        List<Map<String, Object>> messages = new ArrayList<>();

        // 第一条永远放 system。
        //
        // system 的作用：
        // - 规定模型身份。
        // - 规定回答风格。
        // - 规定工具调用规则。
        //
        // 这里调用 buildToolSystemPrompt()，会在原有系统 Prompt 后面追加工具规则。
        messages.add(Map.of(
                "role", "system",
                "content", buildToolSystemPrompt()
        ));

        // 查询当前会话最近的历史消息。
        //
        // 参数 conversationId：
        // - 指定从哪一个会话查历史。
        //
        // 返回值 ChatMessage：
        // - role：user 或 assistant。
        // - content：消息内容。
        //
        // 为什么要加历史：
        // - 让工具调用接口也支持多轮对话。
        // - 例如用户第二轮问"那两个小时后呢？"，模型能理解"那"指上一次时间。
        for (ChatMessage message : conversationService.getRecentMessages(conversationId)) {
            messages.add(Map.of(
                    "role", message.role(),
                    "content", message.content()
            ));
        }

        return messages;
    }

    /**
     * 构造工具调用专用 System Prompt。
     *
     * 返回值是一段字符串，会放到 messages[0].content。
     */
    private String buildToolSystemPrompt() {
        // 保留原来的系统规则，再追加工具调用规则。
        //
        // 这样做的好处：
        // - 不破坏第一、二阶段已经配置好的学习助手身份。
        // - 只在 /api/chat/tools 这个接口里增强工具调用行为。
        // - 普通 /api/chat 不会受影响。
        return chatModelProperties.systemPrompt()
                + "\n\n工具调用规则："
                + "\n1. 如果用户询问当前时间、今天日期、现在几点，必须优先调用 getCurrentTime 工具。"
                + "\n2. 如果用户要求做明确的四则运算，必须优先调用 calculate 工具，不要自己心算。"
                + "\n3. 如果用户明确提供用户 ID 并要求查询用户资料，必须优先调用 queryUserById 工具。"
                + "\n4. 如果用户明确提供订单号并询问订单进度、发货状态、签收状态，必须优先调用 queryOrderStatus 工具。"
                + "\n5. 如果用户明确要求发送通知、提醒用户、告知订单状态，可以调用 sendNotification 工具。"
                + "\n6. 调用 sendNotification 前，通知内容必须基于用户明确提供的信息或前面工具查询到的结果，不要编造收件人、订单状态或通知正文。"
                + "\n7. 工具返回结果后，再用自然语言回答用户。"
                + "\n8. 不要编造实时信息、计算结果、数据库查询结果、订单状态或通知发送结果。";
    }

    /**
     * 把模型第一次返回的 assistant tool_calls 消息转成 Map，追加回 messages。
     *
     * @param assistantMessage firstResponse.choices[0].message
     * @return role=assistant 且带 tool_calls 的消息。
     */
    private Map<String, Object> buildAssistantToolCallMessage(JsonNode assistantMessage) {
        Map<String, Object> message = new LinkedHashMap<>();

        // role 必须是 assistant。
        // 因为这条消息代表"模型提出要调用工具"。
        message.put("role", "assistant");

        // content 在工具调用时经常是 null。
        // 这里保持协议原样：有文本就放文本，没有文本就放 null。
        JsonNode content = assistantMessage.path("content");
        message.put("content", content.isTextual() ? content.asText() : null);

        // tool_calls 必须原样放回去。
        //
        // assistantMessage.path("tool_calls") 是 JsonNode，
        // 但 messages 里统一使用 Map/List，所以这里用 objectMapper.convertValue 转换。
        message.put("tool_calls", objectMapper.convertValue(
                assistantMessage.path("tool_calls"),
                TOOL_CALLS_TYPE
        ));

        return message;
    }

    /**
     * 构造工具执行结果消息。
     *
     * @param toolCallId 模型返回的 tool_call.id，用来和 assistant 的 tool_calls 对应。
     * @param toolName 工具名称，例如 getCurrentTime。
     * @param toolResult Java 工具执行结果，必须是字符串。
     * @return role=tool 的消息。
     */
    private Map<String, Object> buildToolResultMessage(String toolCallId, String toolName, String toolResult) {
        Map<String, Object> message = new LinkedHashMap<>();

        // role=tool 表示这不是用户消息，也不是模型回答，而是后端工具结果。
        message.put("role", "tool");

        // tool_call_id 必须对应前面 assistant.tool_calls 里的 id。
        // 模型靠这个字段知道"这个结果属于哪个工具调用"。
        message.put("tool_call_id", toolCallId);

        // name 是工具名。
        // 有些 OpenAI 兼容实现会读取它来辅助理解工具结果来源。
        message.put("name", toolName);

        // content 是工具结果。
        // OpenAI 兼容协议要求这里是字符串，所以 GetCurrentTimeTool 返回 JSON 字符串。
        message.put("content", toolResult);
        return message;
    }

    /**
     * 读取 tool_call.id。
     *
     * @param toolCall 单个工具调用 JSON。
     * @return 工具调用 ID。
     */
    private String readToolCallId(JsonNode toolCall) {
        JsonNode id = toolCall.path("id");
        if (id.isTextual() && StringUtils.hasText(id.asText())) {
            return id.asText();
        }

        // 少数本地 OpenAI 兼容实现可能不返回 id。
        // 这里生成一个兜底 id，保证后续 tool 消息结构完整。
        return "call_" + UUID.randomUUID();
    }

    /**
     * 读取工具名称。
     *
     * @param toolCall 单个工具调用 JSON。
     * @return function.name，例如 getCurrentTime。
     */
    private String readToolName(JsonNode toolCall) {
        // 路径对应：
        // tool_call.function.name
        JsonNode name = toolCall.path("function").path("name");
        if (!name.isTextual() || !StringUtils.hasText(name.asText())) {
            throw new IllegalStateException("模型返回的 tool_call 缺少 function.name：" + toolCall);
        }
        return name.asText();
    }

    /**
     * 读取工具参数。
     *
     * @param toolCall 单个工具调用 JSON。
     * @return 参数 JsonNode。没有参数时返回空对象 {}。
     */
    private JsonNode readToolArguments(JsonNode toolCall) {
        // OpenAI 标准里 arguments 通常是 JSON 字符串，例如：
        // "arguments": "{\"expression\":\"1+2\"}"
        //
        // 有些本地模型可能直接返回 JSON 对象，例如：
        // "arguments": {"expression":"1+2"}
        //
        // 所以这里同时兼容字符串和对象。
        JsonNode arguments = toolCall.path("function").path("arguments");
        if (arguments.isMissingNode() || arguments.isNull()) {
            return objectMapper.createObjectNode();
        }

        if (arguments.isObject()) {
            return arguments;
        }

        if (!arguments.isTextual() || !StringUtils.hasText(arguments.asText())) {
            return objectMapper.createObjectNode();
        }

        try {
            return objectMapper.readTree(arguments.asText());
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("模型返回的工具参数不是合法 JSON：" + arguments.asText(), exception);
        }
    }

    /**
     * 从模型普通响应里提取 assistant.content。
     *
     * @param response 模型完整响应 JSON。
     * @return 模型自然语言回答。
     */
    private String extractAssistantContent(JsonNode response) {
        // 路径对应：
        // choices[0].message.content
        //
        // 普通聊天最终回答在这里。
        // 工具调用第一轮如果返回 tool_calls，content 可能为 null。
        JsonNode content = response
                .path("choices")
                .path(0)
                .path("message")
                .path("content");

        if (!content.isTextual()) {
            throw new IllegalStateException("大模型响应缺少 choices[0].message.content：" + response);
        }

        return content.asText();
    }
}
