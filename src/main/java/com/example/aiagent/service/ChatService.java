package com.example.aiagent.service;

import com.example.aiagent.config.ChatModelProperties;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import org.springframework.web.client.RestClient;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executor;

/**
 * 聊天业务层。
 *
 * Service 的职责：
 * 1. 组装大模型请求参数。
 * 2. 调用本地 llama.cpp 或在线大模型接口。
 * 3. 解析大模型返回结果。
 * 4. 把结果交给 Controller 返回。
 *
 * 当前项目使用 OpenAI 兼容接口格式：
 * POST {baseUrl}/chat/completions
 *
 * 你的本地 llama.cpp 默认地址是：
 * http://127.0.0.1:8080/v1/chat/completions
 */
@Service
@RequiredArgsConstructor
public class ChatService {

    /**
     * 读取 application.yml 中 llm.chat 开头的配置。
     *
     * 例如：
     * llm.chat.base-url
     * llm.chat.model
     * llm.chat.api-key
     * llm.chat.temperature
     * llm.chat.system-prompt
     */
    private final ChatModelProperties chatModelProperties;

    /**
     * Spring Boot 3 提供的同步 HTTP 客户端构建器。
     *
     * 这里用于普通非流式接口。
     * 非流式接口的特点是：等模型完整生成后，一次性拿到完整 JSON。
     */
    private final RestClient.Builder restClientBuilder;

    /**
     * Jackson 的 JSON 工具。
     *
     * 用途：
     * 1. 把 Java Map 转成 JSON 字符串。
     * 2. 把模型返回的 JSON 字符串解析成 JsonNode。
     */
    private final ObjectMapper objectMapper;

    /**
     * 专门用于流式聊天的线程池。
     *
     * 为什么需要线程池：
     * SseEmitter 返回给客户端后，请求连接会保持打开。
     * 后台需要另一个线程持续读取大模型流式响应，并推送给客户端。
     */
    private final Executor chatStreamExecutor;

    /**
     * 普通聊天：一次性返回完整答案。
     *
     * 执行流程：
     * 1. 校验 API Key 配置。
     * 2. 构造 RestClient。
     * 3. 组装 OpenAI 兼容请求体。
     * 4. 调用 /chat/completions。
     * 5. 从 choices[0].message.content 提取最终答案。
     *
     * @param userMessage 用户输入的问题
     * @return 大模型完整回答
     */
    public String chat(String userMessage) {
        if (!StringUtils.hasText(chatModelProperties.apiKey())) {
            throw new IllegalStateException("请先配置环境变量 LLM_API_KEY，使用本地模型时可设置为 local");
        }

        RestClient restClient = restClientBuilder
                // baseUrl 例子：http://127.0.0.1:8080/v1
                .baseUrl(chatModelProperties.baseUrl())
                // OpenAI 兼容接口通常需要 Authorization。
                // llama.cpp 本地服务一般不校验，但保留这个头不影响使用。
                .defaultHeader("Authorization", "Bearer " + chatModelProperties.apiKey())
                // 告诉模型服务：请求体是 JSON。
                .defaultHeader("Content-Type", MediaType.APPLICATION_JSON_VALUE)
                .build();

        Map<String, Object> requestBody = buildChatRequestBody(userMessage, false);

        JsonNode response = restClient.post()
                // 最终请求地址 = baseUrl + /chat/completions。
                .uri("/chat/completions")
                .body(requestBody)
                .retrieve()
                .body(JsonNode.class);

        JsonNode content = response
                .path("choices")
                .path(0)
                .path("message")
                .path("content");

        if (content.isMissingNode() || !content.isTextual()) {
            throw new IllegalStateException("大模型响应格式异常：" + response);
        }

        return content.asText();
    }

    /**
     * 流式聊天：边生成边返回。
     *
     * 这个方法会立即返回 SseEmitter。
     * 真正调用模型和推送数据的工作放到线程池里执行。
     *
     * @param userMessage 用户输入的问题
     * @return SseEmitter，Spring MVC 会用它持续向客户端写 SSE 事件
     */
    public SseEmitter streamChat(String userMessage) {
        if (!StringUtils.hasText(chatModelProperties.apiKey())) {
            throw new IllegalStateException("请先配置环境变量 LLM_API_KEY，使用本地模型时可设置为 local");
        }

        // 0L 表示不主动超时。学习阶段这样方便测试。
        // 生产环境一般建议设置明确超时时间，例如 3 分钟。
        SseEmitter emitter = new SseEmitter(0L);

        chatStreamExecutor.execute(() -> {
            try {
                streamFromModel(userMessage, emitter);
                // complete 表示服务端已经发送完所有 SSE 数据。
                emitter.complete();
            } catch (Exception exception) {
                // completeWithError 会通知 Spring：这次 SSE 请求异常结束。
                emitter.completeWithError(exception);
            }
        });

        return emitter;
    }

