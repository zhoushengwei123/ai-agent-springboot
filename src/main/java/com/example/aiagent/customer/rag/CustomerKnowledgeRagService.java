package com.example.aiagent.customer.rag;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.example.aiagent.config.EmbeddingModelProperties;
import com.example.aiagent.customer.entity.CsConversationEntity;
import com.example.aiagent.customer.entity.CsMessageEntity;
import com.example.aiagent.customer.mapper.CsConversationMapper;
import com.example.aiagent.customer.mapper.CsMessageMapper;
import com.example.aiagent.customer.mapper.CsTenantMapper;
import com.example.aiagent.customer.rag.config.CustomerRagImportProperties;
import com.example.aiagent.customer.rag.dto.CreateKnowledgeSpaceRequest;
import com.example.aiagent.customer.rag.dto.CustomerRagChatRequest;
import com.example.aiagent.customer.rag.dto.CustomerRagChatResponse;
import com.example.aiagent.customer.rag.dto.ImportTextDocumentRequest;
import com.example.aiagent.customer.rag.dto.ImportTextDocumentResponse;
import com.example.aiagent.customer.rag.dto.KnowledgeSpaceResponse;
import com.example.aiagent.customer.rag.dto.retrieval.CustomerKnowledgeRecallCandidate;
import com.example.aiagent.customer.rag.dto.retrieval.CustomerKnowledgeRetrievalResult;
import com.example.aiagent.customer.rag.entity.CsKnowledgeChunkEntity;
import com.example.aiagent.customer.rag.entity.CsKnowledgeDocumentEntity;
import com.example.aiagent.customer.rag.entity.CsKnowledgeDocumentVersionEntity;
import com.example.aiagent.customer.rag.entity.CsKnowledgeRetrievalLogEntity;
import com.example.aiagent.customer.rag.entity.CsKnowledgeSpaceEntity;
import com.example.aiagent.customer.rag.entity.CsMessageCitationEntity;
import com.example.aiagent.customer.rag.mapper.CsKnowledgeChunkEmbeddingMapper;
import com.example.aiagent.customer.rag.mapper.CsKnowledgeChunkMapper;
import com.example.aiagent.customer.rag.mapper.CsKnowledgeDocumentMapper;
import com.example.aiagent.customer.rag.mapper.CsKnowledgeDocumentVersionMapper;
import com.example.aiagent.customer.rag.mapper.CsKnowledgeRetrievalLogMapper;
import com.example.aiagent.customer.rag.mapper.CsKnowledgeSpaceMapper;
import com.example.aiagent.customer.rag.mapper.CsMessageCitationMapper;
import com.example.aiagent.pgmapper.dto.HalfvecCodec;
import com.example.aiagent.service.EmbeddingService;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 客服知识库 RAG 产品化服务。
 *
 * <p>这个类负责阶段 3 的最小生产闭环：
 * 创建知识空间、导入文本文档版本、生成 chunk 和 embedding、激活版本、执行向量检索问答、
 * 写入检索日志，并在会话问答场景下写入 AI 消息 citation。</p>
 *
 * <p>它不负责 PDF/Word/OCR 文件解析，也不负责调用大模型自由生成答案。
 * 文件解析会在后续接入，但会复用本类的版本、chunk、embedding、active 切换模型；
 * 生成阶段本阶段先采用“基于引用片段的保守答案”，确保找不到资料时绝不编造。</p>
 */
@Service
@RequiredArgsConstructor
public class CustomerKnowledgeRagService {

    private static final String STATUS_ACTIVE = "ACTIVE";
    private static final String STATUS_STAGING = "STAGING";
    private static final String STATUS_ARCHIVED = "ARCHIVED";
    private static final String DOCUMENT_STATUS_ACTIVE = "ACTIVE";
    private static final String DOCUMENT_STATUS_PROCESSING = "PROCESSING";
    private static final String SOURCE_INLINE_TEXT = "inline:text";
    private static final String PARSER_NAME_INLINE_TEXT = "INLINE_TEXT";
    private static final String PARSER_VERSION_STAGE_3 = "stage-3-v1";
    private static final String CHUNK_TYPE_POLICY_CLAUSE = "policy_clause";
    private static final String MESSAGE_TYPE_TEXT = "TEXT";
    private static final String SENDER_TYPE_CUSTOMER = "CUSTOMER";
    private static final String SENDER_TYPE_AI = "AI";
    private static final String RISK_NONE = "NONE";
    private static final String HIT_STATUS_HIT = "HIT";
    private static final int DEFAULT_TOP_K = 3;
    private static final int MAX_TOP_K = 8;
    private static final double DEFAULT_MIN_SIMILARITY = 0.7;

    private final CsTenantMapper tenantMapper;
    private final CsConversationMapper conversationMapper;
    private final CsMessageMapper messageMapper;
    private final CsKnowledgeSpaceMapper spaceMapper;
    private final CsKnowledgeDocumentMapper documentMapper;
    private final CsKnowledgeDocumentVersionMapper versionMapper;
    private final CsKnowledgeChunkMapper chunkMapper;
    private final CsKnowledgeChunkEmbeddingMapper embeddingMapper;
    private final CsKnowledgeRetrievalLogMapper retrievalLogMapper;
    private final CsMessageCitationMapper citationMapper;
    private final EmbeddingService embeddingService;
    private final EmbeddingModelProperties embeddingProperties;
    private final CustomerRagImportProperties importProperties;
    private final CustomerKnowledgeHybridRetrievalService hybridRetrievalService;
    private final CustomerKnowledgeRagAnswerService answerService;
    private final CustomerKnowledgeElasticsearchIndexService elasticsearchIndexService;
    private final ObjectMapper objectMapper;

    /**
     * 创建知识空间。
     *
     * <p>调用时机：导入客服知识文档前调用。
     * request.tenantId 表示租户；spaceCode 是租户内唯一编码；spaceName 是展示名称；spaceType 是知识库类型。
     * 返回值是创建后的空间响应。
     * 关键副作用：插入 {@code cs_knowledge_space}，如果同租户同编码已存在则直接返回已有空间。</p>
     */
    @Transactional
    public KnowledgeSpaceResponse createKnowledgeSpace(CreateKnowledgeSpaceRequest request) {
        requireTenantExists(request.tenantId());
        CsKnowledgeSpaceEntity existing = findSpaceByCode(request.tenantId(), request.spaceCode());
        if (existing != null) {
            return toSpaceResponse(existing);
        }

        LocalDateTime now = LocalDateTime.now();
        CsKnowledgeSpaceEntity space = new CsKnowledgeSpaceEntity();
        space.setTenantId(request.tenantId());
        space.setSpaceCode(normalizeUpper(request.spaceCode()));
        space.setSpaceName(request.spaceName());
        space.setSpaceType(normalizeUpper(request.spaceType()));
        space.setSpaceStatus(STATUS_ACTIVE);
        space.setDefaultLocale("zh-CN");
        space.setMetadata("{}");
        space.setCreatedAt(now);
        space.setUpdatedAt(now);
        spaceMapper.insert(space);
        return toSpaceResponse(space);
    }

