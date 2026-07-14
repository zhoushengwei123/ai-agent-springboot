package com.example.aiagent.springai.rag;

import com.example.aiagent.dto.SearchResult;
import com.example.aiagent.service.VectorSearchService;
import org.springframework.ai.document.Document;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.ai.vectorstore.filter.Filter;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;

/**
 * 把项目现有 pgvector 检索能力适配成 Spring AI {@link VectorStore}。
 *
 * <p>职责边界：
 * <ul>
 *   <li>只负责"读路径"：把 {@link VectorSearchService#search(String, int)} 的结果转成
 *       Spring AI 标准 {@link Document}；</li>
 *   <li>不负责写入：本项目的文档上传、切分、embedding、halfvec 写库已经由
 *       {@code KnowledgeUploadService} 等手写链路完成；</li>
 *   <li>不改变现有表结构：继续复用 pgvector halfvec + HNSW 索引。</li>
 * </ul>
 *
 * <p>为什么不直接用官方 PgVectorStore：
 * 官方 PgVectorStore 更适合从零建 Spring AI 标准表。本项目已经在前置阶段实现了
 * 企业化知识库表、文档管理、HNSW 参数和 trace。直接替换会引入一次数据迁移，
 * 不利于本阶段聚焦"Advisor 如何接管 RAG 编排"。先做适配器是更稳的迁移路径。
 */
@Component
public class SpringAiPgVectorStoreAdapter implements VectorStore {

    /**
     * 现有 pgvector 检索服务。
     *
     * <p>它内部完成：问题 embedding、halfvec 编码、HNSW 召回、相似度阈值过滤、topK。
     * 适配器不重复实现这些逻辑，只做类型转换。
     */
    private final VectorSearchService vectorSearchService;

    public SpringAiPgVectorStoreAdapter(VectorSearchService vectorSearchService) {
        this.vectorSearchService = vectorSearchService;
    }

    /**
     * Spring AI VectorStore 的相似度检索入口。
     *
     * @param request Spring AI 标准检索请求，使用 query/topK 两个字段
     * @return Spring AI 标准 Document 列表，metadata 中保留 chunkId/source/chunkIndex/score
     */
    @Override
    public List<Document> similaritySearch(SearchRequest request) {
        List<SearchResult> results = vectorSearchService.search(request.getQuery(), request.getTopK());
        return results.stream()
                .map(this::toDocument)
                .toList();
    }

    /**
     * 写入不在本适配器职责内。
     *
     * <p>这里明确抛异常，而不是静默忽略，是为了防止后续有人误以为
     * {@code vectorStore.add(...)} 会写入知识库。生产代码里，静默失败比显式失败更危险。
     */
    @Override
    public void add(List<Document> documents) {
        throw new UnsupportedOperationException("本项目的 VectorStore 适配器只负责查询，写入请走 KnowledgeUploadService");
    }

    /**
     * 删除不在本适配器职责内。
     */
    @Override
    public void delete(List<String> idList) {
        throw new UnsupportedOperationException("本项目的 VectorStore 适配器只负责查询，删除请走 KnowledgeManagementService");
    }

    /**
     * 条件删除不在本适配器职责内。
     */
    @Override
    public void delete(Filter.Expression filterExpression) {
        throw new UnsupportedOperationException("本项目的 VectorStore 适配器只负责查询，删除请走 KnowledgeManagementService");
    }

    /**
     * 暴露一个更具体的名字，便于日志、调试和面试说明。
     */
    @Override
    public String getName() {
        return "existing-pgvector-halfvec-hnsw-adapter";
    }

    /**
     * 把项目内部 SearchResult 转成 Spring AI Document。
     *
     * <p>Document.text 存 chunk 原文；metadata 存来源和分数。
     * 这样后续如果要切换到 QuestionAnswerAdvisor，也能复用相同的 Document 结构。
     */
    private Document toDocument(SearchResult result) {
        return new Document(
                String.valueOf(result.getChunkId()),
                result.getContent(),
                Map.of(
                        "chunkId", result.getChunkId(),
                        "source", result.getSource(),
                        "chunkIndex", result.getChunkIndex(),
                        "score", result.getSimilarity()
                )
        );
    }
}
