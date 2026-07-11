package com.example.aiagent.config;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * 大模型配置项。
 *
 * @ConfigurationProperties(prefix = "llm.chat") 表示：
 * 把 application.yml 中 llm.chat 下面的配置绑定到这个 record。
 *
 * application.yml 示例：
 *
 * llm:
 *   chat:
 *     api-key: local
 *     base-url: http://127.0.0.1:8080/v1
 *     model: Qwen3.6-27B-Q3_K_M.gguf
 *     temperature: 0.7
 *     prompt-name: java-ai-agent-learning-assistant
 *     prompt-version: v1.0.0
 *     system-prompt: |
 *       你是一个 Java 后端与 AI Agent 学习助手。
 *
 * Spring Boot 会自动完成字段映射：
 * api-key -> apiKey
 * base-url -> baseUrl
 * model -> model
 * temperature -> temperature
 * max-output-tokens -> maxOutputTokens
 * prompt-name -> promptName
 * prompt-version -> promptVersion
 * system-prompt -> systemPrompt
 *
 * @Validated 表示启动时校验配置。
 * 如果必要配置缺失，项目会启动失败，而不是等到用户请求接口时才报错。
 */
@Validated
@ConfigurationProperties(prefix = "llm.chat")
public record ChatModelProperties(
        /**
         * API Key。
         *
         * 在线模型通常必须配置真实 key。
         * 本地 llama.cpp 一般不校验 key，使用 local 占位即可。
         */
        @NotBlank(message = "llm.chat.api-key 不能为空")
        String apiKey,

        /**
         * 大模型服务基础地址。
         *
         * 本地 llama.cpp 默认：
         * http://127.0.0.1:8080/v1
         *
         * 最终聊天接口会拼成：
         * http://127.0.0.1:8080/v1/chat/completions
         */
        @NotBlank(message = "llm.chat.base-url 不能为空")
        String baseUrl,

        /**
         * 模型名称。
         *
         * 对在线模型，这通常必须和平台要求一致，例如 deepseek-chat。
         * 对本地 llama.cpp，有些版本不会严格校验这个值，但建议写清楚当前模型。
         */
        @NotBlank(message = "llm.chat.model 不能为空")
        String model,

        /**
         * 随机性参数。
         *
         * 值越低，回答越稳定。
         * 值越高，回答越发散。
         *
         * 学习阶段 0.7 可以接受。
         * 做 RAG、JSON 输出、严肃问答时，通常会调到 0.1 - 0.3。
         */
        @NotNull(message = "llm.chat.temperature 不能为空")
        @DecimalMin(value = "0.0", message = "llm.chat.temperature 不能小于 0")
        @DecimalMax(value = "2.0", message = "llm.chat.temperature 不能大于 2")
        Double temperature,

        /**
         * 单次聊天请求允许生成的最大输出 Token。
         *
         * <p>它控制的是回答/推理阶段的上限，不控制输入历史、RAG 资料或 Tool Schema。
         * 输入侧由 {@link TokenBudgetProperties} 管理；两者必须同时存在，才能避免“输入塞爆”
         * 和“模型无限长输出”这两类成本问题。</p>
         */
        @NotNull(message = "llm.chat.max-output-tokens 不能为空")
        @DecimalMin(value = "128", message = "llm.chat.max-output-tokens 不能小于 128")
        Integer maxOutputTokens,

        /**
         * Prompt 名称。
         *
         * 企业项目里通常不会只管理一段 Prompt 文本，
         * 还会给 Prompt 一个稳定名称，方便日志、评测、灰度和回滚。
         */
        @NotBlank(message = "llm.chat.prompt-name 不能为空")
        String promptName,

        /**
         * Prompt 版本。
         *
         * Prompt 每次改动都可能影响模型输出。
         * 用版本号记录当前规则，方便出现问题时定位是哪版 Prompt 导致的。
         */
        @NotBlank(message = "llm.chat.prompt-version 不能为空")
        String promptVersion,

        /**
         * 系统规则提示词。
         *
         * System Prompt 是模型的高优先级行为约束，
         * 适合放身份、边界、输出风格、安全要求。
         *
         * 不建议在 Java 代码里写死。
         * 当前阶段放 application.yml。
         * 后续企业化可以迁移到数据库、配置中心或 Prompt 管理平台。
         */
        @NotBlank(message = "llm.chat.system-prompt 不能为空")
        String systemPrompt
) {
}
