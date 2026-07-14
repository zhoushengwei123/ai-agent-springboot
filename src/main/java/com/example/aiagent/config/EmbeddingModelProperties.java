package com.example.aiagent.config;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * Embedding 模型配置项。
 *
 * 和 ChatModelProperties 结构类似，但更简单。
 * Embedding 不需要 temperature、system-prompt 等参数。
 *
 * @ConfigurationProperties(prefix = "llm.embedding") 表示：
 * 把 application.yml 中 llm.embedding 下面的配置绑定到这个 record。
 *
 * application.yml 示例：
 *
 * llm:
 *   embedding:
 *     api-key: local
 *     base-url: http://127.0.0.1:8080/v1
 *     model: Qwen3.6-27B-Q3_K_M.gguf
 *     request-dimensions: 0
 *     max-dimension: 4000
 *
 * 注意：Embedding 模型和 Chat 模型可以是不同的模型。
 * 比如你可以用本地的 qwen 做 chat，用远程 API 做 embedding。
 * 两者独立配置，互不影响。
 */
@Validated
@ConfigurationProperties(prefix = "llm.embedding")
public record EmbeddingModelProperties(

        /**
         * API Key。
         *
         * 和 chat 配置一样，本地模型用 local 占位即可。
         */
        @NotBlank(message = "llm.embedding.api-key 不能为空")
        String apiKey,

        /**
         * Embedding 服务基础地址。
         *
         * 本地 llama.cpp 默认：
         * http://127.0.0.1:8080/v1
         *
         * 最终 embedding 接口会拼成：
         * http://127.0.0.1:8080/v1/embeddings
         */
        @NotBlank(message = "llm.embedding.base-url 不能为空")
        String baseUrl,

        /**
         * 模型名称。
         *
         * 本地 llama.cpp 不严格校验，但建议写清楚当前模型。
         */
        @NotBlank(message = "llm.embedding.model 不能为空")
        String model,

        /**
         * 请求模型时显式指定的输出维度。
         *
         * <p>大多数 OpenAI 兼容实现不需要这个字段，保持 0 表示"不传"；
         * 但部分在线 Embedding 模型（例如 GLM 的 embedding-3）支持通过
         * request body 的 {@code dimensions} 指定返回维度，此时可以配成 256/512/1024/2048。</p>
         *
         * <p>为什么不用 Optional：项目其它配置类统一用基本类型 + 约定值，
         * 这里用 0 表示"未启用"，Spring Boot 绑定和 yml 注释都更直观。</p>
         */
        @Min(value = 0, message = "request-dimensions 不能小于 0")
        @Max(value = 4000, message = "request-dimensions 不能大于 4000")
        int requestDimensions,

        /**
         * 落库向量维度（步骤 4 新增）。
         *
         * 背景：
         *   pgvector 的 HNSW 索引有维度上限：
         *     vector  类型：HNSW 最多 2000 维
         *     halfvec 类型：HNSW 最多 4000 维
         *   我们用 halfvec(4000)，所以"写入数据库的向量维度"必须固定成 4000。
         *
         * 为什么这里叫 max-dimension，但语义上是"固定落库维度"：
         *   1. 对高维模型（如本地 Qwen 5120 维）要截断到 4000；
         *   2. 对低维模型（如部分在线模型只有 1024/2048 维）要补零到 4000；
         *   3. 只有这样，数据库列定义、写入向量、查询向量才能永远处在同一个维度空间里。
         *
         * 校验范围 [1, 4000]：halfvec 物理上限就是 4000。
         */
        @Min(value = 1, message = "max-dimension 不能小于 1")
        @Max(value = 4000, message = "halfvec 最多 4000 维，max-dimension 不能大于 4000")
        int maxDimension
) {
}