    /**
     * 导入一份文本知识文档，生成新版本、chunk 和 embedding。
     *
     * <p>调用时机：客服知识库上传已解析文本、Markdown 或运营后台维护政策条款时调用。
     * request 包含租户、知识空间、文档 key、标题、来源、正文和是否激活。
     * 返回值包含文档 ID、版本 ID、chunk 数和 embedding 数。
     * 关键副作用：会写入 {@code cs_knowledge_document/version/chunk/chunk_embedding}，
     * 如果 activate=true，还会把新版本切换为 ACTIVE 并归档旧版本。</p>
     */
    @Transactional
    public ImportTextDocumentResponse importTextDocument(ImportTextDocumentRequest request) {
        // 第 1 步：校验租户是否存在。
        // request.tenantId 来自 HTTP body，是客服知识库所有表的多租户隔离边界；
        // 如果租户不存在，后续不能继续创建知识空间、文档、版本、chunk 或 embedding。
        requireTenantExists(request.tenantId());

        // 第 2 步：校验知识空间是否存在且属于当前租户，并且状态必须是 ACTIVE。
        // knowledgeSpaceId 决定这份文档要进入哪个知识库，例如电商售后政策库或政务政策库；
        // 如果知识空间不是 ACTIVE，导入后也不应该被线上检索使用。
        CsKnowledgeSpaceEntity space = requireActiveSpace(request.tenantId(), request.knowledgeSpaceId());

        // 第 3 步：计算整份原文的 sourceHash。
        // sourceHash 用来标识“这次导入的源内容是否变化”，粒度是整份文档；
        // 后面的 chunk.contentHash 则是每个切片自己的 hash，两个 hash 的职责不同。
        String sourceHash = sha256(request.content());

        // 第 4 步：按 documentKey 查找或创建文档主记录。
        // documentKey 是租户 + 知识空间内的稳定文档标识，例如 after-sale-policy-2026；
        // 同一个 documentKey 多次导入时，不新建 document，只新增 document_version。
        CsKnowledgeDocumentEntity document = findOrCreateDocument(request, space, sourceHash);

        // 第 5 步：计算当前文档的下一个版本号。
        // 版本号按同一个 document 自增；这样文档更新时可以保留 v1/v2/v3，
        // 线上只通过 document.activeVersionId 指向当前生效版本。
        int nextVersionNo = nextVersionNo(request.tenantId(), document.getId());

        // 第 6 步：创建本次导入的 STAGING 版本实体。
        // 先进入 STAGING 是生产 RAG 的关键设计：chunk 和 embedding 全部生成成功后，才允许切换 ACTIVE。
        LocalDateTime now = LocalDateTime.now();

        // 第 7 步：实例化文档版本对象。
        // version 对应 cs_knowledge_document_version，一次导入就是一个版本。
        CsKnowledgeDocumentVersionEntity version = new CsKnowledgeDocumentVersionEntity();

        // 第 8 步：写入租户 ID。
        // 后续版本查询、激活、归档都必须带 tenantId，不能只靠 documentId。
        version.setTenantId(request.tenantId());

        // 第 9 步：关联文档主表 ID。
        // 一个 document 可以有多个 version，但一个 version 只能属于一个 document。
        version.setDocumentId(document.getId());

        // 第 10 步：写入版本号。
        // nextVersionNo 来自数据库中当前最大版本号 + 1。
        version.setVersionNo(nextVersionNo);

        // 第 11 步：保存整份源文档 hash。
        // 这个字段用于判断源文档整体是否变化，也方便后续做版本 diff 和审计。
        version.setSourceHash(sourceHash);

        // 第 12 步：记录解析器名称。
        // 当前接口是 import-text，说明上游已经给了纯文本，所以解析器固定为 INLINE_TEXT。
        version.setParserName(PARSER_NAME_INLINE_TEXT);

        // 第 13 步：记录解析器版本。
        // 解析器版本变化会影响切片结果，记录下来方便后续排查“为什么同一文档切片变了”。
        version.setParserVersion(PARSER_VERSION_STAGE_3);

        // 第 14 步：版本初始状态必须是 STAGING。
        // 不能刚插入就 ACTIVE，否则 embedding 还没写完时线上检索可能读到半成品。
        version.setVersionStatus(STATUS_STAGING);

        // 第 15 步：初始化 chunkCount。
        // 此时还没有执行切片，所以先写 0，切片完成后再回填真实数量。
        version.setChunkCount(0);

        // 第 16 步：初始化 embeddingCount。
        // embedding 生成是逐 chunk 执行的，后面每成功写入一次向量就累计一次。
        version.setEmbeddingCount(0);

        // 第 17 步：记录创建时间。
        // 这个时间代表版本记录产生时间，不代表版本正式生效时间；正式生效时间是 activatedAt。
        version.setCreatedAt(now);

        // 第 18 步：记录更新时间。
        // 后续回填 chunkCount / embeddingCount / ACTIVE 状态时会再次更新。
        version.setUpdatedAt(now);

        // 第 19 步：先插入版本记录。
        // chunk 表有 document_version_id 外键语义，所以必须先拿到 version.id，再插入 chunk。
        versionMapper.insert(version);

        // 第 20 步：把正文切成可检索 chunk。
        // 当前规则不是 layout-aware 切片，而是纯文本切片：
        // 第 20.1 步：从 customer.rag.importing.chunk-max-chars 读取导入切片上限。
        // 这里不能硬编码，因为 embedding 服务通常按 token 有输入上限；
        // 如果 chunk 过大，导入阶段会在 embedForStorage 失败，导致整份文档事务回滚。
        int chunkMaxChars = importProperties.getChunkMaxChars();

        // 第 20.2 步：把正文切成可检索 chunk。
        // 当前规则不是 layout-aware 切片，而是纯文本切片：
        // 先按空行拆成段落，再在不超过 chunkMaxChars 的前提下合并相邻段落；
        // 如果单个段落超过 chunkMaxChars，就调用 splitLongParagraph 做固定长度硬切。
        List<String> chunks = splitText(request.content(), chunkMaxChars);

        // 第 21 步：初始化成功生成 embedding 的计数器。
        // 这个值最终会写回 document_version.embedding_count，用于判断导入是否完整。
        int embeddingCount = 0;

        // 第 22 步：按切片顺序逐个处理 chunk。
        // i 是当前 chunk 在本版本中的顺序号，会参与 stableChunkKey、sectionNo、sectionTitle 的生成。
        for (int i = 0; i < chunks.size(); i++) {
            // 第 23 步：取出当前 chunk 文本。
            // text 是真正要写入 cs_knowledge_chunk.content_text，并用于生成 embedding 的内容。
            String text = chunks.get(i);

            // 第 24 步：把 chunk 文本包装成数据库实体。
            // buildChunk 会写入 stableChunkKey、chunkType、section 信息、contentHash、STAGING 状态等元数据。
            CsKnowledgeChunkEntity chunk = buildChunk(request, document, version, text, i);

            // 第 25 步：先插入 chunk 主表。
            // embedding 表需要 chunk_id 作为外键，所以必须先让数据库生成 chunk.id。
            chunkMapper.insert(chunk);

            // 第 26 步：对当前 chunk 生成落库向量。
            // embedForStorage 会调用项目统一的 EmbeddingService，并按 pgvector halfvec 存储要求处理维度。
            float[] vector = embeddingService.embedForStorage(text);

            // 第 27 步：把当前 chunk 的向量写入 cs_knowledge_chunk_embedding。
            // upsertEmbedding 使用自定义 SQL，因为 PostgreSQL halfvec 需要在 SQL 中执行 ::halfvec 类型转换；
            // 同一 tenantId + chunkId + embeddingModel 重复写入时会覆盖旧向量，避免重复数据。
            embeddingMapper.upsertEmbedding(
                    // tenantId 是向量表的租户隔离字段，必须和 chunk 主表保持一致。
                    request.tenantId(),
                    // chunk.getId() 是刚插入 chunk 后由 MyBatis-Plus 回填的数据库主键。
                    chunk.getId(),
                    // embeddingProperties.model() 记录当前使用的向量模型，方便未来多模型共存。
                    embeddingProperties.model(),
                    // vector.length 记录实际向量维度，便于排查模型变更导致的维度不一致。
                    vector.length,
                    // HalfvecCodec.encode(vector) 把 float[] 转成 pgvector 可接收的文本格式，例如 [0.1,-0.2]。
                    HalfvecCodec.encode(vector)
            );

            // 第 28 步：累计成功写入 embedding 的数量。
            // 如果前面任意一步失败，事务会回滚，不会出现 chunkCount 和 embeddingCount 假成功。
            embeddingCount++;
        }

        // 第 29 步：把本版本真实 chunk 数回填到版本表。
        // 这个数量来自 splitText 的结果，用于运营后台和调试时确认切片是否符合预期。
        version.setChunkCount(chunks.size());

        // 第 30 步：把本版本真实 embedding 数回填到版本表。
        // 正常情况下 embeddingCount 应该等于 chunks.size()；不一致说明向量生成或写入存在问题。
        version.setEmbeddingCount(embeddingCount);

        // 第 31 步：更新版本记录的更新时间。
        // 这里表示版本的 chunk/embedding 生成结果已经写回。
        version.setUpdatedAt(LocalDateTime.now());

        // 第 32 步：保存版本统计结果。
        // 这一步之后，document_version 已能反映本次导入产生了多少 chunk 和 embedding。
        versionMapper.updateById(version);

        // 第 33 步：决定是否立即激活。
        // activate 为空时默认 true，方便 Apifox 和后台导入直接生成线上可检索版本；
        // 如果传 false，则版本保持 STAGING，适合人工审核后再单独激活。
        boolean activate = request.activate() == null || request.activate();

        // 第 34 步：如果需要激活，则切换 active version。
        // activateVersion 会归档旧 ACTIVE 版本、禁用旧 ACTIVE chunk、激活新版本和新 chunk。
        if (activate) {
            activateVersion(request.tenantId(), document, version);

            // 第 35 步：激活成功后同步 Elasticsearch 关键词索引。
            // PostgreSQL 是事实源，ES 是可重建索引；因此这里同步失败只记录 metadata 风险，不回滚导入事务。
            // 否则本地 ES 未启动时，用户连文档导入和向量检索都无法验证。
            try {
                elasticsearchIndexService.syncActiveDocument(request.tenantId(), document.getId());
            } catch (Exception exception) {
                // 第 36 步：吞掉 ES 同步异常，让 PG 导入继续成功。
                // 后续可以调用 /api/v1/cs/rag/elasticsearch/rebuild 手动重建索引。
                document.setMetadata(toJson(Map.of(
                        "latestSourceHash", sourceHash,
                        "elasticsearchSyncStatus", "FAILED",
                        "elasticsearchSyncError", truncate(exception.getMessage(), 300)
                )));
                document.setUpdatedAt(LocalDateTime.now());
                documentMapper.updateById(document);
            }
        }

        // 第 37 步：组装导入响应。
        // 响应里返回 documentId、versionId、chunkCount、embeddingCount、versionStatus，
        // 调试时可以直接判断“版本是否创建、切片是否完成、向量是否生成、是否已激活”。
        return new ImportTextDocumentResponse(
                request.tenantId(),
                space.getId(),
                document.getId(),
                version.getId(),
                version.getVersionNo(),
                sourceHash,
                version.getChunkCount(),
                version.getEmbeddingCount(),
                version.getVersionStatus(),
                activate
        );
    }

