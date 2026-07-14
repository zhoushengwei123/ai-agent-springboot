package com.example.aiagent.customer.rag.config;

import jakarta.validation.constraints.Min;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * 客服知识库导入配置。
 *
 * <p>这个类负责承载 {@code customer.rag.importing} 下的文档导入参数，
 * 当前最重要的是 {@link #chunkMaxChars}：它决定 import-text 把 Markdown/纯文本切成多大的
 * {@code cs_knowledge_chunk}。它不负责检索召回数量、不负责 RRF 权重、不负责最终回答上下文长度；
 * 这些运行期检索参数由 {@link CustomerRagRetrievalProperties} 管理。</p>
 *
 * <p>为什么单独设计一个导入配置类，而不是继续在 {@code CustomerKnowledgeRagService}
 * 里硬编码 650 字符：本地 embedding 服务、生产 embedding 服务、中文/英文文档的 token 密度都不同。
 * 硬编码会导致“开发机能导入，另一台机器导入失败”或“导入成功但 chunk 太粗，检索命中后仍回答资料不足”。
 * 配置化后可以在不改代码的情况下根据模型输入上限调整切片粒度。</p>
 */
@Validated
@ConfigurationProperties(prefix = "customer.rag.importing")
public class CustomerRagImportProperties {

    /**
     * 单个导入 chunk 的最大字符数。
     *
     * <p>这个值按“字符数”控制，而不是按 token 控制，因为当前项目没有单独接 tokenizer。
     * 对中文售后政策这类文本，220 个汉字通常会落在本地 embedding 服务的安全输入范围内；
     * 如果换成支持更长输入的 embedding 服务，可以在 application.yml 中调大。</p>
     */
    @Min(value = 80, message = "customer.rag.importing.chunk-max-chars 不能小于 80")
    private int chunkMaxChars = 220;

    public int getChunkMaxChars() {
        return chunkMaxChars;
    }

    public void setChunkMaxChars(int chunkMaxChars) {
        this.chunkMaxChars = chunkMaxChars;
    }
}
