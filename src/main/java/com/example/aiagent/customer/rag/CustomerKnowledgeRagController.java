package com.example.aiagent.customer.rag;

import com.example.aiagent.customer.rag.dto.CreateKnowledgeSpaceRequest;
import com.example.aiagent.customer.rag.dto.CustomerRagChatRequest;
import com.example.aiagent.customer.rag.dto.CustomerRagChatResponse;
import com.example.aiagent.customer.rag.dto.ElasticsearchRebuildRequest;
import com.example.aiagent.customer.rag.dto.ElasticsearchRebuildResponse;
import com.example.aiagent.customer.rag.dto.ImportTextDocumentRequest;
import com.example.aiagent.customer.rag.dto.ImportTextDocumentResponse;
import com.example.aiagent.customer.rag.dto.KnowledgeSpaceResponse;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 客服知识库 RAG 产品化接口。
 *
 * <p>这个 Controller 暴露阶段 3 的三个入口：创建知识空间、导入文本知识文档、基于知识库问答。
 * 它不负责 PDF/Word/OCR 文件上传解析，也不负责具体 embedding 或 pgvector SQL；
 * 这些都放在 {@link CustomerKnowledgeRagService} 和 Mapper 中。</p>
 *
 * <p>为什么路径使用 {@code /api/v1/cs/rag}：
 * 这是客服产品化接口，和旧学习接口 {@code /api/rag}、JTB debug 接口区分开。
 * 后续电商售后、政务政策、SaaS 排障都会调用这组客服知识库能力。</p>
 */
@RestController
@RequiredArgsConstructor
@RequestMapping(value = "/api/v1/cs/rag", produces = MediaType.APPLICATION_JSON_VALUE + ";charset=UTF-8")
public class CustomerKnowledgeRagController {

    private final CustomerKnowledgeRagService ragService;
    private final CustomerKnowledgeElasticsearchIndexService elasticsearchIndexService;

    /**
     * 创建知识空间。
     *
     * <p>Apifox 示例：
     * POST http://localhost:8081/api/v1/cs/rag/spaces</p>
     *
     * <pre>{@code
     * {
     *   "tenantId": 1,
     *   "spaceCode": "RETAIL_POLICY",
     *   "spaceName": "电商售后政策库",
     *   "spaceType": "POLICY"
     * }
     * }</pre>
     */
    @PostMapping(value = "/spaces", consumes = MediaType.APPLICATION_JSON_VALUE)
    public KnowledgeSpaceResponse createSpace(@Valid @RequestBody CreateKnowledgeSpaceRequest request) {
        // 第 1 步：接收并校验创建知识空间请求。
        // request 是 Spring 从 HTTP JSON body 反序列化出的 DTO；
        // @Valid 已经保证 tenantId、spaceCode、spaceName、spaceType 不为空。
        CreateKnowledgeSpaceRequest command = request;

        // 第 2 步：把创建命令交给 Service。
        // Controller 不直接操作 cs_knowledge_space 表，因为“同编码空间是否复用”“租户是否存在”
        // 都属于业务规则，应集中在 CustomerKnowledgeRagService 中。
        KnowledgeSpaceResponse response = ragService.createKnowledgeSpace(command);

        // 第 3 步：返回知识空间响应。
        // response.id 就是后续导入文档和 RAG 问答要传的 knowledgeSpaceId；
        // response.spaceStatus 用于确认这个空间当前是否可被检索。
        return response;
    }