    /**
     * 调用大模型流式接口，并把模型输出按 OpenAI 兼容 SSE 格式转发给前端。
     *
     * llama.cpp / OpenAI 兼容流式接口返回的是 SSE 格式：
     *
     * data: {"choices":[{"delta":{"content":"Spring"}}]}
     *
     * data: {"choices":[{"delta":{"content":" Boot"}}]}
     *
     * data: [DONE]
     *
     * 这里的核心逻辑：
     * 1. 请求模型时加 stream=true。
     * 2. 用 InputStream 一行一行读取模型返回。
     * 3. 遇到 data: 开头的行，取出 data 后面的内容。
     * 4. 不再提取纯文本，而是把 JSON 原样作为 SSE data 转发。
     *
     * 为什么这样做：
     * Apifox 对 OpenAI 兼容 SSE 有内置识别能力。
     * 只要返回格式保持：
     *
     * data: {"choices":[{"delta":{"content":"..."}}]}
     *
     * Apifox 就可以自动合并消息片段，并按 Markdown 预览。
     */
    private void streamFromModel(String userMessage, SseEmitter emitter) throws Exception {
        Map<String, Object> requestBody = buildChatRequestBody(userMessage, true);

        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(chatModelProperties.baseUrl() + "/chat/completions"))
                .header("Authorization", "Bearer " + chatModelProperties.apiKey())
                .header("Content-Type", MediaType.APPLICATION_JSON_VALUE)
                .POST(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(requestBody), StandardCharsets.UTF_8))
                .build();

        HttpClient httpClient = HttpClient.newHttpClient();

        // BodyHandlers.ofInputStream() 很关键。
        // 它不会等完整响应结束，而是让我们拿到输入流，边读边处理。
        HttpResponse<java.io.InputStream> response = httpClient.send(request, HttpResponse.BodyHandlers.ofInputStream());

        if (response.statusCode() < 200 || response.statusCode() >= 300) {
            String errorBody = new String(response.body().readAllBytes(), StandardCharsets.UTF_8);
            throw new IllegalStateException("大模型流式接口调用失败，HTTP " + response.statusCode() + "：" + errorBody);
        }

        try (BufferedReader reader = new BufferedReader(new InputStreamReader(response.body(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (!line.startsWith("data:")) {
                    continue;
                }

                String data = line.substring("data:".length()).trim();
                if ("[DONE]".equals(data)) {
                    // OpenAI 兼容流式接口的结束标记。
                    // 注意：这里不设置 event 名称，让响应更接近 OpenAI 原始 SSE。
                    emitter.send(SseEmitter.event().data("[DONE]"));
                    break;
                }

                if (StringUtils.hasText(data)) {
                    // 透传模型返回的 JSON，而不是改成纯文本。
                    // 这样客户端拿到的是 OpenAI 兼容 SSE：
                    // data: {"choices":[{"delta":{"content":"..."}}]}
                    emitter.send(SseEmitter.event().data(data, MediaType.APPLICATION_JSON));
                }
            }
        }
    }

    /**
     * 构造 OpenAI 兼容聊天请求体。
     *
     * model：使用哪个模型。
     * temperature：控制回答随机性。越低越稳定，越高越发散。
     * stream：是否流式输出。
     * messages：对话消息列表。
     *
     * messages 中 role 的含义：
     * system：系统指令，用来规定模型身份和回答规则。
     * user：用户消息，也就是用户真正问的问题。
     * assistant：模型历史回答。后面做多轮对话时会用到。
     */
    private Map<String, Object> buildChatRequestBody(String userMessage, boolean stream) {
        return Map.of(
                "model", chatModelProperties.model(),
                "temperature", chatModelProperties.temperature(),
                "stream", stream,
                "messages", buildMessages(userMessage)
        );
    }

    /**
     * 构造 messages 数组。
     *
     * 企业项目里通常会把 Prompt 和用户输入分开处理：
     * 1. System Prompt 来自配置、数据库或 Prompt 管理平台。
     * 2. User Message 来自用户本次请求。
     *
     * 不要把用户输入拼接进 System Prompt。
     * 这样可以减少规则污染，也方便后续做 Prompt 版本管理。
     */
    private List<Map<String, String>> buildMessages(String userMessage) {
        return List.of(
                Map.of("role", "system", "content", chatModelProperties.systemPrompt()),
                Map.of("role", "user", "content", userMessage)
        );
    }

}
