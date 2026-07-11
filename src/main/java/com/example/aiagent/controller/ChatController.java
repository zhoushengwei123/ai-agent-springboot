package com.example.aiagent.controller;

import com.example.aiagent.dto.ChatRequest;
import com.example.aiagent.dto.ChatResponse;
import com.example.aiagent.service.ChatService;
import com.example.aiagent.service.ToolCallingChatService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * 聊天接口层。
 *
 * Controller 的职责：
 * 1. 接收 HTTP 请求。
 * 2. 把请求参数交给 Service。
 * 3. 把 Service 的结果返回给调用方。
 *
 * 这里不要写复杂业务逻辑，真正调用大模型的代码放在 ChatService。
 */
@RestController
@RequestMapping("/api/chat")
@RequiredArgsConstructor
public class ChatController {

    /**
     * final 字段 + @RequiredArgsConstructor 是 Lombok 的常见写法。
     *
     * @RequiredArgsConstructor 会自动生成构造方法：
     * public ChatController(ChatService chatService) { ... }
     *
     * Spring 看到这个构造方法后，会自动把 ChatService 注入进来。
     */
    private final ChatService chatService;

    /**
     * 工具调用聊天 Service。
     *
     * 这个字段由 Spring 自动注入。
     * 只要 ToolCallingChatService 上有 @Service，
     * Spring 启动时就会创建它的对象，然后传给 ChatController 构造方法。
     *
     * 当前 /api/chat/tools 接口会调用它。
     */
    private final ToolCallingChatService toolCallingChatService;

    /**
     * 普通聊天接口：等待大模型完整生成后，再一次性返回结果。
     *
     * 请求地址：
     * POST http://localhost:8081/api/chat
     *
     * 请求体示例：
     * {
     *   "conversationId": "可选，第一次不传",
     *   "message": "请解释一下 Spring Boot 自动配置原理"
     * }
     *
     * 返回体示例：
     * {
     *   "conversationId": "后端生成或沿用的会话 ID",
     *   "answer": "Spring Boot 自动配置的核心是..."
     * }
     *
     * @PostMapping 表示这个方法处理 POST 请求。
     * produces 表示接口响应的 Content-Type。
     * MediaType.APPLICATION_JSON_VALUE 是 application/json。
     * charset=UTF-8 明确告诉客户端：响应内容按 UTF-8 解码，避免 PowerShell 乱码。
     *
     * @Valid 表示启用参数校验。ChatRequest.message 上有 @NotBlank，
     * 如果 message 为空，Spring 会自动拦截并抛出参数校验异常。
     *
     * @RequestBody 表示从 HTTP 请求体中读取 JSON，
     * 并转换成 ChatRequest 对象。
     */
    @PostMapping(produces = MediaType.APPLICATION_JSON_VALUE + ";charset=UTF-8")
    public ChatResponse chat(@Valid @RequestBody ChatRequest request) {
        return chatService.chat(request.conversationId(), request.message());
    }

    /**
     * 流式聊天接口：大模型一边生成，Spring Boot 一边返回。
     *
     * 请求地址：
     * POST http://localhost:8081/api/chat/stream
     *
     * 这个接口适合聊天窗口、AI 助手、代码生成等场景。
     * 用户不用等完整答案生成完，可以实时看到模型输出。
     *
     * value = "/stream" 表示在类路径 /api/chat 后面追加 /stream。
     * 所以完整路径是 /api/chat/stream。
     *
     * produces = MediaType.TEXT_EVENT_STREAM_VALUE 表示响应类型是 SSE：
     * text/event-stream。
     *
     * SSE 全称 Server-Sent Events。
     * 它允许服务端持续向客户端推送文本事件。
     *
     * 当前接口返回 OpenAI 兼容 SSE 格式，例如：
     *
     * event: conversation
     * data: {"conversationId":"..."}
     *
     * data: {"choices":[{"delta":{"content":"Spring"}}]}
     *
     * data: {"choices":[{"delta":{"content":" Boot"}}]}
     *
     * data: [DONE]
     *
     * 这样 Apifox 可以自动识别并合并消息片段。
     *
     * SseEmitter 是 Spring MVC 提供的 SSE 工具类。
     * Controller 先把 SseEmitter 返回给客户端，
     * 后台线程再不断 emitter.send(...) 推送内容。
     */
    @PostMapping(value = "/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE + ";charset=UTF-8")
    public SseEmitter stream(@Valid @RequestBody ChatRequest request) {
        return chatService.streamChat(request.conversationId(), request.message());
    }

    /**
     * 工具调用版聊天接口。
     *
     * 请求地址：
     * POST http://localhost:8081/api/chat/tools
     *
     * 当前用于学习第三阶段 Tool Calling。
     * 和普通 /api/chat 的区别：
     * 1. 后端会把可用工具 schema 发给模型。
     * 2. 模型可以返回 tool_calls，表示“我想调用某个工具”。
     * 3. 后端执行真实 Java 工具。
     * 4. 后端把工具结果再次发给模型。
     * 5. 模型生成最终回答。
     *
     * 第一个工具是 getCurrentTime。
     *
     * 参数说明：
     * @Valid：触发 ChatRequest 里的参数校验，例如 message 不能为空。
     * @RequestBody：把 Apifox 请求体里的 JSON 转成 ChatRequest 对象。
     * request.conversationId()：前端传入的会话 ID，第一次聊天可以不传。
     * request.message()：用户本次输入，例如“现在几点？”。
     *
     * 方法调用链：
     * Apifox
     * -> ChatController.chatWithTools(...)
     * -> ToolCallingChatService.chatWithTools(conversationId, message)
     * -> 模型判断是否要调用工具
     * -> ToolRegistry 执行真实 Java 工具
     * -> 模型基于工具结果生成最终回答
     */
    @PostMapping(value = "/tools", produces = MediaType.APPLICATION_JSON_VALUE + ";charset=UTF-8")
    public ChatResponse chatWithTools(@Valid @RequestBody ChatRequest request) {
        // Controller 不直接写工具调用逻辑。
        // 这里只负责把 HTTP 请求参数交给 Service。
        //
        // 参数 1：request.conversationId()
        // - 类型：String
        // - 可能为 null 或空字符串
        // - 为空时，Service 会创建一个新会话
        // - 不为空时，Service 会复用已有会话并读取历史消息
        //
        // 参数 2：request.message()
        // - 类型：String
        // - 来自 Apifox Body JSON 里的 message 字段
        // - 已通过 @Valid 校验，正常情况下不会是空字符串
        return toolCallingChatService.chatWithTools(request.conversationId(), request.message());
    }
}