    /**
     * 导入文本知识文档并生成 active 版本。
     *
     * <p>Apifox 示例：
     * POST http://localhost:8081/api/v1/cs/rag/documents/import-text</p>
     *
     * <pre>{@code
     * {
     *   "tenantId": 1,
     *   "knowledgeSpaceId": 1,
     *   "documentKey": "after-sale-policy-2026",
     *   "title": "2026 售后政策",
     *   "sourceType": "TEXT",
     *   "sourceUri": "inline:text",
     *   "content": "七天无理由退货政策...",
     *   "activate": true
     * }
     * }</pre>
     */
    @PostMapping(value = "/documents/import-text", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ImportTextDocumentResponse importTextDocument(@Valid @RequestBody ImportTextDocumentRequest request) {
        // 第 1 步：接收并校验文本文档导入请求。
        // request.content 是已经解析好的知识正文；
        // 本阶段不在 Controller 里处理 MultipartFile、PDF、Word 或 OCR JSON，避免把文件解析逻辑和 RAG 版本逻辑混在一起。
        ImportTextDocumentRequest command = request;

        // 第 2 步：调用 Service 完成导入。
        // importTextDocument 会创建或复用 document，新增 document_version，
        // 切分 chunk，生成 embedding，写入 pgvector，并在 activate=true 时切换 active version。
        ImportTextDocumentResponse response = ragService.importTextDocument(command);

        // 第 3 步：返回导入结果。
        // response.documentVersionId 用于确认本次生成的是哪个版本；
        // response.chunkCount / embeddingCount 用于判断切片和向量化是否完整成功；
        // response.versionStatus 用于确认是否已经 ACTIVE。
        return response;
    }

    /**
     * 重建客服知识库 Elasticsearch 索引。
     *
     * <p>Apifox 示例：</p>
     *
     * <pre>{@code
     * 接口：http://localhost:8081/api/v1/cs/rag/elasticsearch/rebuild
     * body：
     * {
     *   "tenantId": 1,
     *   "knowledgeSpaceId": 1
     * }
     * }</pre>
     *
     * <p>调用场景：本地首次启动 ES、IK 插件安装后、ES 索引被删除、文档导入时 ES 不可用。
     * 这个接口以 PostgreSQL 当前 ACTIVE chunk 为事实源重建 ES，不会修改 PG 业务数据。</p>
     */
    @PostMapping(value = "/elasticsearch/rebuild", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ElasticsearchRebuildResponse rebuildElasticsearch(@Valid @RequestBody ElasticsearchRebuildRequest request) {
        // 第 1 步：接收并校验 ES 重建请求。
        // request 是 Spring 从 HTTP body 反序列化出的 DTO；
        // @Valid 已经保证 tenantId 和 knowledgeSpaceId 不为空。
        ElasticsearchRebuildRequest command = request;

        // 第 2 步：调用索引服务重建当前知识空间的 ACTIVE chunk。
        // rebuildKnowledgeSpace 会先确保 ES index/mapping 存在，再从 cs_knowledge_* 表查询 active chunk 写入 ES。
        ElasticsearchRebuildResponse response = elasticsearchIndexService.rebuildKnowledgeSpace(
                command.tenantId(),
                command.knowledgeSpaceId()
        );

        // 第 3 步：返回索引重建结果。
        // indexedCount 表示本次写入 ES 的 chunk 数；indexName 用于确认写入的是哪个索引版本。
        return response;
    }

    /**
     * 基于客服知识库问答。
     *
     * <p>Apifox 示例：
     * POST http://localhost:8081/api/v1/cs/rag/chat</p>
     *
     * <pre>{@code
     * {
     *   "tenantId": 1,
     *   "knowledgeSpaceId": 1,
     *   "conversationId": 3502,
     *   "question": "七天无理由退货需要满足什么条件？",
     *   "topK": 3,
     *   "minSimilarity": 0.45
     * }
     * }</pre>
     *
     * <p>这个接口的硬规则：HIT 必须返回 citations；LOW_CONFIDENCE/NO_HIT 必须返回兜底答案，不能编造。</p>
     */
    @PostMapping(value = "/chat", consumes = MediaType.APPLICATION_JSON_VALUE)
    public CustomerRagChatResponse chat(@Valid @RequestBody CustomerRagChatRequest request) {
        // 第 1 步：接收并校验客服 RAG 问答请求。
        // request.tenantId 和 request.knowledgeSpaceId 决定检索边界；
        // request.conversationId 是可选字段，传了就会把用户消息、AI 回复和 citation 写入会话链路。
        CustomerRagChatRequest command = request;

        // 第 2 步：调用 Service 执行 RAG 问答。
        // chat 会完成：租户/知识空间校验、问题向量化、active chunk 检索、低置信度判断、
        // 检索日志写入、保守答案生成，以及可选的 AI 消息和 citation 入库。
        CustomerRagChatResponse response = ragService.chat(command);

        // 第 3 步：返回 RAG 问答结果。
        // response.hitStatus 用于判断是 HIT、LOW_CONFIDENCE 还是 NO_HIT；
        // response.citations 是本阶段的硬性要求：只要 HIT，就必须能看到引用来源；
        // response.retrievedChunks 用于调试召回是否正确。
        return response;
    }
}
