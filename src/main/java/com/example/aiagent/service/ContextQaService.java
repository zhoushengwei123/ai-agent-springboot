package com.example.aiagent.service;

import com.example.aiagent.config.ChatModelProperties;
import com.example.aiagent.dto.ContextQaResponse;
import com.example.aiagent.token.TokenBudgetManager;
import com.example.aiagent.token.TokenBudgetSnapshot;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import org.springframework.web.client.RestClient;

import java.util.List;
import java.util.Map;

/**
 * 基于上下文的问答服务。
 *
 * 这是 RAG 的前置练习。
 *
 * 真正的 RAG 流程是：
 * 用户问题 -> 向量检索相关资料 -> 把资料放进 Prompt -> 模型基于资料回答
 *
 * 当前阶段先不做向量检索，直接用写死资料模拟检索结果。
 */
@Service
@RequiredArgsConstructor
public class ContextQaService {

    /**
     * 模拟知识库资料。
     *
     * 后续接 RAG 时，这些内容不会写死在代码里，
     * 而是来自文档解析、数据库和向量检索结果。
     */
    private static final String COMPANY_POLICY_CONTEXT = """
            [资料1] 员工入职满一年后，每年享有 5 天年假。
            [资料2] 员工请假需要提前在系统中提交申请，并由直属负责人审批。
            [资料3] 交通补贴每月 300 元，随工资一同发放。
            [资料4] 员工报销交通费时，需要提交发票和行程说明。
            [资料5] 公司每周五下午 4 点到 6 点为技术分享时间。
            """;

    private final ChatModelProperties chatModelProperties;
    private final RestClient.Builder restClientBuilder;
    private final ObjectMapper objectMapper;
    /**
     * 这条链路直接用 RestClient，不会经过 Spring AI Advisor；
     * 因此必须显式接入同一套 Budget，避免演示接口成为绕过生产治理的后门。
     */
    private final TokenBudgetManager tokenBudgetManager;

    /**
     * 基于固定资料回答问题。
     *
     * 企业级关键点：
     * 1. Prompt 明确要求只能根据资料回答。
     * 2. 资料中没有答案时，必须拒答。
     * 3. 使用低 temperature，减少模型自由发挥。
     * 4. 使用 JSON 输出，方便后端解析和展示引用来源。
     * 5. 后端再次校验回答是否符合基本规则。
     */
    public ContextQaResponse answerByContext(String question) {
        String content = callModel(buildContextQaMessages(question));
        ContextQaResponse response = parseContextQaResponse(content);
        validateContextQaResponse(response);
        return response;
    }

    /**
     * 调用模型。
     */
    private String callModel(List<Map<String, String>> messages) {
        if (!StringUtils.hasText(chatModelProperties.apiKey())) {
            throw new IllegalStateException("请先配置环境变量 LLM_CHAT_API_KEY，使用本地模型时可设置为 local");
        }

        RestClient restClient = restClientBuilder
                .baseUrl(chatModelProperties.baseUrl())
                .defaultHeader("Authorization", "Bearer " + chatModelProperties.apiKey())
                .defaultHeader("Content-Type", MediaType.APPLICATION_JSON_VALUE)
                .build();

        // 先做输入预检，再联网。结构化 JSON 问答也可能被超长资料或用户输入放大。
        TokenBudgetSnapshot snapshot = tokenBudgetManager.requireMapMessages("context-qa", messages, 0);
        Map<String, Object> requestBody = Map.of(
                "model", chatModelProperties.model(),
                "temperature", 0.1,
                "max_tokens", chatModelProperties.maxOutputTokens(),
                "response_format", Map.of("type", "json_object"),
                "messages", messages
        );

        JsonNode response = restClient.post()
                .uri("/chat/completions")
                .body(requestBody)
                .retrieve()
                .body(JsonNode.class);

        // 能拿到 Provider usage 时记录真实值；缺失时 recorder 自动降级成保守估算。
        tokenBudgetManager.recordOpenAiCompatibleUsage("context-qa", response, snapshot);

        String content = response
                .path("choices")
                .path(0)
                .path("message")
                .path("content")
                .asText();

        if (!StringUtils.hasText(content)) {
            throw new IllegalStateException("模型没有返回可解析内容：" + response);
        }

        return content;
    }

    /**
     * 构造“只根据资料回答”的 Prompt。
     *
     * 重点看这里的约束：
     * 1. 只能根据资料回答。
     * 2. 不允许使用常识补充。
     * 3. 不允许编造。
     * 4. 资料中没有答案时，固定回答“资料中未提供。”。
     * 5. 输出 JSON，包含 answer 和 references。
     */
    private List<Map<String, String>> buildContextQaMessages(String question) {
        String systemPrompt = """
                你是企业知识库问答助手。
                你必须严格遵守以下规则：
                1. 只能根据给定资料回答问题。
                2. 不允许使用资料之外的常识、经验或推测补充答案。
                3. 不允许编造资料中不存在的信息。
                4. 如果资料中没有答案，answer 必须返回："资料中未提供。"
                5. 如果资料中有答案，references 必须返回用到的资料编号，例如 ["资料1"]。
                6. 如果资料中没有答案，references 必须返回空数组 []。
                7. 必须只输出合法 JSON，不要输出 Markdown，不要输出解释文字。

                输出 JSON 结构：
                {
                  "answer": "基于资料得到的答案，或资料中未提供。",
                  "references": ["资料编号"]
                }
                """;

        String userPrompt = """
                资料：
                %s

                用户问题：
                %s
                """.formatted(COMPANY_POLICY_CONTEXT, question);

        return List.of(
                Map.of("role", "system", "content", systemPrompt),
                Map.of("role", "user", "content", userPrompt)
        );
    }

    /**
     * 把模型返回的 JSON 字符串解析成 Java 对象。
     */
    private ContextQaResponse parseContextQaResponse(String content) {
        try {
            JsonNode json = objectMapper.readTree(content);
            return objectMapper.treeToValue(json, ContextQaResponse.class);
        } catch (Exception exception) {
            throw new IllegalStateException("模型返回的上下文问答结果不是合法 JSON：" + content, exception);
        }
    }

    /**
     * 基础业务校验。
     *
     * 注意：
     * 这里还不是完整的 RAG 可信性校验。
     * 当前阶段先保证返回结构可用。
     */
    private void validateContextQaResponse(ContextQaResponse response) {
        if (response == null) {
            throw new IllegalStateException("上下文问答结果为空");
        }

        if (!StringUtils.hasText(response.answer())) {
            throw new IllegalStateException("answer 不能为空");
        }

        if (response.references() == null) {
            throw new IllegalStateException("references 不能为空");
        }

        if ("资料中未提供。".equals(response.answer()) && !response.references().isEmpty()) {
            throw new IllegalStateException("资料中未提供时 references 必须为空");
        }
    }
}