    /**
     * 执行客服知识库问答。
     *
     * <p>调用时机：用户问题已完成意图识别，需要基于知识库回答时调用。
     * request 包含租户、知识空间、可选会话 ID、问题、topK、相似度阈值和 chunk 类型过滤。
     * 返回值包含回答、命中状态、queryId、消息 ID、引用和召回 chunk。
     * 关键副作用：写入检索日志；如果传 conversationId，会写入用户消息、AI 消息和 citation。</p>
     */
    @Transactional
    public CustomerRagChatResponse chat(CustomerRagChatRequest request) {
        // 第 1 步：记录接口开始处理的时间戳。
        // start 后面会用于计算 retrieval_log.latency_ms，方便排查检索慢、embedding 慢或数据库慢。
        long start = System.currentTimeMillis();

        // 第 2 步：校验租户是否存在。
        // request.tenantId 来自 HTTP body，是客服知识库、会话、消息、citation 的统一租户边界。
        requireTenantExists(request.tenantId());

        // 第 3 步：校验知识空间是否存在、属于当前租户且处于 ACTIVE。
        // knowledgeSpaceId 决定本次问答只能检索哪个知识库，例如电商售后政策库；
        // 不允许跨空间检索，否则售后问题可能召回政务政策或 SaaS 排障文档。
        requireActiveSpace(request.tenantId(), request.knowledgeSpaceId());

        // 第 4 步：如果传了 conversationId，就校验会话归属；如果没传，就只做临时问答。
        // 传 conversationId 时，本方法会把用户问题、AI 回答、citation 写入会话链路；
        // 不传 conversationId 时，只返回问答结果和检索明细，不落 cs_message / cs_message_citation。
        CsConversationEntity conversation = requireConversationIfPresent(request.tenantId(), request.conversationId());

        // 第 5 步：初始化用户消息 ID。
        // 默认是 null，表示当前请求不绑定会话；只有 conversation 不为空才会写用户消息。
        Long userMessageId = null;

        // 第 6 步：如果当前 RAG 问答绑定了会话，先把用户问题写入 cs_message。
        // 这样后续 AI 回复和 citation 可以通过 messageId 与真实会话关联，支持会话回放和质检。
        if (conversation != null) {
            userMessageId = insertConversationMessage(
                    // tenantId 写入消息表，保证消息也受多租户隔离。
                    request.tenantId(),
                    // conversation.getId() 是已经校验过租户归属的会话 ID。
                    conversation.getId(),
                    // 用户消息的 senderId 使用 conversation.customerId，表示这条消息来自终端客户。
                    conversation.getCustomerId(),
                    // senderType=CUSTOMER，后续前端和质检可以区分用户消息与 AI 消息。
                    SENDER_TYPE_CUSTOMER,
                    // request.question 是 HTTP body 里的用户问题，也是后续向量检索的输入。
                    request.question(),
                    // false 表示这条消息不是 LLM 生成，而是用户原始输入。
                    false
            );
        }

        // 第 7 步：规范化 topK。
        // 如果调用方不传或传非法值，使用默认 3；如果传得过大，限制到 MAX_TOP_K=8，防止一次召回过多。
        int topK = normalizeTopK(request.topK());

        // 第 8 步：规范化最小相似度阈值。
        // minSimilarity 控制“低置信度不编造”的边界，低于阈值的召回不会进入答案和 citation。
        double minSimilarity = normalizeMinSimilarity(request.minSimilarity());

        // 第 9 步：生成本次检索的 queryId。
        // queryId 会写入 retrieval_log 和 citation，便于把一次问答的召回、答案、引用串起来排查。
        String queryId = "cs-rag-" + UUID.randomUUID();

        // 第 10 步：执行增强版混合检索。
        // hybridRetrievalService 会完成：
        //   1. pgvector 语义召回；
        //   2. Elasticsearch + IK 中文关键词召回；
        //   3. Weighted RRF 去重融合；
        //   4. 复用 RerankService 精排；
        //   5. 返回完整 trace。
        // 这里不再直接调用 embeddingMapper，是为了让未来 agent/chat 能复用同一套 Java Service。
        CustomerKnowledgeRetrievalResult retrievalResult =
                hybridRetrievalService.retrieve(request, topK, minSimilarity);

        // 第 11 步：读取最终命中状态。
        // HIT / LOW_CONFIDENCE / NO_HIT 由混合检索服务根据两路召回、RRF 和 Rerank 结果统一判断。
        String hitStatus = retrievalResult.hitStatus();

        // 第 12 步：保存检索日志。
        // retrieval_log 现在不只记录 chunkId，还会把 vector/keyword/RRF/rerank trace 写入 trace_json。
        // 即使 ES 降级或 Rerank 降级，也能从日志中复盘是哪一步出了问题。
        saveRetrievalLog(
                request,
                queryId,
                userMessageId,
                retrievalResult,
                hitStatus,
                (int) (System.currentTimeMillis() - start),
                topK
        );

        // 第 13 步：基于最终候选生成 grounded answer。
        // answerService 会优先调用 Spring AI ChatClient；本地模型不可用时降级为模板答案。
        // 无论哪种方式，都只使用 finalCandidates 里的引用片段，不能脱离知识库编造。
        String answer = answerService.generateAnswer(
                request.question(),
                retrievalResult.finalCandidates(),
                hitStatus
        );

        // 第 14 步：初始化 AI 消息 ID。
        // 不绑定会话时保持 null；绑定会话时会写入 AI 回复并拿到 messageId。
        Long aiMessageId = null;

        // 第 15 步：如果绑定了会话，则保存 AI 回复。
        // citation 不能无条件保存：只有 HIT 才说明最终候选被答案采用；
        // LOW_CONFIDENCE/NO_HIT 的候选只能留在 trace/retrievedChunks 中用于调试，不能写成“答案引用来源”。
        if (conversation != null) {
            aiMessageId = insertConversationMessage(
                    // tenantId 保证 AI 消息归属当前租户。
                    request.tenantId(),
                    // conversationId 把 AI 回复挂到同一会话下。
                    conversation.getId(),
                    // AI 消息没有真实客户/客服用户 ID，所以 senderId 传 null。
                    null,
                    // senderType=AI，前端和质检可识别这是模型回复。
                    SENDER_TYPE_AI,
                    // answer 是第 15 步生成的保守答案或兜底话术。
                    answer,
                    // true 表示这条消息由系统/AI 生成。
                    true
            );

            // 第 16 步：只有 HIT 才保存 AI 回复引用的知识来源。
            // 低置信度时虽然有候选，但答案是拒答/转人工，并没有真正采用这些资料回答用户。
            if (HIT_STATUS_HIT.equals(hitStatus)) {
                saveCitations(request.tenantId(), request.knowledgeSpaceId(), aiMessageId, queryId, retrievalResult.finalCandidates());
            }
        }

        // 第 17 步：组装并返回 RAG 问答响应。
        // citations 来自 finalCandidates，表示真正被答案采用的来源；
        // retrievedChunks 来自 RRF 候选，展示融合排序后的候选池；
        // trace 展示 vector/keyword/RRF/rerank 全链路，用于调试和面试讲解。
        List<CustomerKnowledgeRecallCandidate> citationCandidates = HIT_STATUS_HIT.equals(hitStatus)
                ? retrievalResult.finalCandidates()
                : List.of();
        return new CustomerRagChatResponse(
                answer,
                hitStatus,
                queryId,
                userMessageId,
                aiMessageId,
                toCitations(citationCandidates),
                toRetrievedChunks(retrievalResult.rrfCandidates()),
                retrievalResult.trace()
        );
    }

