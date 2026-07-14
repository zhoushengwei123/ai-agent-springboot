package com.example.aiagent.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.example.aiagent.customer.memory.entity.CsCustomerMemoryEventEmbeddingEntity;
import com.example.aiagent.customer.memory.entity.CsCustomerMemoryEventEntity;
import com.example.aiagent.customer.memory.mapper.CsCustomerMemoryEventEmbeddingMapper;
import com.example.aiagent.customer.memory.mapper.CsCustomerMemoryEventMapper;
import com.example.aiagent.customer.rag.entity.CsKnowledgeChunkEmbeddingEntity;
import com.example.aiagent.customer.rag.entity.CsKnowledgeChunkEntity;
import com.example.aiagent.customer.rag.mapper.CsKnowledgeChunkEmbeddingMapper;
import com.example.aiagent.customer.rag.mapper.CsKnowledgeChunkMapper;
import com.example.aiagent.pgmapper.PgKnowledgeChunkMapper;
import com.example.aiagent.pgmapper.RagChunkEmbeddingMapper;
import com.example.aiagent.pgmapper.RagChunkMapper;
import com.example.aiagent.pgmapper.dto.HalfvecCodec;
import com.example.aiagent.pgmapper.entity.PgKnowledgeChunkEntity;
import com.example.aiagent.pgmapper.entity.RagChunkEmbeddingEntity;
import com.example.aiagent.pgmapper.entity.RagChunkEntity;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.ApplicationContext;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Embedding 全量回填 Runner。
 *
 * <p><b>用途</b>：当项目从一个 Embedding 模型切换到另一个模型时，
 * 已经存在的向量数据不能继续直接混用。这个 Runner 负责把“当前已经向量化过的数据”
 * 重新生成一遍，写成新的模型版本。</p>
 *
 * <p><b>为什么做成 ApplicationRunner 而不是普通接口</b>：</p>
 * <ul>
 *   <li>这是一次性运维任务，不是日常业务 API。</li>
 *   <li>直接复用项目现有的 {@link EmbeddingService} 和各类 Mapper，避免再造一套脚本协议。</li>
 *   <li>通过 {@code app.embedding-backfill.enabled=true} 显式开启，默认完全不运行，不影响正常启动。</li>
 * </ul>
 *
 * <p><b>本 Runner 的边界</b>：</p>
 * <ul>
 *   <li>只处理“当前已经有向量数据”的记录，不扩大向量覆盖范围。</li>
 *   <li>旧模型版本的向量行不会物理删除；新模型版本会以新的 {@code embedding_model} 写入，
 *       查询配置切到新模型后，系统就会自动读取新向量。</li>
 *   <li>对旧 {@code knowledge_chunk.embedding} 这种“向量直接存在主表里”的老结构，只能原地覆盖。</li>
 * </ul>
 */
@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = "app.embedding-backfill.enabled", havingValue = "true")
public class EmbeddingBackfillRunner implements ApplicationRunner {

    private final EmbeddingService embeddingService;
    private final PgKnowledgeChunkMapper pgKnowledgeChunkMapper;
    private final RagChunkMapper ragChunkMapper;
    private final RagChunkEmbeddingMapper ragChunkEmbeddingMapper;
    private final CsKnowledgeChunkMapper csKnowledgeChunkMapper;
    private final CsKnowledgeChunkEmbeddingMapper csKnowledgeChunkEmbeddingMapper;
    private final CsCustomerMemoryEventMapper csCustomerMemoryEventMapper;
    private final CsCustomerMemoryEventEmbeddingMapper csCustomerMemoryEventEmbeddingMapper;
    private final ApplicationContext applicationContext;

    @Override
    public void run(ApplicationArguments args) {
        String targetModel = resolveTargetModel();
        log.info("Embedding 回填开始：targetModel={}, storageDimension={}",
                targetModel, embeddingService.storageDimension());

        BackfillStats stats = new BackfillStats();
        backfillLegacyKnowledgeChunks(stats);
        backfillRagChunkEmbeddings(targetModel, stats);
        backfillCustomerKnowledgeEmbeddings(targetModel, stats);
        backfillCustomerMemoryEmbeddings(targetModel, stats);

        log.info("Embedding 回填完成：legacyKnowledge={}, ragChunks={}, customerKnowledge={}, customerMemory={}, total={}",
                stats.legacyKnowledgeCount,
                stats.ragChunkCount,
                stats.customerKnowledgeCount,
                stats.customerMemoryCount,
                stats.total());

        if (isExitOnFinish(args)) {
            int code = org.springframework.boot.SpringApplication.exit(applicationContext, () -> 0);
            System.exit(code);
        }
    }

