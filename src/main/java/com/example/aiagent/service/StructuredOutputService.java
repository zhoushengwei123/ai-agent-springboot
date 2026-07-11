package com.example.aiagent.service;

import com.example.aiagent.config.ChatModelProperties;
import com.example.aiagent.dto.IntentAnalysisResponse;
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
import java.util.Set;

/**
 * 结构化输出服务。
 *
 * 企业 AI 应用中，很多场景不能直接使用自然语言结果。
 * 例如：
 * 1. 意图识别。
 * 2. 参数抽取。
 * 3. 工具调用参数生成。
 * 4. 工单分类。
 * 5. 风险标签识别。
 *
 * 这些场景都要求模型输出稳定 JSON，后端再解析成 Java 对象。
 */
@Service
@RequiredArgsConstructor
public class StructuredOutputService {

    /**
     * 后端允许的 intent 枚举。
     *
     * 注意：
     * Prompt 里写了枚举，只是“告诉模型应该怎么做”。
     * 后端这里再定义一份，是“业务系统真正接受什么”。
     */
    private static final Set<String> ALLOWED_INTENTS = Set.of(
            "CHAT",
            "CODE_HELP",
            "ERROR_ANALYSIS",
            "SQL_GENERATION",
            "KNOWLEDGE_QA",
            "TOOL_REQUEST",
            "UNKNOWN"
    );

    private final ChatModelProperties chatModelProperties;
    private final RestClient.Builder restClientBuilder;
    private final ObjectMapper objectMapper;
    /**
     * 结构化输出走手写 HTTP 请求，必须主动复用 Token Budget；
     * 否则“JSON 修复重试”会在高并发下悄悄扩大模型成本。
     */
    private final TokenBudgetManager tokenBudgetManager;

    /**
     * 识别用户意图，并返回固定 JSON 结构。
     *
     * 稳定 JSON 的企业级基本做法：
     * 1. temperature 降低，减少随机性。
     * 2. System Prompt 明确要求只输出 JSON。
     * 3. 给出字段名、字段类型、枚举范围。
     * 4. 如果模型接口支持，使用 response_format=json_object。
     * 5. 后端用 JSON parser 校验，解析失败就认为本次模型输出不可用。
     * 6. 第一次输出不合格时，自动进行一次 JSON 修复重试。
     */
    public IntentAnalysisResponse analyzeIntent(String userMessage) {
        String firstContent = callModel(buildIntentMessages(userMessage), 0.1, true);

        try {
            return parseAndValidateIntent(firstContent);
        } catch (IllegalStateException firstException) {
            String repairedContent = callModel(buildJsonRepairMessages(firstContent, firstException.getMessage()), 0.0, true);
            return parseAndValidateIntent(repairedContent);
        }
    }

    /**
     * 不稳定 JSON 输出示范。
     *
     * 这个方法故意降低约束：
     * 1. temperature 使用 1.0，增加随机性。
     * 2. 不传 response_format=json_object。
     * 3. Prompt 只给一个宽泛要求。
     *
     * 你可以用它观察模型什么时候会返回 Markdown、解释文字、缺字段或错误类型。
     */
    public String analyzeIntentLoose(String userMessage) {
        List<Map<String, String>> messages = List.of(
                Map.of("role", "system", "content", "" +
                        "1.请分析用户意图，并尽量用 JSON 返回。" +
                        "2.请使用中文回复用户。"),
                Map.of("role", "user", "content", userMessage)
        );

        return callModel(messages, 1.0, false);
    }