    private CsKnowledgeSpaceEntity findSpaceByCode(Long tenantId, String spaceCode) {
        LambdaQueryWrapper<CsKnowledgeSpaceEntity> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(CsKnowledgeSpaceEntity::getTenantId, tenantId);
        wrapper.eq(CsKnowledgeSpaceEntity::getSpaceCode, normalizeUpper(spaceCode));
        wrapper.last("LIMIT 1");
        return spaceMapper.selectOne(wrapper);
    }

    private CsKnowledgeSpaceEntity requireActiveSpace(Long tenantId, Long knowledgeSpaceId) {
        if (knowledgeSpaceId == null) {
            throw new IllegalArgumentException("knowledgeSpaceId 不能为空");
        }
        CsKnowledgeSpaceEntity space = spaceMapper.selectById(knowledgeSpaceId);
        if (space == null || !tenantId.equals(space.getTenantId())) {
            throw new IllegalArgumentException("知识空间不存在或不属于当前租户 knowledgeSpaceId=" + knowledgeSpaceId);
        }
        if (!STATUS_ACTIVE.equals(space.getSpaceStatus())) {
            throw new IllegalStateException("知识空间未启用 knowledgeSpaceId=" + knowledgeSpaceId);
        }
        return space;
    }

    private CsKnowledgeDocumentEntity findOrCreateDocument(ImportTextDocumentRequest request,
                                                           CsKnowledgeSpaceEntity space,
                                                           String sourceHash) {
        LambdaQueryWrapper<CsKnowledgeDocumentEntity> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(CsKnowledgeDocumentEntity::getTenantId, request.tenantId());
        wrapper.eq(CsKnowledgeDocumentEntity::getKnowledgeSpaceId, request.knowledgeSpaceId());
        wrapper.eq(CsKnowledgeDocumentEntity::getDocumentKey, request.documentKey());
        wrapper.last("LIMIT 1");
        CsKnowledgeDocumentEntity existing = documentMapper.selectOne(wrapper);
        if (existing != null) {
            existing.setTitle(request.title());
            existing.setSourceType(normalizeUpper(request.sourceType()));
            existing.setSourceUri(request.sourceUri());
            existing.setDocumentStatus(DOCUMENT_STATUS_PROCESSING);
            existing.setMetadata(toJson(Map.of("latestSourceHash", sourceHash)));
            existing.setUpdatedAt(LocalDateTime.now());
            documentMapper.updateById(existing);
            return existing;
        }

        LocalDateTime now = LocalDateTime.now();
        CsKnowledgeDocumentEntity document = new CsKnowledgeDocumentEntity();
        document.setTenantId(request.tenantId());
        document.setKnowledgeSpaceId(space.getId());
        document.setDocumentKey(request.documentKey());
        document.setTitle(request.title());
        document.setSourceType(normalizeUpper(request.sourceType()));
        document.setSourceUri(request.sourceUri());
        document.setDocumentStatus(DOCUMENT_STATUS_PROCESSING);
        document.setMetadata(toJson(Map.of("latestSourceHash", sourceHash)));
        document.setCreatedAt(now);
        document.setUpdatedAt(now);
        documentMapper.insert(document);
        return document;
    }