    /**
     * 旧学习版知识库：向量直接存在 {@code knowledge_chunk.embedding} 主表列里。
     *
     * <p>这套结构没有 {@code embedding_model} 字段，因此切模型时只能原地覆盖。</p>
     */
    @Transactional
    void backfillLegacyKnowledgeChunks(BackfillStats stats) {
        List<PgKnowledgeChunkEntity> chunks = pgKnowledgeChunkMapper.selectList(
                new LambdaQueryWrapper<PgKnowledgeChunkEntity>()
                        .isNotNull(PgKnowledgeChunkEntity::getEmbedding)
                        .orderByAsc(PgKnowledgeChunkEntity::getId)
        );
        log.info("开始回填 knowledge_chunk：rows={}", chunks.size());

        for (int i = 0; i < chunks.size(); i++) {
            PgKnowledgeChunkEntity chunk = chunks.get(i);
            float[] vector = embeddingService.embedForStorage(chunk.getContent());
            pgKnowledgeChunkMapper.updateEmbedding(chunk.getId(), HalfvecCodec.encode(vector));
            stats.legacyKnowledgeCount++;
            logProgress("knowledge_chunk", i + 1, chunks.size(), chunk.getId());
        }
    }

    /**
     * JTB/RAG 补强版：向量存放在 {@code rag_chunk_embedding}，按 {@code embedding_model} 区分版本。
     *
     * <p>做法是“读出曾经被向量化过的 chunk_id 集合”，然后用新模型重新 upsert 一份同样范围的数据。</p>
     */
    @Transactional
    void backfillRagChunkEmbeddings(String targetModel, BackfillStats stats) {
        List<RagChunkEmbeddingEntity> existing = ragChunkEmbeddingMapper.selectList(
                new LambdaQueryWrapper<RagChunkEmbeddingEntity>().orderByAsc(RagChunkEmbeddingEntity::getChunkId)
        );
        Set<Long> chunkIds = new HashSet<>();
        for (RagChunkEmbeddingEntity row : existing) {
            chunkIds.add(row.getChunkId());
        }
        log.info("开始回填 rag_chunk_embedding：rows={}, uniqueChunks={}", existing.size(), chunkIds.size());

        int index = 0;
        for (Long chunkId : chunkIds) {
            RagChunkEntity chunk = ragChunkMapper.selectById(chunkId);
            if (chunk == null) {
                continue;
            }
            float[] vector = embeddingService.embedForStorage(chunk.getContentText());
            ragChunkEmbeddingMapper.upsertEmbedding(
                    chunkId,
                    targetModel,
                    vector.length,
                    HalfvecCodec.encode(vector)
            );
            stats.ragChunkCount++;
            index++;
            logProgress("rag_chunk_embedding", index, chunkIds.size(), chunkId);
        }
    }

