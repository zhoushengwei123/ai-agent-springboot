package com.example.aiagent.customer.memory.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.example.aiagent.config.EmbeddingModelProperties;
import com.example.aiagent.config.MemoryRecallProperties;
import com.example.aiagent.customer.memory.dto.CsMemoryEventVectorResult;
import com.example.aiagent.customer.memory.entity.CsCustomerMemoryEventEntity;
import com.example.aiagent.customer.memory.mapper.CsCustomerMemoryEventEmbeddingMapper;
import com.example.aiagent.customer.memory.mapper.CsCustomerMemoryEventMapper;
import com.example.aiagent.pgmapper.dto.HalfvecCodec;
import com.example.aiagent.service.EmbeddingService;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * 客户长期事件记忆服务 —— 阶段 B 核心。
 *
 * <p><b>职责</b>：封装 {@code cs_customer_memory_event} 表的写入，给三个写入点调用：</p>
 * <ul>
 *   <li>写入点 1：{@code BusinessActionExecutor.recordSucceeded/recordFailed}
 *       → {@link #recordBusinessActionExecuted}（BUSINESS_ACTION_EXECUTED 事件，最可信）。</li>
 *   <li>写入点 2：{@code CustomerServiceAgentGraphService#executeTicketEscalation}
 *       → {@link #recordHighRiskComplaint}（HIGH_RISK_COMPLAINT 事件）。</li>
 *   <li>写入点 3：{@code CustomerServiceAgentGraphService#executeToolExecution}
 *       → {@link #recordOrderQueried} / {@link #recordReturnEligibilityChecked}（工具查询事件）。</li>
 * </ul>
 *
 * <p><b>为什么不放进 {@link CustomerAgentMemoryService}</b>：两者职责完全不同 ——
 * CustomerAgentMemoryService 管 {@code cs_conversation_memory}（会话级、单行 upsert、槽位合并语义），
 * 本服务管 {@code cs_customer_memory_event}（事件流、append-only、每事件一行）。
 * 读写模式不同（upsert vs insert），写入点也不同（本服务的写入点跨 approval/agent 两个包），
 * 拆成独立 Service 让职责单一、依赖干净、便于阶段 C 扩展读取（向量召回）。</p>
 *
 * <p><b>写入门禁落地</b>（对齐计划书 §6）：4 个公开方法对应的数据来源都是确定性业务产物 ——
 * BusinessActionExecutor 是业务系统执行结果、TicketEscalation 是建单结果、ToolExecution 是工具调用结果。
 * 没有「模型猜测」入口。每条事件都带 sourceType/confidence/importance 治理字段，可审计可过滤。</p>
 *
 * <p><b>默认值规则</b>（对齐计划书 §6.3 置信度 + §8.6.1 importance 阈值）：</p>
 * <table>
 *   <tr><th>event_type</th><th>source_type</th><th>confidence</th><th>importance</th><th>memory_level</th></tr>
 *   <tr><td>BUSINESS_ACTION_EXECUTED</td><td>BUSINESS_ACTION</td><td>1.0</td><td>0.85</td><td>EPISODIC</td></tr>
 *   <tr><td>HIGH_RISK_COMPLAINT</td><td>RISK_EVENT</td><td>0.90</td><td>0.9</td><td>EPISODIC</td></tr>
 *   <tr><td>ORDER_QUERIED</td><td>TOOL_RESULT</td><td>0.95</td><td>0.3</td><td>EPISODIC</td></tr>
 *   <tr><td>RETURN_ELIGIBILITY_CHECKED</td><td>TOOL_RESULT</td><td>0.95</td><td>0.4</td><td>EPISODIC</td></tr>
 * </table>
 *
 * <p><b>容错哲学</b>（对齐阶段 A {@link CustomerAgentMemoryService}）：每个公开方法 try/catch 包整个方法体，
 * 失败只 log.warn 不抛异常。原因：事件写入是「旁路」（主链路是动作执行/工单创建/工具回答），
 * 不该拖垮主链路。最坏情况：某条事件没记录，但不影响用户拿到的业务结果。</p>
 *
 * <p><b>阶段 G PII 门禁</b>：所有公开写入方法最终都进入 {@link #insertEvent}，所以 PII 识别、脱敏、
 * {@code pii_level} 计算、{@code expires_at} 写入也集中放在 {@link MemoryPiiSanitizer}。
 * 这样能保证数据库、召回 prompt、embedding 向量都不会保存高敏明文。</p>
 *
 * <p><b>阶段 H embedding Outbox</b>：本服务不再同步生成向量。importance 达到阈值的事件写入后，
 * 只把 {@code embedding_status} 置为 {@code PENDING} 并投递 {@link MemoryEmbeddingOutboxService}。
 * 真正的 embedding 生成由 Worker 手动 API / 后续定时任务处理，避免外部 embedding 服务拖慢主写入链路。</p>
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class CustomerAgentEventMemoryService {

    // ============================================================
    // 枚举常量（避免魔法字符串，对齐计划书 §5）
    // ============================================================

    /** 事件来源类型。 */
    private static final String SOURCE_BUSINESS_ACTION = "BUSINESS_ACTION";
    private static final String SOURCE_TOOL_RESULT = "TOOL_RESULT";
    private static final String SOURCE_RISK_EVENT = "RISK_EVENT";

    /** 事件类型。 */
    private static final String EVENT_BUSINESS_ACTION_EXECUTED = "BUSINESS_ACTION_EXECUTED";
    private static final String EVENT_HIGH_RISK_COMPLAINT = "HIGH_RISK_COMPLAINT";
    private static final String EVENT_ORDER_QUERIED = "ORDER_QUERIED";
    private static final String EVENT_RETURN_ELIGIBILITY_CHECKED = "RETURN_ELIGIBILITY_CHECKED";

    /** 记忆层级。 */
    private static final String LEVEL_EPISODIC = "EPISODIC";

    // confidence 默认值（§6.3）
    private static final BigDecimal CONFIDENCE_BUSINESS_ACTION = new BigDecimal("1.0000");
    private static final BigDecimal CONFIDENCE_TOOL_RESULT = new BigDecimal("0.9500");
    private static final BigDecimal CONFIDENCE_RISK_EVENT = new BigDecimal("0.9000");

    // importance 默认值（§8.6.1：≥0.4 才向量化；ORDER_QUERIED 故意设低避免噪声向量）
    private static final BigDecimal IMPORTANCE_BUSINESS_ACTION = new BigDecimal("0.8500");
    private static final BigDecimal IMPORTANCE_HIGH_RISK = new BigDecimal("0.9000");
    private static final BigDecimal IMPORTANCE_ORDER_QUERIED = new BigDecimal("0.3000");
    private static final BigDecimal IMPORTANCE_RETURN_ELIGIBILITY = new BigDecimal("0.4000");

    // 阶段 C 常量
    // 阶段 I 变更：EMBEDDING_THRESHOLD 常量搬到 MemoryRecallProperties.embeddingThreshold（支持调参实验）。
    // 见下方 insertEvent 用 memoryRecallProperties.getEmbeddingThreshold() 读取。
    /** 向量召回候选数（HNSW 近邻数，先召回 10 条再 Java 过滤）。 */
    private static final int VECTOR_CANDIDATES = 10;
    /** SQL 结构化召回候选数（取最近 N 条低 importance 事件）。 */
    private static final int SQL_CANDIDATES = 5;

    private final CsCustomerMemoryEventMapper eventMapper;
    private final ObjectMapper objectMapper;
    /** 阶段 C 新增：embedding 生成（5120→4000 截断在内部）。 */
    private final EmbeddingService embeddingService;
    /** 阶段 C 新增：向量写入 + 检索（自定义 halfvec SQL）。 */
    private final CsCustomerMemoryEventEmbeddingMapper embeddingMapper;
    /** 阶段 C 新增：取 embedding 模型名（application.yml 的 llm.embedding.model）。 */
    private final EmbeddingModelProperties embeddingProperties;
    /** 阶段 G 新增：写入前 PII 识别与脱敏，保证长期记忆不落高敏明文。 */
    private final MemoryPiiSanitizer memoryPiiSanitizer;
    /** 阶段 H 新增：embedding Outbox 投递服务，负责把向量构建任务交给异步 worker。 */
    private final MemoryEmbeddingOutboxService memoryEmbeddingOutboxService;
    /**
     * 阶段 I 新增：召回排序权重配置（finalScore 四路加权 + recency 半衰期 + 选择性 embedding 阈值）。
     * 外化到 application.yml 的目的是支持 Eval 调参 A/B 对比，不改代码即可跑新一轮。
     */
    private final MemoryRecallProperties memoryRecallProperties;
    /**
     * 阶段 I 新增：finalScore 计算器（独立纯函数类，便于单测）。
     * 不用静态方法是因为它依赖 properties，注入比传参更干净。
     */
    private final MemoryScoreCalculator memoryScoreCalculator;

    // ============================================================
    // 写入点 1：BUSINESS_ACTION_EXECUTED（BusinessActionExecutor 调用）
    // ============================================================

    /**
     * 记录业务动作执行事件（最可信的长期记忆来源）。
     *
     * <p>由 {@code BusinessActionExecutor.recordSucceeded}（success=true）和
     * {@code recordFailed}（success=false）调用。数据来自业务系统执行结果，confidence=1.0。</p>
     *
     * @param tenantId          租户 ID
     * @param customerId        客户 ID；CREATE_AFTER_SALES/CREATE_INVOICE 拿不到时传 null
     * @param conversationId    会话 ID；非会话发起的动作传 null
     * @param agentRunId        Agent 运行 ID；手动创建的动作传 null
     * @param businessActionId  业务动作 ID（sourceId）
     * @param actionType        动作类型：CREATE_AFTER_SALES/ISSUE_COUPON/CREATE_INVOICE
     * @param orderNo           订单号（从 requestPayload 解析）；ISSUE_COUPON 无订单号传 null
     * @param success           是否执行成功
     * @param errorMessage      失败原因；成功时传 null
     */
    @Transactional    // 阶段 K：event insert + outbox enqueue 必须同事务（Polling Publisher 一致性前提）
    public void recordBusinessActionExecuted(Long tenantId, Long customerId, Long conversationId,
                                             Long agentRunId, Long businessActionId, String actionType,
                                             String orderNo, boolean success, String errorMessage) {
        try {
            // 第 1 步：组装人可读 content（对齐计划书 §9 示例格式）。
            String content = success
                    ? String.format("用户执行业务动作 %s 成功%s。", actionType,
                            orderNo != null ? "（订单 " + orderNo + "）" : "")
                    : String.format("用户尝试执行业务动作 %s 失败%s，原因：%s。",
                            actionType, orderNo != null ? "（订单 " + orderNo + "）" : "",
                            errorMessage != null ? errorMessage : "未知");

            // 第 2 步：组装结构化 contentJson。
            Map<String, Object> contentJson = new LinkedHashMap<>();
            contentJson.put("actionType", actionType);
            contentJson.put("orderNo", orderNo);
            contentJson.put("success", success);
            contentJson.put("errorMessage", errorMessage);
            contentJson.put("businessActionId", businessActionId);
            contentJson.put("agentRunId", agentRunId);

            // 第 3 步：写入。confidence=1.0（业务系统产物）、importance=0.85（高价值，必向量化）。
            insertEvent(SOURCE_BUSINESS_ACTION, EVENT_BUSINESS_ACTION_EXECUTED, LEVEL_EPISODIC,
                    tenantId, customerId, conversationId, businessActionId,
                    content, contentJson,
                    CONFIDENCE_BUSINESS_ACTION, IMPORTANCE_BUSINESS_ACTION, null);
        } catch (Exception exception) {
            log.warn("BUSINESS_ACTION_EXECUTED 事件写入失败：tenantId={}, actionId={}, actionType={}",
                    tenantId, businessActionId, actionType, exception);
        }
    }

    // ============================================================
    // 写入点 2：HIGH_RISK_COMPLAINT（executeTicketEscalation 调用）
    // ============================================================

    /**
     * 记录高风险投诉/工单升级事件。
     *
     * <p>由 {@code executeTicketEscalation} 在真正建单后调用（SKIPPED 不调）。
     * 数据来自建单结果，confidence=0.90，importance=0.9（风险事件高价值）。</p>
     *
     * @param tenantId       租户 ID
     * @param customerId     客户 ID
     * @param conversationId 会话 ID
     * @param agentRunId     Agent 运行 ID
     * @param ticketId       工单 ID（sourceId）
     * @param ticketNo       工单编号（如 TK-GRAPH-1-...）
     * @param reason         触发原因（"高风险投诉前置转人工" 或 "动作FAILED/REJECTED转人工"）
     * @param riskLevel      风险等级：NONE/LOW/MEDIUM/HIGH/CRITICAL
     */
    @Transactional    // 阶段 K：event insert + outbox enqueue 必须同事务
    public void recordHighRiskComplaint(Long tenantId, Long customerId, Long conversationId,
                                        Long agentRunId, Long ticketId, String ticketNo,
                                        String reason, String riskLevel) {
        try {
            String content = String.format("客户触发工单升级（%s），工单号 %s，风险等级 %s。",
                    reason != null ? reason : "高风险", ticketNo, riskLevel != null ? riskLevel : "UNKNOWN");

            Map<String, Object> contentJson = new LinkedHashMap<>();
            contentJson.put("ticketId", ticketId);
            contentJson.put("ticketNo", ticketNo);
            contentJson.put("reason", reason);
            contentJson.put("agentRunId", agentRunId);

            insertEvent(SOURCE_RISK_EVENT, EVENT_HIGH_RISK_COMPLAINT, LEVEL_EPISODIC,
                    tenantId, customerId, conversationId, ticketId,
                    content, contentJson,
                    CONFIDENCE_RISK_EVENT, IMPORTANCE_HIGH_RISK, riskLevel);
        } catch (Exception exception) {
            log.warn("HIGH_RISK_COMPLAINT 事件写入失败：tenantId={}, ticketId={}",
                    tenantId, ticketId, exception);
        }
    }

    // ============================================================
    // 写入点 3a：ORDER_QUERIED（executeToolExecution 扫到 getRetailOrderDetail 调用）
    // ============================================================

    /**
     * 记录订单查询事件。
     *
     * <p>由 {@code executeToolExecution} 在扫到 getRetailOrderDetail 工具调用成功后调用。
     * importance=0.3（低价值高频事件，阶段 C 不会向量化，只走结构化 SQL 召回）。</p>
     *
     * @param tenantId       租户 ID
     * @param customerId     客户 ID
     * @param conversationId 会话 ID
     * @param agentRunId     Agent 运行 ID
     * @param orderNo        被查询的订单号
     * @param summary        工具调用摘要
     */
    @Transactional    // 阶段 K：event insert + outbox enqueue 必须同事务
    public void recordOrderQueried(Long tenantId, Long customerId, Long conversationId,
                                   Long agentRunId, String orderNo, String summary) {
        try {
            String content = String.format("客户查询了订单 %s。", orderNo != null ? orderNo : "未知");

            Map<String, Object> contentJson = new LinkedHashMap<>();
            contentJson.put("orderNo", orderNo);
            contentJson.put("summary", summary);
            contentJson.put("agentRunId", agentRunId);

            insertEvent(SOURCE_TOOL_RESULT, EVENT_ORDER_QUERIED, LEVEL_EPISODIC,
                    tenantId, customerId, conversationId, null,
                    content, contentJson,
                    CONFIDENCE_TOOL_RESULT, IMPORTANCE_ORDER_QUERIED, null);
        } catch (Exception exception) {
            log.warn("ORDER_QUERIED 事件写入失败：tenantId={}, orderNo={}",
                    tenantId, orderNo, exception);
        }
    }

    // ============================================================
    // 写入点 3b：RETURN_ELIGIBILITY_CHECKED（executeToolExecution 扫到 evaluateReturnEligibility 调用）
    // ============================================================

    /**
     * 记录退款资格检查事件。
     *
     * <p>由 {@code executeToolExecution} 在扫到 evaluateReturnEligibility 工具调用成功后调用。
     * importance=0.4（临界值，阶段 C 会向量化）。</p>
     *
     * @param tenantId       租户 ID
     * @param customerId     客户 ID
     * @param conversationId 会话 ID
     * @param agentRunId     Agent 运行 ID
     * @param orderNo        订单号（工具 payload 没有，从 allowedOrderNos[0] 兜底）
     * @param summary        工具调用摘要
     * @param payload        工具结果 payload（含 eligible/maxRefundAmount 等）
     */
    @Transactional    // 阶段 K：event insert + outbox enqueue 必须同事务
    public void recordReturnEligibilityChecked(Long tenantId, Long customerId, Long conversationId,
                                               Long agentRunId, String orderNo,
                                               String summary, Object payload) {
        try {
            String content = String.format("客户检查了订单 %s 的退款资格。", orderNo != null ? orderNo : "未知");

            Map<String, Object> contentJson = new LinkedHashMap<>();
            contentJson.put("orderNo", orderNo);
            contentJson.put("summary", summary);
            contentJson.put("agentRunId", agentRunId);
            // payload 可能是 Map（工具结果），原样塞进去便于后续追溯。
            contentJson.put("payload", payload);

            insertEvent(SOURCE_TOOL_RESULT, EVENT_RETURN_ELIGIBILITY_CHECKED, LEVEL_EPISODIC,
                    tenantId, customerId, conversationId, null,
                    content, contentJson,
                    CONFIDENCE_TOOL_RESULT, IMPORTANCE_RETURN_ELIGIBILITY, null);
        } catch (Exception exception) {
            log.warn("RETURN_ELIGIBILITY_CHECKED 事件写入失败：tenantId={}, orderNo={}",
                    tenantId, orderNo, exception);
        }
    }

    // ============================================================
    // 内部统一写入方法
    // ============================================================

    /**
     * 统一的事件写入方法（所有公开方法最终走这里）。
     *
     * <p><b>阶段 K 关键变化：事务声明从"依赖调用方传播"改为"4 个公开方法显式 @Transactional"</b>。</p>
     *
     * <p>原版（阶段 H）：private 方法不加 @Transactional，依赖调用方传播：
     * BusinessActionExecutor.recordSucceeded 是 REQUIRES_NEW 能罩住，
     * 但 executeTicketEscalation / executeToolExecution 没有显式事务，event insert 自动提交后
     * 如果 outbox enqueue 失败，会留下"event 落了但 outbox 没落"的不一致——
     * 阶段 H 单表轮询能容忍，但阶段 K 的 Polling Publisher 要求 outbox 一定是"事件事实的可靠镜像"，
     * 一致性必须强，所以必须显式声明事务。</p>
     *
     * <p><b>为什么 @Transactional 加在公开方法而不是 insertEvent</b>：
     * insertEvent 是 private + 自调用（4 个公开方法内部调它），
     * Spring AOP 代理不拦截 private 方法和自调用。
     * @Transactional 只有加在公开方法上（被 Spring 代理拦截）才生效。</p>
     *
     * <p>contentJson 序列化失败时降级为空对象（不阻塞写入）。</p>
     *
     * <p><b>阶段 G 关键变化</b>：入库前先调用 {@link MemoryPiiSanitizer#sanitize}。
     * 这一步必须发生在 eventMapper.insert 和 outbox 投递之前，否则明文 PII
     * 可能先落库或进入后续向量索引，后续再清理就已经晚了。</p>
     *
     * <p><b>阶段 H 关键变化</b>：不再在这里同步生成 embedding。事件写入成功后只投递 outbox，
     * 由 Polling Publisher + @KafkaListener 后台补齐向量索引（阶段 K 升级后）。</p>
     */
    private void insertEvent(String sourceType, String eventType, String memoryLevel,
                             Long tenantId, Long customerId, Long conversationId, Long sourceId,
                             String content, Map<String, Object> contentJson,
                             BigDecimal confidence, BigDecimal importance, String riskLevel) {
        // 第 0 步（阶段 G）：统一做写入前 PII 清洗。
        // 这里传入 now，让 expires_at 与 created_at 使用同一时间基准，便于测试和排查。
        LocalDateTime now = LocalDateTime.now();
        MemoryPiiSanitizer.SanitizedMemory sanitizedMemory =
                memoryPiiSanitizer.sanitize(content, contentJson, now);

        CsCustomerMemoryEventEntity entity = new CsCustomerMemoryEventEntity();
        entity.setTenantId(tenantId);
        entity.setCustomerId(customerId);
        entity.setConversationId(conversationId);
        entity.setSourceType(sourceType);
        entity.setSourceId(sourceId);
        entity.setEventType(eventType);
        entity.setMemoryLevel(memoryLevel);
        entity.setContent(sanitizedMemory.content());
        entity.setContentJson(toJson(sanitizedMemory.contentJson()));
        entity.setConfidence(confidence);
        entity.setImportance(importance);
        entity.setRiskLevel(riskLevel);
        entity.setPiiLevel(sanitizedMemory.piiLevel());
        entity.setExpiresAt(sanitizedMemory.expiresAt());
        // 第 1 步（阶段 H）：先判断是否需要向量化。
        // 需要向量化的事件直接以 PENDING 落库；不需要的事件保持 NULL，语义仍是“不需要向量化”。
        // 阶段 I：阈值从写死常量改成读 properties（memoryRecallProperties.embeddingThreshold），
        // 支持不改代码跑 A/B 调参实验（如试 0.3 或 0.5 阈值看召回质量变化）。
        BigDecimal embeddingThreshold = BigDecimal.valueOf(memoryRecallProperties.getEmbeddingThreshold());
        boolean needsEmbedding = importance != null && importance.compareTo(embeddingThreshold) >= 0;
        entity.setEmbeddingStatus(needsEmbedding ? MemoryEmbeddingOutboxService.STATUS_PENDING : null);
        entity.setVersion(0);
        entity.setCreatedAt(now);
        entity.setUpdatedAt(now);
        eventMapper.insert(entity);
        log.debug("长期事件写入：tenantId={}, customer={}, eventType={}, piiLevel={}, content={}",
                tenantId, customerId, eventType, sanitizedMemory.piiLevel(), sanitizedMemory.content());

        // 第 2 步（阶段 H）：选择性投递 embedding outbox。
        // importance≥0.4 的事件需要向量索引，但不在写入线程里调用 embedding 服务。
        // 这样即使 embedding 服务慢/失败，也不会拖慢业务事件落库。
        if (needsEmbedding) {
            boolean enqueued = memoryEmbeddingOutboxService.enqueue(
                    tenantId,
                    entity.getId(),
                    entity.getTraceId(),
                    now);
            if (!enqueued) {
                // outbox 投递失败是少见但需要显式暴露的状态。
                // 事件已经落库，标 FAILED 让治理面板能发现并人工补偿。
                entity.setEmbeddingStatus(MemoryEmbeddingOutboxService.STATUS_FAILED);
                entity.setUpdatedAt(LocalDateTime.now());
                eventMapper.updateById(entity);
            }
        }
        // importance<0.4 的事件 embedding_status 保持 NULL（表示"不需要向量化"，区别于 FAILED）。
    }

    // ============================================================
    // 阶段 C 新增：混合召回（向量 + SQL 结构化）
    // ============================================================

    /**
     * 阶段 C 核心：召回与当前 userMessage 相关的历史事件（混合召回）。
     *
     * <p><b>为什么混合而不纯向量</b>（计划书 §8.6.1 的体现）：</p>
     * <ul>
     *   <li>路径 A（向量召回）：针对 importance≥0.4 的事件（写入了 embedding），
     *       用 userMessage 做语义检索。擅长"我之前那个质量问题"这种模糊提问。</li>
     *   <li>路径 B（SQL 结构化召回）：针对 importance<0.4 的事件（如 ORDER_QUERIED 没向量化），
     *       按 customer_id + created_at 取最近 N 条。擅长"我最近查过哪些订单"。</li>
     *   <li>合并：两路结果按 eventId 去重 + 各自 score 归一化后合并 + topK。</li>
     * </ul>
     *
     * <p><b>容错</b>：整个方法 try/catch，任一路径失败返回另一路径结果；全失败返回空 List。
     * 不抛异常（MemoryLoad 调用方依赖它返回，最坏降级为无历史召回，主链路仍能跑）。</p>
     *
     * @param tenantId   租户 ID
     * @param customerId 客户 ID（跨客户召回是数据泄露，必须过滤）
     * @param queryText  当前用户消息（向量检索的 query）
     * @param topK       最终返回条数（建议 5）
     * @return 召回结果列表，每条 Map 含 eventType/content/score/sourceType/confidence/importance/source
     */
    public List<Map<String, Object>> searchRelatedEvents(Long tenantId, Long customerId,
                                                         String queryText, int topK) {
        List<Map<String, Object>> vectorHits = new ArrayList<>();
        List<Map<String, Object>> sqlHits = new ArrayList<>();

        // 第 1 路：向量召回（importance≥0.4 的事件）。
        try {
            vectorHits = vectorRecall(tenantId, customerId, queryText);
        } catch (Exception e) {
            log.warn("向量召回失败（降级只用 SQL 召回）：tenantId={}, customer={}", tenantId, customerId, e);
        }

        // 第 2 路：SQL 结构化召回（按最近时间兜底）。
        // 注意：这里不强行过滤 importance<0.4。原因是阶段 B 的旧数据可能 importance 已达阈值，
        // 但写入时还没有 embedding 逻辑，embedding_status 仍为 NULL；按最近时间兜底能把这类历史事件也召回。
        try {
            sqlHits = sqlRecall(tenantId, customerId);
        } catch (Exception e) {
            log.warn("SQL 结构化召回失败（降级只用向量召回）：tenantId={}, customer={}", tenantId, customerId, e);
        }

        // 第 3 步：合并 + 去重 + topK。
        List<Map<String, Object>> merged = mergeAndRank(vectorHits, sqlHits, topK);

        // 第 4 步（阶段 D 新增）：标记召回痕迹 —— 更新 last_accessed_at。
        // 归档任务据此判断"近期访问过"（last_accessed_at 越新的越不该归档）。
        // 失败不影响召回返回（try/catch 包住），最坏情况是归档任务把近期访问的也归档了（可恢复）。
        try {
            List<Long> hitIds = merged.stream()
                    .map(m -> (Long) m.get("eventId"))
                    .filter(java.util.Objects::nonNull)
                    .collect(Collectors.toList());
            markAccessed(hitIds);
        } catch (Exception e) {
            log.warn("markAccessed 失败（不影响召回返回）：tenantId={}, customer={}", tenantId, customerId, e);
        }
        return merged;
    }

    /**
     * 阶段 D 新增：批量更新事件 last_accessed_at（被召回时调用）。
     *
     * <p>归档任务（{@code MemoryGovernanceService.archiveOldMemories}）的判断条件之一是
     * 「last_accessed_at 距今 > 180 天 OR last_accessed_at IS NULL」。
     * 所以每次召回后必须更新这个字段，否则近期被召回的事件也会被误归档。</p>
     *
     * <p>用 LambdaUpdateWrapper 批量 update，空列表跳过（避免全表更新）。</p>
     *
     * @param eventIds 被召回的事件 ID 列表
     */
    public void markAccessed(List<Long> eventIds) {
        if (eventIds == null || eventIds.isEmpty()) {
            return;
        }
        eventMapper.update(null, new LambdaUpdateWrapper<CsCustomerMemoryEventEntity>()
                .in(CsCustomerMemoryEventEntity::getId, eventIds)
                .set(CsCustomerMemoryEventEntity::getLastAccessedAt, LocalDateTime.now()));
    }

    /**
     * 向量召回：用 userMessage 检索 importance≥0.4 的历史事件。
     *
     * <p>SQL 召回 VECTOR_CANDIDATES 条 → Java 算 similarity = 1 - distance → 过滤负分 → 组装 Map。</p>
     */
    private List<Map<String, Object>> vectorRecall(Long tenantId, Long customerId, String queryText) {
        // 第 1 步：query 文本 → 向量（embedQueryForSearch 内部做 5120→4000 截断）。
        float[] queryVector = embeddingService.embedQueryForSearch(queryText);
        // 第 2 步：检索（HalfvecCodec 编码 + ::halfvec 转型 + <=> 距离排序）。
        List<CsMemoryEventVectorResult> results = embeddingMapper.searchByVector(
                HalfvecCodec.encode(queryVector),
                embeddingProperties.model(),
                tenantId,
                customerId,
                VECTOR_CANDIDATES);
        // 第 3 步：组装成返回 Map（计划书 §7.2 结构）。
        List<Map<String, Object>> hits = new ArrayList<>();
        for (CsMemoryEventVectorResult r : results) {
            double similarity = Math.max(0, 1.0 - r.distance());   // distance(0~2) → similarity(0~1)
            if (similarity <= 0) continue;                          // 过滤完全不相关的
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("eventId", r.eventId());
            item.put("eventType", r.eventType());
            item.put("content", r.content());
            item.put("score", similarity);
            item.put("sourceType", r.sourceType());
            item.put("confidence", r.confidence());
            item.put("importance", r.importance());
            item.put("createdAt", r.createdAt());                   // 阶段 I：finalScore 的 recency 项需要
            item.put("source", "VECTOR");                           // 标记召回路径
            hits.add(item);
        }
        return hits;
    }

    /**
     * SQL 结构化召回：取该客户最近 SQL_CANDIDATES 条未归档事件，作为向量召回的时间序列兜底。
     *
     * <p>为什么不只查 {@code importance < 0.4}：阶段 B 的历史数据在阶段 C 前写入，
     * 其中部分事件（如 RETURN_ELIGIBILITY_CHECKED，importance=0.4）理论上应向量化，
     * 但当时还没有 embedding 逻辑，所以 embedding_status 仍为 NULL。直接按时间倒序取最近几条，
     * 能同时覆盖低价值事件和“尚未补 embedding 的旧事件”。</p>
     *
     * <p>给一个基于 recency 的 score（最近的得分高），让它们能和向量召回结果按统一尺度排序。</p>
     */
    private List<Map<String, Object>> sqlRecall(Long tenantId, Long customerId) {
        List<CsCustomerMemoryEventEntity> recent = eventMapper.selectList(new LambdaQueryWrapper<CsCustomerMemoryEventEntity>()
                .eq(CsCustomerMemoryEventEntity::getTenantId, tenantId)
                .eq(CsCustomerMemoryEventEntity::getCustomerId, customerId)
                .isNull(CsCustomerMemoryEventEntity::getArchivedAt)
                .orderByDesc(CsCustomerMemoryEventEntity::getCreatedAt)
                .last("LIMIT " + SQL_CANDIDATES));
        // 按 recency 给分：最近一条 score=0.5（低于向量召回的相似度上限 1.0，
        // 让向量召回的强相关事件优先；SQL 召回作为"最近发生的事"补充）。
        List<Map<String, Object>> hits = new ArrayList<>();
        int size = recent.size();
        for (int i = 0; i < size; i++) {
            addEventToMap(recent.get(i), 0.5 * (1.0 - (double) i / Math.max(size, 1)), hits);
        }
        return hits;
    }

    /** SQL 召回结果的 Map 组装辅助（避免重复代码）。 */
    private void addEventToMap(CsCustomerMemoryEventEntity e, double score, List<Map<String, Object>> hits) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("eventId", e.getId());
        item.put("eventType", e.getEventType());
        item.put("content", e.getContent());
        item.put("score", score);
        item.put("sourceType", e.getSourceType());
        item.put("confidence", e.getConfidence());
        item.put("importance", e.getImportance());
        item.put("createdAt", e.getCreatedAt());                    // 阶段 I：finalScore 的 recency 项需要
        item.put("source", "SQL");
        hits.add(item);
    }

    /**
     * 合并两路召回结果：按 eventId 去重 + 算 finalScore + 按 finalScore 降序 + 取 topK。
     *
     * <p><b>阶段 I 改造</b>：原版按原始 score（向量相似度 / SQL recency）直接排序，两路 score 不在同量纲
     * （向量 0~1，SQL 0~0.5），SQL 路天然被压低。新版对每条去重后的候选算 finalScore 综合分：
     * <pre>
     *   finalScore = semantic*w1 + importance*w2 + recency*w3 + sourceTrust*w4
     * </pre>
     * 把"语义相似度 / 事件重要度 / 时间新近度 / 来源可信度"四路信号统一到 [0,1] 量纲，
     * 让 BUSINESS_ACTION（importance=0.85）等高价值事件天然排在 ORDER_QUERIED（importance=0.3）前面，
     * 即使后者语义更相似。</p>
     *
     * <p><b>为什么 score 字段保留</b>：向后兼容 prompt 文案（"参考 score 高的事件"）+ 召回日志可解释性
     * （candidates_json 里同时存 score 和 finalScore，能看出某条是"语义相似但重要度低"还是"语义一般但重要度高"）。</p>
     */
    private List<Map<String, Object>> mergeAndRank(List<Map<String, Object>> vectorHits,
                                                   List<Map<String, Object>> sqlHits, int topK) {
        // 第 1 步：用 eventId 去重（同一事件可能两路都召回到，保留原始 score 高的那条作为 dedup 载体）。
        // 注意：这里仍用原始 score 比较，因为 finalScore 还没算，且原始 score 反映"该路径的召回置信度"。
        Map<Long, Map<String, Object>> dedup = new LinkedHashMap<>();
        for (Map<String, Object> hit : vectorHits) {
            Long eventId = (Long) hit.get("eventId");
            dedup.merge(eventId, hit, (a, b) -> ((double) a.get("score")) >= ((double) b.get("score")) ? a : b);
        }
        for (Map<String, Object> hit : sqlHits) {
            Long eventId = (Long) hit.get("eventId");
            dedup.merge(eventId, hit, (a, b) -> ((double) a.get("score")) >= ((double) b.get("score")) ? a : b);
        }

        // 第 2 步（阶段 I 新增）：对每条去重后的候选算 finalScore，写入 Map。
        // now 在循环外取一次，保证同一批召回用同一时间基准（避免循环中途跨秒导致 recency 不一致）。
        LocalDateTime now = LocalDateTime.now();
        for (Map<String, Object> hit : dedup.values()) {
            double finalScore = memoryScoreCalculator.computeFinalScore(hit, memoryRecallProperties, now);
            hit.put("finalScore", finalScore);
        }

        // 第 3 步：按 finalScore 降序取 topK（原版按 score，新版改 finalScore）。
        return dedup.values().stream()
                .sorted(Comparator.comparingDouble((Map<String, Object> m) -> (double) m.get("finalScore")).reversed())
                .limit(topK)
                .collect(Collectors.toList());
    }

    /** Map → JSON 字符串；序列化失败降级为 "{}"。 */
    private String toJson(Map<String, Object> contentJson) {
        try {
            return objectMapper.writeValueAsString(contentJson);
        } catch (Exception e) {
            log.warn("contentJson 序列化失败，降级为空对象：{}", contentJson, e);
            return "{}";
        }
    }
}