    private int nextVersionNo(Long tenantId, Long documentId) {
        Integer maxVersionNo = versionMapper.selectMaxVersionNo(tenantId, documentId);
        return maxVersionNo == null ? 1 : maxVersionNo + 1;
    }

    private CsKnowledgeChunkEntity buildChunk(ImportTextDocumentRequest request,
                                              CsKnowledgeDocumentEntity document,
                                              CsKnowledgeDocumentVersionEntity version,
                                              String text,
                                              int index) {
        // 第 1 步：计算当前 chunk 文本自己的内容 hash。
        // contentHash 的粒度是单个 chunk，用于判断同一个 stableChunkKey 下内容是否变化。
        String contentHash = sha256(text);

        // 第 2 步：记录当前构建时间。
        // createdAt 和 updatedAt 都使用这个时间，表示 chunk 草稿生成时刻。
        LocalDateTime now = LocalDateTime.now();

        // 第 3 步：创建 chunk 实体。
        // 这个实体最终会写入 cs_knowledge_chunk，是 RAG 检索的最小知识单元。
        CsKnowledgeChunkEntity chunk = new CsKnowledgeChunkEntity();

        // 第 4 步：写入租户 ID。
        // 检索 SQL 会同时校验 embedding、chunk、document、version 的 tenant_id。
        chunk.setTenantId(request.tenantId());

        // 第 5 步：关联文档主表。
        // documentId 用于从 chunk 追溯到文档标题、来源和 activeVersionId。
        chunk.setDocumentId(document.getId());

        // 第 6 步：关联本次导入版本。
        // 同一 document 的不同版本会有各自的 chunk 集合。
        chunk.setDocumentVersionId(version.getId());

        // 第 7 步：生成稳定 chunk key。
        // 当前规则是 documentKey + ":chunk:" + 顺序号；它表示“这个文档中的第几个切片”，不包含内容 hash。
        chunk.setStableChunkKey(buildStableChunkKey(request.documentKey(), index));

        // 第 8 步：设置 chunk 类型。
        // import-text 当前默认按政策条款导入，所以类型固定为 policy_clause。
        chunk.setChunkType(CHUNK_TYPE_POLICY_CLAUSE);

        // 第 9 步：设置章节编号。
        // 当前纯文本切片没有真实标题层级，所以用 1-based chunk 序号作为 sectionNo。
        chunk.setSectionNo(String.valueOf(index + 1));

        // 第 10 步：设置章节标题。
        // 标题由文档标题 + chunk 序号组成，便于 citation 展示“来自哪份文档的第几段”。
        chunk.setSectionTitle(document.getTitle() + " #" + (index + 1));

        // 第 11 步：设置章节路径。
        // 当前没有多级目录结构，所以 sectionPath 暂时使用文档标题。
        chunk.setSectionPath(document.getTitle());

        // 第 12 步：写入 chunk 正文。
        // 这是后续向量化、召回、生成引用答案时真正使用的文本。
        chunk.setContentText(text);

        // 第 13 步：写入原始来源摘要。
        // contentRaw 使用 JSONB 保存 sourceUri 和 chunkIndex，方便排查这个 chunk 来自哪个输入源、哪个序号。
        chunk.setContentRaw(toJson(Map.of("sourceUri", request.sourceUri(), "chunkIndex", index)));

        // 第 14 步：写入当前 chunk 内容 hash。
        // 文档重新导入后，如果 stableChunkKey 相同但 contentHash 不同，就说明该位置内容变化了。
        chunk.setContentHash(contentHash);

        // 第 15 步：chunk 初始状态是 STAGING。
        // 只有 activateVersion 成功后才会改成 ACTIVE，避免线上检索读到未完成的导入结果。
        chunk.setChunkStatus(STATUS_STAGING);

        // 第 16 步：写入扩展元数据。
        // metadata 保存 sourceType 和 documentKey，后续调试或审计时不用再反查请求体。
        chunk.setMetadata(toJson(Map.of("sourceType", request.sourceType(), "documentKey", request.documentKey())));

        // 第 17 步：写入创建时间。
        chunk.setCreatedAt(now);

        // 第 18 步：写入更新时间。
        chunk.setUpdatedAt(now);

        // 第 19 步：返回构造好的 chunk 实体。
        // 调用方会先 insert chunk，再拿回 chunk.id 去写 embedding 表。
        return chunk;
    }