    /**
     * 客服知识库：向量存放在 {@code cs_knowledge_chunk_embedding}，查询时按 {@code tenant_id + embedding_model} 过滤。
     *
     * <p>只回填原先已经进入向量表的 chunk，保持和当前线上覆盖范围一致。</p>
     */
    @Transactional
    void backfillCustomerKnowledgeEmbeddings(String targetModel, BackfillStats stats) {
        List<CsKnowledgeChunkEmbeddingEntity> existing = csKnowledgeChunkEmbeddingMapper.selectList(
                new LambdaQueryWrapper<CsKnowledgeChunkEmbeddingEntity>()
                        .orderByAsc(CsKnowledgeChunkEmbeddingEntity::getTenantId)
                        .orderByAsc(CsKnowledgeChunkEmbeddingEntity::getChunkId)
        );
        Set<String> keys = new HashSet<>();
        for (CsKnowledgeChunkEmbeddingEntity row : existing) {
            keys.add(row.getTenantId() + ":" + row.getChunkId());
        }
        log.info("开始回填 cs_knowledge_chunk_embedding：rows={}, uniqueChunks={}", existing.size(), keys.size());

        int index = 0;
        for (String key : keys) {
            String[] parts = key.split(":");
            Long tenantId = Long.valueOf(parts[0]);
            Long chunkId = Long.valueOf(parts[1]);
            CsKnowledgeChunkEntity chunk = csKnowledgeChunkMapper.selectById(chunkId);
            if (chunk == null) {
                continue;
            }
            float[] vector = embeddingService.embedForStorage(chunk.getContentText());
            csKnowledgeChunkEmbeddingMapper.upsertEmbedding(
                    tenantId,
                    chunkId,
                    targetModel,
                    vector.length,
                    HalfvecCodec.encode(vector)
            );
            stats.customerKnowledgeCount++;
            index++;
            logProgress("cs_knowledge_chunk_embedding", index, keys.size(), chunkId);
        }
    }

    /**
     * 客户长期记忆：向量存放在 {@code cs_customer_memory_embedding}，查询时按 {@code tenant_id + embedding_model} 过滤。
     *
     * <p>长期记忆事件表里保留的是已经脱敏后的 {@code content}，这里必须继续使用它，
     * 不能改用原始 JSON，否则会重新把高敏信息送进向量空间。</p>
     */
    @Transactional
    void backfillCustomerMemoryEmbeddings(String targetModel, BackfillStats stats) {
        List<CsCustomerMemoryEventEmbeddingEntity> existing = csCustomerMemoryEventEmbeddingMapper.selectList(
                new LambdaQueryWrapper<CsCustomerMemoryEventEmbeddingEntity>()
                        .orderByAsc(CsCustomerMemoryEventEmbeddingEntity::getTenantId)
                        .orderByAsc(CsCustomerMemoryEventEmbeddingEntity::getMemoryEventId)
        );
        Set<String> keys = new HashSet<>();
        for (CsCustomerMemoryEventEmbeddingEntity row : existing) {
            keys.add(row.getTenantId() + ":" + row.getMemoryEventId());
        }
        log.info("开始回填 cs_customer_memory_embedding：rows={}, uniqueEvents={}", existing.size(), keys.size());

        int index = 0;
        for (String key : keys) {
            String[] parts = key.split(":");
            Long tenantId = Long.valueOf(parts[0]);
            Long eventId = Long.valueOf(parts[1]);
            CsCustomerMemoryEventEntity event = csCustomerMemoryEventMapper.selectById(eventId);
            if (event == null) {
                continue;
            }
            float[] vector = embeddingService.embedForStorage(event.getContent());
            csCustomerMemoryEventEmbeddingMapper.upsertEmbedding(
                    tenantId,
                    eventId,
                    targetModel,
                    vector.length,
                    HalfvecCodec.encode(vector)
            );
            stats.customerMemoryCount++;
            index++;
            logProgress("cs_customer_memory_embedding", index, keys.size(), eventId);
        }
    }

    private String resolveTargetModel() {
        // 这里直接复用 EmbeddingService 已经绑定好的配置模型名。
        // 统一从 EmbeddingService 走，避免 Runner 和线上检索读取两套不同的 model 配置。
        return applicationContext.getEnvironment().getProperty("llm.embedding.model", "unknown-model");
    }

    private boolean isExitOnFinish(ApplicationArguments args) {
        return applicationContext.getEnvironment()
                .getProperty("app.embedding-backfill.exit-on-finish", Boolean.class, true);
    }

    private void logProgress(String scope, int current, int total, Long id) {
        if (current == total || current == 1 || current % 20 == 0) {
            log.info("回填进度：scope={}, progress={}/{}, currentId={}", scope, current, total, id);
        }
    }

    private static class BackfillStats {
        private int legacyKnowledgeCount;
        private int ragChunkCount;
        private int customerKnowledgeCount;
        private int customerMemoryCount;

        private int total() {
            return legacyKnowledgeCount + ragChunkCount + customerKnowledgeCount + customerMemoryCount;
        }
    }
}