    /**
     * 调用 OpenAI 兼容聊天接口。
     *
     * @param messages 对话消息
     * @param temperature 随机性
     * @param jsonMode 是否启用 response_format=json_object
     * @return 模型 message.content 原始内容
     */
    private String callModel(List<Map<String, String>> messages, double temperature, boolean jsonMode) {
        if (!StringUtils.hasText(chatModelProperties.apiKey())) {
            throw new IllegalStateException("请先配置环境变量 LLM_CHAT_API_KEY，使用本地模型时可设置为 local");
        }

        RestClient restClient = restClientBuilder
                .baseUrl(chatModelProperties.baseUrl())
                .defaultHeader("Authorization", "Bearer " + chatModelProperties.apiKey())
                .defaultHeader("Content-Type", MediaType.APPLICATION_JSON_VALUE)
                .build();

        // 每次（包括 JSON 修复重试）都独立预检：第二次调用的输入和第一次不同，不能复用旧估算。
        TokenBudgetSnapshot snapshot = tokenBudgetManager.requireMapMessages("structured-output", messages, 0);
        Map<String, Object> requestBody;
        if (jsonMode) {
            requestBody = Map.of(
                    "model", chatModelProperties.model(),
                    "temperature", temperature,
                    "max_tokens", chatModelProperties.maxOutputTokens(),
                    "response_format", Map.of("type", "json_object"),
                    "messages", messages
            );
        } else {
            requestBody = Map.of(
                    "model", chatModelProperties.model(),
                    "temperature", temperature,
                    "max_tokens", chatModelProperties.maxOutputTokens(),
                    "messages", messages
            );
        }

        JsonNode response = restClient.post()
                .uri("/chat/completions")
                .body(requestBody)
                .retrieve()
                .body(JsonNode.class);

        tokenBudgetManager.recordOpenAiCompatibleUsage("structured-output", response, snapshot);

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
     * 解析并校验模型输出。
     *
     * 注意：这里做了两层检查。
     *
     * 第一层：语法校验
     * - 模型返回的 content 必须能被 Jackson 解析成 JSON。
     *
     * 第二层：业务校验
     * - intent 必须在枚举范围内。
     * - summary 不能为空。
     * - needTool 不能为空。
     * - keywords 不能为空，且最多 5 个。
     * - confidence 必须在 0 到 1 之间。
     */
    private IntentAnalysisResponse parseAndValidateIntent(String content) {
        IntentAnalysisResponse result;
        try {
            JsonNode json = objectMapper.readTree(content);
            result = objectMapper.treeToValue(json, IntentAnalysisResponse.class);
        } catch (Exception exception) {
            throw new IllegalStateException("模型返回的内容不是合法 JSON：" + content, exception);
        }

        validateIntentResult(result);
        return result;
    }

    /**
     * 业务规则校验。
     *
     * 企业项目里这一步非常关键：
     * Prompt 只能约束模型，但不能保证模型永远正确。
     * 后端校验才是业务系统真正的安全边界。
     */
    private void validateIntentResult(IntentAnalysisResponse result) {
        if (result == null) {
            throw new IllegalStateException("解析结果为空");
        }

        if (!StringUtils.hasText(result.intent())) {
            throw new IllegalStateException("intent 不能为空");
        }

        if (!ALLOWED_INTENTS.contains(result.intent())) {
            throw new IllegalStateException("intent 不在允许范围内：" + result.intent());
        }

        if (!StringUtils.hasText(result.summary())) {
            throw new IllegalStateException("summary 不能为空");
        }

        if (result.needTool() == null) {
            throw new IllegalStateException("needTool 不能为空");
        }

        if (result.keywords() == null || result.keywords().isEmpty()) {
            throw new IllegalStateException("keywords 不能为空");
        }

        if (result.keywords().size() > 5) {
            throw new IllegalStateException("keywords 最多只能有 5 个");
        }

        if (result.confidence() == null) {
            throw new IllegalStateException("confidence 不能为空");
        }

        if (result.confidence() < 0 || result.confidence() > 1) {
            throw new IllegalStateException("confidence 必须在 0 到 1 之间：" + result.confidence());
        }
    }

    /**
     * 构造意图识别 Prompt。
     *
     * 注意：
     * 这里的 System Prompt 是专门服务于“结构化输出”的。
     * 它和普通聊天的 System Prompt 不一样。
     *
     * 企业项目里常见做法是：
     * 普通聊天 Prompt、RAG Prompt、意图识别 Prompt、工具参数抽取 Prompt 分开管理。
     */
    private List<Map<String, String>> buildIntentMessages(String userMessage) {
        String systemPrompt = """
                你是一个意图识别引擎。
                你必须只输出一个合法 JSON 对象，不要输出 Markdown，不要输出代码块，不要输出解释文字。

                JSON 字段要求：
                {
                  "intent": "只能是 CHAT、CODE_HELP、ERROR_ANALYSIS、SQL_GENERATION、KNOWLEDGE_QA、TOOL_REQUEST、UNKNOWN 之一",
                  "summary": "用一句中文总结用户需求",
                  "needTool": true 或 false,
                  "keywords": ["关键词1", "关键词2"],
                  "confidence": 0 到 1 之间的小数
                }

                意图判断规则：
                - 普通闲聊、概念解释：CHAT
                - 要求写代码、改代码、解释代码：CODE_HELP
                - 分析报错、异常、日志：ERROR_ANALYSIS
                - 生成 SQL、优化 SQL、解释 SQL：SQL_GENERATION
                - 基于资料、文档、知识库回答：KNOWLEDGE_QA
                - 需要查询时间、数据库、文件、接口或执行业务动作：TOOL_REQUEST
                - 无法判断：UNKNOWN

                重要约束：
                - 必须是合法 JSON。
                - 不允许在 JSON 前后添加任何文字。
                - keywords 最多 5 个。
                - confidence 必须是数字，不要加引号。
                """;

        return List.of(
                Map.of("role", "system", "content", systemPrompt),
                Map.of("role", "user", "content", userMessage)
        );
    }

    /**
     * 构造 JSON 修复 Prompt。
     *
     * 第一次模型输出不符合要求时，不要直接把错误返回给用户。
     * 企业项目里常见做法是：
     * 1. 记录失败原因。
     * 2. 让模型基于原始输出修复一次。
     * 3. 修复结果仍然失败，再走兜底逻辑。
     */
    private List<Map<String, String>> buildJsonRepairMessages(String invalidContent, String errorMessage) {
        String systemPrompt = """
                你是一个 JSON 修复器。
                你必须只输出一个合法 JSON 对象，不要输出 Markdown，不要输出代码块，不要输出解释文字。

                目标 JSON 结构：
                {
                  "intent": "CHAT、CODE_HELP、ERROR_ANALYSIS、SQL_GENERATION、KNOWLEDGE_QA、TOOL_REQUEST、UNKNOWN 之一",
                  "summary": "非空中文字符串",
                  "needTool": true 或 false,
                  "keywords": ["1 到 5 个关键词"],
                  "confidence": 0 到 1 之间的数字
                }

                修复规则：
                - 如果 intent 不合法，改成 UNKNOWN。
                - 如果 summary 为空，写成 "无法明确识别用户需求"。
                - 如果 needTool 缺失，写成 false。
                - 如果 keywords 为空，写成 ["未知"]。
                - 如果 keywords 超过 5 个，只保留前 5 个。
                - 如果 confidence 缺失或越界，写成 0.5。
                """;

        String userPrompt = """
                下面是模型第一次输出的无效内容：
                %s

                后端校验失败原因：
                %s

                请修复为合法 JSON。
                """.formatted(invalidContent, errorMessage);

        return List.of(
                Map.of("role", "system", "content", systemPrompt),
                Map.of("role", "user", "content", userPrompt)
        );
    }
}