    private void activateVersion(Long tenantId,
                                 CsKnowledgeDocumentEntity document,
                                 CsKnowledgeDocumentVersionEntity version) {
        // 第 1 步：归档该文档旧的 ACTIVE 版本。
        // 这样线上检索只会命中新版本，旧版本保留用于审计和回滚。
        LambdaQueryWrapper<CsKnowledgeDocumentVersionEntity> oldVersionWrapper = new LambdaQueryWrapper<>();
        oldVersionWrapper.eq(CsKnowledgeDocumentVersionEntity::getTenantId, tenantId);
        oldVersionWrapper.eq(CsKnowledgeDocumentVersionEntity::getDocumentId, document.getId());
        oldVersionWrapper.eq(CsKnowledgeDocumentVersionEntity::getVersionStatus, STATUS_ACTIVE);
        List<CsKnowledgeDocumentVersionEntity> oldVersions = versionMapper.selectList(oldVersionWrapper);
        for (CsKnowledgeDocumentVersionEntity oldVersion : oldVersions) {
            oldVersion.setVersionStatus(STATUS_ARCHIVED);
            oldVersion.setUpdatedAt(LocalDateTime.now());
            versionMapper.updateById(oldVersion);
        }

        // 第 2 步：把旧 ACTIVE chunk 标记为 DISABLED。
        // 检索 SQL 只查 ACTIVE chunk，因此切换后旧 chunk 不会再被召回。
        LambdaQueryWrapper<CsKnowledgeChunkEntity> oldChunkWrapper = new LambdaQueryWrapper<>();
        oldChunkWrapper.eq(CsKnowledgeChunkEntity::getTenantId, tenantId);
        oldChunkWrapper.eq(CsKnowledgeChunkEntity::getDocumentId, document.getId());
        oldChunkWrapper.eq(CsKnowledgeChunkEntity::getChunkStatus, STATUS_ACTIVE);
        List<CsKnowledgeChunkEntity> oldChunks = chunkMapper.selectList(oldChunkWrapper);
        for (CsKnowledgeChunkEntity oldChunk : oldChunks) {
            oldChunk.setChunkStatus("DISABLED");
            oldChunk.setUpdatedAt(LocalDateTime.now());
            chunkMapper.updateById(oldChunk);
        }

        // 第 3 步：激活新版本和新 chunk，并更新 document.activeVersionId。
        version.setVersionStatus(STATUS_ACTIVE);
        version.setActivatedAt(LocalDateTime.now());
        version.setUpdatedAt(LocalDateTime.now());
        versionMapper.updateById(version);

        LambdaQueryWrapper<CsKnowledgeChunkEntity> newChunkWrapper = new LambdaQueryWrapper<>();
        newChunkWrapper.eq(CsKnowledgeChunkEntity::getTenantId, tenantId);
        newChunkWrapper.eq(CsKnowledgeChunkEntity::getDocumentVersionId, version.getId());
        List<CsKnowledgeChunkEntity> newChunks = chunkMapper.selectList(newChunkWrapper);
        for (CsKnowledgeChunkEntity newChunk : newChunks) {
            newChunk.setChunkStatus(STATUS_ACTIVE);
            newChunk.setUpdatedAt(LocalDateTime.now());
            chunkMapper.updateById(newChunk);
        }

        document.setActiveVersionId(version.getId());
        document.setDocumentStatus(DOCUMENT_STATUS_ACTIVE);
        document.setUpdatedAt(LocalDateTime.now());
        documentMapper.updateById(document);
    }

    private CsConversationEntity requireConversationIfPresent(Long tenantId, Long conversationId) {
        if (conversationId == null) {
            return null;
        }
        CsConversationEntity conversation = conversationMapper.selectById(conversationId);
        if (conversation == null || !tenantId.equals(conversation.getTenantId())) {
            throw new IllegalArgumentException("会话不存在或不属于当前租户 conversationId=" + conversationId);
        }
        return conversation;
    }

    private Long insertConversationMessage(Long tenantId,
                                           Long conversationId,
                                           Long senderId,
                                           String senderType,
                                           String contentText,
                                           boolean llmGenerated) {
        LocalDateTime now = LocalDateTime.now();
        CsMessageEntity message = new CsMessageEntity();
        message.setTenantId(tenantId);
        message.setConversationId(conversationId);
        message.setSenderType(senderType);
        message.setSenderId(senderId);
        message.setMessageType(MESSAGE_TYPE_TEXT);
        message.setContentText(contentText);
        message.setContentJson("{}");
        message.setLlmGenerated(llmGenerated);
        message.setRiskLevel(RISK_NONE);
        message.setMetadata("{}");
        message.setCreatedAt(now);
        messageMapper.insert(message);

        CsConversationEntity conversation = conversationMapper.selectById(conversationId);
        if (conversation != null) {
            conversation.setLastMessageAt(now);
            conversation.setUpdatedAt(now);
            conversationMapper.updateById(conversation);
        }
        return message.getId();
    }

    private void saveRetrievalLog(CustomerRagChatRequest request,
                                  String queryId,
                                  Long userMessageId,
                                  CustomerKnowledgeRetrievalResult retrievalResult,
                                  String hitStatus,
                                  int latencyMs,
                                  int topK) {
        // 第 1 步：创建检索日志实体。
        // 一次 chat 请求对应一条 cs_knowledge_retrieval_log，用于后续问题复盘和召回评估。
        CsKnowledgeRetrievalLogEntity log = new CsKnowledgeRetrievalLogEntity();

        // 第 2 步：写入租户 ID。
        // 检索日志也必须按租户隔离，不能把不同租户的问题混在一起评估。
        log.setTenantId(request.tenantId());

        // 第 3 步：写入 queryId。
        // queryId 是一次 RAG 检索的链路 ID，会同时出现在 citation 中。
        log.setQueryId(queryId);

        // 第 4 步：写入会话 ID。
        // conversationId 可以为空；为空表示本次只是独立调试问答，不绑定真实会话。
        log.setConversationId(request.conversationId());

        // 第 5 步：写入用户消息 ID。
        // userMessageId 只有绑定会话时才存在，便于从消息回查当时的召回结果。
        log.setMessageId(userMessageId);

        // 第 6 步：写入知识空间 ID。
        // 后续可以按 knowledgeSpaceId 统计哪个知识库命中率低。
        log.setKnowledgeSpaceId(request.knowledgeSpaceId());

        // 第 7 步：保存用户原始问题。
        // 当前阶段没有做 query rewrite，所以 userQuery 和 rewrittenQuery 相同。
        log.setUserQuery(request.question());

        // 第 8 步：保存改写后的问题。
        // 后续引入 query rewrite 时，这里会记录改写结果；现在先保存原问题。
        log.setRewrittenQuery(request.question());

        // 第 9 步：记录检索策略。
        // 阶段 3 增强后固定写 HYBRID_RERANK，表示本次链路包含向量、关键词、RRF 和 Rerank。
        log.setRetrievalStrategy(retrievalResult.retrievalStrategy());

        // 第 10 步：保存过滤条件快照。
        // 除 chunkTypes 外，还保存 trace 中的可用性摘要，方便 SQL 层快速查看是否发生 ES/Rerank 降级。
        log.setFilterJson(toJson(Map.of(
                "chunkTypes", request.chunkTypes() == null ? List.of() : request.chunkTypes(),
                "vectorAvailable", retrievalResult.trace().vectorAvailable(),
                "keywordAvailable", retrievalResult.trace().keywordAvailable(),
                "rerankEnabled", retrievalResult.trace().rerankEnabled(),
                "rerankProvider", nullToEmpty(retrievalResult.trace().rerankProvider())
        )));

        // 第 11 步：保存 topK。
        // topK 是 SQL 层最大召回数，和最终 acceptedResults 数量不是一个概念。
        log.setTopK(topK);

        // 第 12 步：保存 RRF 融合后的 chunkId 列表。
        // 这里不用 finalCandidates，是因为 finalCandidates 可能被 Rerank 阈值过滤；
        // RRF 候选更适合复盘“候选池里到底有哪些资料”。
        log.setResultChunkIds(toJson(retrievalResult.rrfCandidates().stream()
                .map(CustomerKnowledgeRecallCandidate::getChunkId)
                .toList()));

        // 第 13 步：保存本次 RAG 链路耗时。
        // latencyMs 从 chat 方法开始计时到保存日志前，包含校验、向量化、检索和过滤。
        log.setLatencyMs(latencyMs);

        // 第 14 步：保存命中状态。
        // HIT / LOW_CONFIDENCE / NO_HIT 是后续评估知识库覆盖率的关键字段。
        log.setHitStatus(hitStatus);

        // 第 15 步：保存完整检索 trace。
        // trace_json 中包含 vectorCandidates、keywordCandidates、rrfCandidates、rerankCandidates，
        // 是排查 RAG 召回问题的核心字段。
        log.setTraceJson(toJson(retrievalResult.trace()));

        // 第 16 步：保存日志创建时间。
        log.setCreatedAt(LocalDateTime.now());

        // 第 17 步：写入检索日志表。
        // 这一步是可审计 RAG 的关键副作用，不能只在接口响应里返回召回结果。
        retrievalLogMapper.insert(log);
    }

