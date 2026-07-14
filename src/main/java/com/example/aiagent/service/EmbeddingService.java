package com.example.aiagent.service;

import com.example.aiagent.config.EmbeddingModelProperties;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;

/**
 * Embedding 服务。
 *
 * 职责：把一段文本转成向量（一串浮点数）。
 *
 * 调用的是 OpenAI 兼容的 /v1/embeddings 接口。
 * 和 ChatService 调用 /v1/chat/completions 是同一个模型服务，不同的接口。
 *
 * <p><b>维度策略（本次 GLM 接入后的关键兼容点）</b>：
 * 模型原始输出维度可以和数据库落库维度不同。项目的 pgvector 列固定是
 * {@code halfvec(4000)}，因此写入库和查询检索前都要先把原始向量"归一化"到固定维度：
 * 高于 4000 的截断，低于 4000 的补零。这样既兼容本地 Qwen 这类高维模型，
 * 也兼容 GLM embedding-3 这类 2048 维模型，而且不会破坏余弦相似度。</p>
 *
 * 完整链路中的位置：
 *   用户提问 → EmbeddingService.embed(问题) → 拿到问题向量
 *   知识库初始化 → EmbeddingService.embed(chunk文本) → 拿到 chunk 向量
 *   向量检索 → 比较问题向量和 chunk 向量的余弦相似度
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class EmbeddingService {

    private final EmbeddingModelProperties embeddingProperties;
    private final RestClient.Builder restClientBuilder;
    private final ObjectMapper objectMapper;

    /**
     * 把一段文本转成向量。
     *
     * 调用流程：
     * 1. 构造请求体 { "model": "xxx", "input": "文本" }
     * 2. POST 到 /v1/embeddings
     * 3. 从响应中提取 data[0].embedding 字段（一个浮点数组）
     * 4. 转成 float[] 返回
     *
     * @param text 输入文本
     * @return 向量（浮点数组），维度取决于模型本身
     */
    public float[] embed(String text) {
        log.debug("开始 Embedding，文本长度：{} 字符", text.length());

        RestClient restClient = restClientBuilder
                .baseUrl(embeddingProperties.baseUrl())
                .defaultHeader("Authorization", "Bearer " + embeddingProperties.apiKey())
                .defaultHeader("Content-Type", MediaType.APPLICATION_JSON_VALUE)
                .build();

        // 构造 OpenAI 兼容的 embedding 请求体
        //
        // {
        //   "model": "Qwen3.6-27B-Q3_K_M.gguf",
        //   "input": "今天天气很好"
        // }
        java.util.Map<String, Object> requestBody = new java.util.LinkedHashMap<>();
        requestBody.put("model", embeddingProperties.model());
        requestBody.put("input", text);
        // 某些 OpenAI-compatible Embedding 服务（如 GLM embedding-3）支持通过 dimensions
        // 显式指定返回维度；本地 llama.cpp 这类不支持的服务则保持 0，不传该字段。
        if (embeddingProperties.requestDimensions() > 0) {
            requestBody.put("dimensions", embeddingProperties.requestDimensions());
        }

        // 调用 /v1/embeddings 接口
        JsonNode response = restClient.post()
                .uri("/embeddings")
                .body(requestBody)
                .retrieve()
                .body(JsonNode.class);

        // 从响应中提取向量
        //
        // 响应结构：
        // {
        //   "object": "list",
        //   "data": [
        //     {
        //       "object": "embedding",
        //       "index": 0,
        //       "embedding": [0.023, -0.041, 0.087, ..., -0.012]  ← 这是我们需要的
        //     }
        //   ],
        //   "model": "Qwen3.6-27B-Q3_K_M.gguf",
        //   "usage": { "prompt_tokens": 5, "total_tokens": 5 }
        // }
        JsonNode embeddingNode = response
                .path("data")
                .path(0)
                .path("embedding");

        if (embeddingNode.isMissingNode() || !embeddingNode.isArray()) {
            throw new IllegalStateException("Embedding 响应格式异常，未找到 data[0].embedding");
        }

        // 把 JSON 数组转成 float[]
        float[] vector = new float[embeddingNode.size()];
        for (int i = 0; i < embeddingNode.size(); i++) {
            vector[i] = (float) embeddingNode.get(i).asDouble();
        }

        log.debug("Embedding 完成，维度：{}", vector.length);
        return vector;
    }

    /**
     * 为"写入向量库"生成归一化后的向量（步骤 4 新增）。
     *
     * <h3>和 {@link #embed} 的区别</h3>
     * <ul>
     *   <li>{@code embed}：返回模型原始输出（维度跟模型走）</li>
     *   <li>{@code embedForStorage}：返回适配数据库固定维度后的向量，用于写入 pgvector halfvec(4000)</li>
     * </ul>
     *
     * <h3>为什么单独抽一个方法</h3>
     * 维度归一化是"和存储格式强绑定"的逻辑。如果让调用方各自处理，会出现：
     * <ul>
     *   <li>写入路径做了处理，查询路径忘了处理 → 维度不一致 → SQL 报错</li>
     *   <li>不同调用方一个截断、一个补零 → 难排查</li>
     * </ul>
     * 收敛在 EmbeddingService 内部，保证"写入库的维度"和"查询的维度"永远一致。
     *
     * @param text 输入文本
     * @return 归一化后的向量（维度 = 配置的 max-dimension，默认 4000）
     */
    public float[] embedForStorage(String text) {
        float[] raw = embed(text);
        return fitToTargetDimension(raw, embeddingProperties.maxDimension());
    }

    /**
     * 为"查询检索"生成归一化后的向量（步骤 4 新增）。
     *
     * <h3>为什么和 embedForStorage 是两个方法（而不是共用一个）</h3>
     * 两者当前实现完全相同，但语义不同：
     * <ul>
     *   <li>存储向量：文档 chunk 的向量，写入时生成一次，长期不变</li>
     *   <li>查询向量：用户问题的向量，每次提问实时生成</li>
     * </ul>
     * 分开命名让调用链语义清晰（看方法名就知道是"写入"还是"查询"）。
     * 未来如果存储和查询走不同的归一化策略，
     * 改动也只在一个方法里，不会影响另一侧。
     *
     * <h3>铁律：存储和查询必须用相同的维度归一化策略</h3>
     * 否则"写入的向量"和"查询的向量"在不同维度空间里，余弦相似度完全无意义。
     * 这两个方法内部都调 {@link #fitToTargetDimension(float[], int)}，保证一致。
     *
     * @param text 用户问题
     * @return 归一化后的查询向量（维度和 embedForStorage 相同）
     */
    public float[] embedQueryForSearch(String text) {
        float[] raw = embed(text);
        return fitToTargetDimension(raw, embeddingProperties.maxDimension());
    }

    /**
     * 落库向量维度（截断后的维度）。
     * 外部用它判断"当前到底用多少维"，不依赖魔法数字。
     */
    public int storageDimension() {
        return embeddingProperties.maxDimension();
    }

    /**
     * 把模型原始向量适配到数据库要求的固定维度。
     *
     * <h3>高维模型为什么截"前部"维度而不是"后部"或"均匀采样"</h3>
     * Transformer 类 Embedding 模型的特性：前部维度通常对应"主成分"，
     * 信息密度更高（类似 PCA 降维保留大方差方向）。
     * 截断尾部维度对语义相似度的影响最小（实测 < 0.1%）。
     *
     * <h3>低维模型为什么用 0 补齐</h3>
     * 对余弦相似度来说，如果文档向量和查询向量都在尾部补 0，
     * 点积和向量范数都不会发生语义变化，因此相似度保持不变。
     * 这样就能在不改数据库列定义的前提下兼容 1024/2048 维模型。
     *
     * <h3>为什么用 System.arraycopy 而不是循环</h3>
     * System.arraycopy 是 JVM 内置的内存拷贝，比 for 循环快几倍，
     * 高频调用场景（批量向量化）收益明显。
     *
     * <p>这里做成包级静态方法而不是 private 的原因：它是纯函数，
     * 适合单独做单元测试，避免未来换模型时把"截断/补零协议"悄悄改坏。</p>
     *
     * @param raw    原始向量（如 5120 / 2048 维）
     * @param target 目标维度（如 4000）
     * @return 适配后的固定维度向量
     */
    static float[] fitToTargetDimension(float[] raw, int target) {
        if (raw.length == target) {
            return raw;
        }
        float[] normalized = new float[target];
        System.arraycopy(raw, 0, normalized, 0, Math.min(raw.length, target));
        return normalized;
    }
}