    private void saveCitations(Long tenantId,
                               Long knowledgeSpaceId,
                               Long aiMessageId,
                               String queryId,
                               List<CustomerKnowledgeRecallCandidate> results) {
        // 第 1 步：逐条处理被答案采用的可靠召回结果。
        // results 来自 acceptedResults，不包含低于 minSimilarity 的低置信度结果。
        for (CustomerKnowledgeRecallCandidate result : results) {
            // 第 2 步：创建 citation 实体。
            // 一条 citation 表示“某条 AI 消息引用了某个知识 chunk”。
            CsMessageCitationEntity citation = new CsMessageCitationEntity();

            // 第 3 步：写入租户 ID。
            // citation 和 message、chunk、document 都必须处在同一个租户下。
            citation.setTenantId(tenantId);

            // 第 4 步：写入 AI 消息 ID。
            // citation 关联的是 AI 回复消息，不是用户消息；这样前端展示 AI 回复时能显示引用来源。
            citation.setMessageId(aiMessageId);

            // 第 5 步：写入知识空间 ID。
            // 用于说明这条引用来自哪个客服知识库。
            citation.setKnowledgeSpaceId(knowledgeSpaceId);

            // 第 6 步：写入文档 ID。
            // documentId 让引用能追溯到知识文档主记录。
            citation.setDocumentId(result.getDocumentId());

            // 第 7 步：写入文档版本 ID。
            // documentVersionId 很关键，因为同一文档不同版本内容可能不同，citation 必须指向回答当时的版本。
            citation.setDocumentVersionId(result.getDocumentVersionId());

            // 第 8 步：写入 chunk ID。
            // chunkId 是引用的最小知识单元，能定位到具体片段。
            citation.setChunkId(result.getChunkId());

            // 第 9 步：写入页码范围。
            // 当前 import-text 可能没有页码，所以 pageStart/pageEnd 可能为空；PDF/OCR 接入后会更有价值。
            citation.setPageStart(result.getPageStart());
            citation.setPageEnd(result.getPageEnd());

            // 第 10 步：写入最终检索分数。
            // 阶段 3 增强后 score 使用 finalScore：Rerank 启用时是精排分，否则是 RRF 分。
            citation.setScore(result.getFinalScore());

            // 第 11 步：写入引用文本快照。
            // 保存快照是为了即使后续文档版本变更，也能看到当时 AI 回复引用了哪段文字。
            citation.setCitationText(truncate(result.getContentText(), 500));

            // 第 12 步：写入检索 queryId。
            // queryId 把 citation 和 retrieval_log 关联起来，便于完整回放一次问答。
            citation.setRetrievalQueryId(queryId);

            // 第 13 步：写入创建时间。
            citation.setCreatedAt(LocalDateTime.now());

            // 第 14 步：保存 citation。
            // 这是“客服 RAG 必须可追溯”的核心落库动作。
            citationMapper.insert(citation);
        }
    }

    private List<CustomerRagChatResponse.Citation> toCitations(List<CustomerKnowledgeRecallCandidate> results) {
        // 第 1 步：把被答案采用的可靠召回结果转换成接口 citation。
        // 这里使用 finalCandidates，而不是 RRF 全量候选，确保响应 citation 和答案依据一致。
        return results.stream()
                .map(result -> new CustomerRagChatResponse.Citation(
                        // chunkId 是 citation 的最小定位单位。
                        result.getChunkId(),
                        // documentTitle 用于前端展示来源文档。
                        result.getDocumentTitle(),
                        // sectionTitle 用于展示来源章节或 chunk 标题。
                        result.getSectionTitle(),
                        // pageStart/pageEnd 当前文本导入可能为空，PDF/OCR 接入后会用于页码定位。
                        result.getPageStart(),
                        result.getPageEnd(),
                        // score 是 finalScore，Rerank 启用时表示精排分，否则表示 RRF 分。
                        result.getFinalScore(),
                        // citationText 是引用文本快照，限制 500 字避免响应过长。
                        truncate(result.getContentText(), 500)
                ))
                .toList();
    }

    private List<CustomerRagChatResponse.RetrievedChunk> toRetrievedChunks(List<CustomerKnowledgeRecallCandidate> results) {
        // 第 1 步：把 RRF 融合候选转换成调试用 retrievedChunks。
        // 这里展示融合后的候选池，方便观察“最终候选是如何从 vector/keyword 融合而来”。
        return results.stream()
                .map(result -> new CustomerRagChatResponse.RetrievedChunk(
                        // chunkId 用于直接回查 cs_knowledge_chunk。
                        result.getChunkId(),
                        // stableChunkKey 用于跨版本定位同一语义位置。
                        result.getStableChunkKey(),
                        // chunkType 用于确认本次是否命中了期望类型，例如 policy_clause。
                        result.getChunkType(),
                        // score 使用 finalScore/RRF 分，便于调试融合排序。
                        result.getFinalScore(),
                        // contentPreview 是召回片段摘要，不返回完整长文本。
                        truncate(result.getContentText(), 220)
                ))
                .toList();
    }

    /**
     * 将已经解析好的纯文本切成 RAG 可检索 chunk。
     *
     * <p>当前规则是阶段 13 的最小生产规则，不是 PaddleOCR 那种 layout-aware 规则：
     * 先统一换行符，再按空行识别段落；短段落会被合并到不超过 {@code maxChars} 的 chunk；
     * 单个超长段落会按固定字符长度切开。</p>
     *
     * @param content  已解析好的纯文本或 Markdown 正文，来自 import-text 请求 body。
     * @param maxChars 单个 chunk 的最大字符数，来自 {@code customer.rag.importing.chunk-max-chars}。
     * @return 按原文顺序排列的 chunk 文本列表。
     */
    private List<String> splitText(String content, int maxChars) {
        // 第 1 步：统一换行符并去掉首尾空白。
        // Windows 文本常见 \r\n，旧 Mac 文本可能是 \r；统一成 \n 后，后续按空行拆段才稳定。
        String normalized = content.replace("\r\n", "\n").replace('\r', '\n').trim();

        // 第 2 步：按“一个或多个空行”拆成段落。
        // 正则 \n\s*\n 表示两个换行中间可以有空格；
        // 这样 Markdown/运营文本里用空行分隔的自然段会成为切片的基本单位。
        String[] paragraphs = normalized.split("\\n\\s*\\n");

        // 第 3 步：创建最终 chunk 列表。
        // chunks 中每个元素都会成为一条 cs_knowledge_chunk 记录。
        List<String> chunks = new ArrayList<>();

        // 第 4 步：创建当前正在累积的 chunk 缓冲区。
        // current 用来把多个短段落合并成一个更完整的语义块，避免每个短句都单独入库。
        StringBuilder current = new StringBuilder();

        // 第 5 步：按原文顺序逐段处理。
        // 保持顺序很重要，因为 stableChunkKey 当前依赖切片顺序生成。
        for (String paragraph : paragraphs) {
            // 第 6 步：清理当前段落首尾空白。
            // 段落内部的换行保留，首尾空格不参与向量化和 hash。
            String cleaned = paragraph.trim();

            // 第 7 步：跳过空段落。
            // 连续空行或只包含空格的段落没有检索价值，不能生成空 chunk。
            if (!StringUtils.hasText(cleaned)) {
                continue;
            }

            // 第 8 步：判断把当前段落加入 current 后是否会超过 maxChars。
            // +2 是因为多个段落合并时会插入两个换行符 "\n\n"；
            // 如果超过上限，并且 current 已有内容，就先把 current 固化成一个 chunk。
            if (current.length() + cleaned.length() + 2 > maxChars && !current.isEmpty()) {
                // 第 9 步：把当前缓冲区保存成 chunk。
                // trim 是为了避免首尾多余空白影响 embedding 和 contentHash。
                chunks.add(current.toString().trim());

                // 第 10 步：清空缓冲区。
                // 清空后当前段落会进入新 chunk，保证单个 chunk 不超过预期大小。
                current.setLength(0);
            }

            // 第 11 步：处理单个段落本身超过 maxChars 的情况。
            // 这种段落无法通过“合并短段落”解决，只能调用 splitLongParagraph 做固定长度硬切。
            if (cleaned.length() > maxChars) {
                chunks.addAll(splitLongParagraph(cleaned, maxChars));
            } else {
                // 第 12 步：如果 current 已经有内容，先补两个换行。
                // 这样合并后的 chunk 仍然保留段落边界，比直接拼接成一行更利于阅读和引用。
                if (!current.isEmpty()) {
                    current.append("\n\n");
                }

                // 第 13 步：把当前短段落追加到 current。
                // 等 current 接近 maxChars 或遍历结束时，再统一落成 chunk。
                current.append(cleaned);
            }
        }

        // 第 14 步：循环结束后，如果 current 还有内容，要补充为最后一个 chunk。
        // 否则最后一批短段落会丢失。
        if (!current.isEmpty()) {
            chunks.add(current.toString().trim());
        }

        // 第 15 步：如果最终没有任何 chunk，说明 content 为空或只有空白。
        // 这里主动抛错，避免生成一个没有知识内容的 document_version。
        if (chunks.isEmpty()) {
            throw new IllegalArgumentException("content 切分后为空");
        }

        // 第 16 步：返回切片结果。
        // 调用方会按列表顺序生成 stableChunkKey：documentKey:chunk:1、chunk:2...
        return chunks;
    }

    /**
     * 将超长单段落按固定字符长度切开。
     *
     * <p>这个方法只处理“单个段落超过 maxChars”的兜底场景。
     * 它不识别标题、表格、页码或语义边界，所以不应被理解为生产级复杂文档切片；
     * 后续接 PDF/OCR/Word 时，应在解析层提供更结构化的 section/table/image chunk。</p>
     *
     * @param paragraph 单个已经 trim 过但长度超过 maxChars 的段落。
     * @param maxChars  每段最大字符数。
     * @return 固定长度切分后的段落片段。
     */
    private List<String> splitLongParagraph(String paragraph, int maxChars) {
        // 第 1 步：创建超长段落切分结果列表。
        // 每个 part 都会被当作一个独立 chunk 写入数据库。
        List<String> parts = new ArrayList<>();

        // 第 2 步：start 表示当前切分片段的起始下标。
        // Java substring 使用左闭右开区间：[start, end)。
        int start = 0;

        // 第 3 步：只要 start 还没走到段落末尾，就继续切分。
        while (start < paragraph.length()) {
            // 第 4 步：计算当前片段结束下标。
            // Math.min 防止最后一段不足 maxChars 时越界。
            int end = Math.min(start + maxChars, paragraph.length());

            // 第 5 步：截取当前片段并加入结果列表。
            // 这里是硬切，可能切断句子；这是当前纯文本阶段的已知边界。
            parts.add(paragraph.substring(start, end));

            // 第 6 步：把起点推进到本次结束位置。
            // 下一轮会从 end 继续切，保证不重叠也不遗漏。
            start = end;
        }

        // 第 7 步：返回所有固定长度片段。
        return parts;
    }

    private void requireTenantExists(Long tenantId) {
        if (tenantId == null) {
            throw new IllegalArgumentException("tenantId 不能为空");
        }
        if (tenantMapper.selectById(tenantId) == null) {
            throw new IllegalArgumentException("租户不存在 tenantId=" + tenantId);
        }
    }

    private KnowledgeSpaceResponse toSpaceResponse(CsKnowledgeSpaceEntity entity) {
        return new KnowledgeSpaceResponse(
                entity.getId(),
                entity.getTenantId(),
                entity.getSpaceCode(),
                entity.getSpaceName(),
                entity.getSpaceType(),
                entity.getSpaceStatus(),
                entity.getDefaultLocale(),
                entity.getCreatedAt()
        );
    }

    private int normalizeTopK(Integer topK) {
        if (topK == null || topK < 1) {
            return DEFAULT_TOP_K;
        }
        return Math.min(topK, MAX_TOP_K);
    }

    private double normalizeMinSimilarity(Double minSimilarity) {
        if (minSimilarity == null || minSimilarity <= 0) {
            return DEFAULT_MIN_SIMILARITY;
        }
        return Math.min(minSimilarity, 0.95);
    }

    private String normalizeUpper(String value) {
        return value == null ? null : value.trim().toUpperCase(java.util.Locale.ROOT);
    }

    private String buildStableChunkKey(String documentKey, int index) {
        return documentKey + ":chunk:" + (index + 1);
    }

    private String sha256(String text) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception exception) {
            throw new IllegalStateException("计算 SHA-256 失败", exception);
        }
    }

    private String toJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException exception) {
            return "{}";
        }
    }

    private String truncate(String text, int maxLength) {
        if (text == null || text.length() <= maxLength) {
            return text;
        }
        return text.substring(0, maxLength) + "...";
    }

    private String nullToEmpty(String value) {
        return value == null ? "" : value;
    }
}
