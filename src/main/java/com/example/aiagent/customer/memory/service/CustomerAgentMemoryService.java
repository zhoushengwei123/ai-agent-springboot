package com.example.aiagent.customer.memory.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.example.aiagent.customer.memory.entity.CsConversationMemoryEntity;
import com.example.aiagent.customer.memory.mapper.CsConversationMemoryMapper;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 客服 Agent 会话记忆服务 —— 阶段 A 核心。
 *
 * <p><b>职责</b>：封装 {@code cs_conversation_memory} 表的读写，给 AgentGraph 的
 * MemoryLoad 节点（读）和 FinalAnswer 节点里的 writeConversationMemory（写）调用。</p>
 *
 * <p><b>协作关系</b>：</p>
 * <ul>
 *   <li>读路径：{@code CustomerServiceAgentGraphService#executeMemoryLoad}
 *       → {@link #loadMemoryContext(Long, Long, Long)}
 *       → 返回 memoryContext（含 activeSlots / currentTopic / summary）注入图 state。</li>
 *   <li>写路径：{@code CustomerServiceAgentGraphService#writeConversationMemory}
 *       → {@link #upsertSlots(Long, Long, Long, Map, String, String, String, String)}
 *       → 落库（存在则 UPDATE 合并槽位，不存在则 INSERT）。</li>
 * </ul>
 *
 * <p><b>为什么不放进 CustomerServiceAgentGraphService 自己写 SQL</b>：图服务已经 800+ 行，
 * 记忆读写有独立的合并/JSON 解析/异常兜底逻辑，抽出来便于单测和后续阶段 B 扩展
 * （B 阶段会加 cs_customer_memory_event 的写入，也要走这个服务）。</p>
 *
 * <p><b>为什么不继承 ServiceImpl&lt;Mapper, Entity&gt;</b>：对齐项目惯例（CopilotService、
 * CustomerFoundationService 都是手写 @Service + 构造注入 Mapper），不绑死 MyBatis-Plus 的 ServiceImpl 抽象。</p>
 *
 * <p><b>槽位合并规则</b>（对应计划书「Slot 覆盖规则」）：</p>
 * <ul>
 *   <li>同 conversationId 内：新 delta 直接覆盖 existing 的同名 key，其它 key 保留。</li>
 *   <li>跨会话合并：不存在。跨会话靠读取时按 conversationId 隔离，每会话一行。</li>
 * </ul>
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class CustomerAgentMemoryService {

    /** slots_json 反序列化的目标类型：Map&lt;String, Object&gt;。 */
    private static final TypeReference<Map<String, Object>> SLOTS_TYPE = new TypeReference<>() {};

    private final CsConversationMemoryMapper conversationMemoryMapper;
    private final ObjectMapper objectMapper;

    /**
     * 加载指定会话的记忆上下文（读路径，MemoryLoad 节点调用）。
     *
     * <p><b>容错策略</b>：找不到记录 / JSON 解析失败都返回空 Map，<b>绝不抛异常</b>。
     * 原因：MemoryLoad 是图执行的第一个节点，它挂了整轮对话就废了；
     * 记忆缺失最多让多轮指代消解失效（降级回纯文本历史），但主链路必须能跑。</p>
     *
     * @param tenantId       租户 ID
     * @param customerId     客户 ID（阶段 A 仅用于回填，检索按 conversationId）
     * @param conversationId 会话 ID
     * @return memoryContext，含 activeSlots（Map）、currentTopic、summary、lastIntent；
     *         找不到时返回空 Map（调用方按空处理）
     */
    public Map<String, Object> loadMemoryContext(Long tenantId, Long customerId, Long conversationId) {
        // 第 1 步：按 (tenantId, conversationId) 唯一定位一行。加 tenantId 是多租户硬隔离。
        CsConversationMemoryEntity entity = selectByConversation(tenantId, conversationId);
        if (entity == null) {
            // 第一次对话或记忆还没写入：返回空 Map，让 ContextLoad/ToolExecution 按无记忆处理。
            return Map.of();
        }

        // 第 2 步：组装 memoryContext 返回给图 state。
        Map<String, Object> memoryContext = new LinkedHashMap<>();
        // activeSlots 是核心 —— ContextLoad 会从中取 activeOrderNo 补进 allowedOrderNos。
        memoryContext.put("activeSlots", parseSlots(entity.getSlotsJson()));
        memoryContext.put("currentTopic", entity.getCurrentTopic());
        memoryContext.put("lastIntent", entity.getLastIntent());
        memoryContext.put("summary", entity.getSummary());
        return memoryContext;
    }

    /**
     * 写入/更新会话记忆（写路径，FinalAnswer 节点里的 writeConversationMemory 调用）。
     *
     * <p><b>upsert 语义</b>：同 (tenantId, conversationId) 已存在则 UPDATE（slots 走合并语义），
     * 不存在则 INSERT。一个会话始终只有一行。</p>
     *
     * <p><b>事务</b>：加 {@code @Transactional}，保证 select + insert/update 的原子性
     * （虽然并发概率低，但若两个请求同时进来判断「不存在」，会触发 UNIQUE 约束其中一个失败，
     * 事务 + 异常重试兜底。本阶段先不加重试，靠 UNIQUE 约束防住重复行）。</p>
     *
     * @param tenantId       租户 ID
     * @param customerId     客户 ID
     * @param conversationId 会话 ID
     * @param slotsDelta     本轮新增/变更的槽位（如 activeOrderNo）；为 null/空时不覆盖已有槽位
     * @param currentTopic   当前主题；null 表示不更新该字段
     * @param lastIntent     最近意图；null 表示不更新
     * @param lastRiskLevel  最近风险等级；null 表示不更新
     * @param summary        本轮摘要；null 表示不更新
     */
    @Transactional
    public void upsertSlots(Long tenantId,
                            Long customerId,
                            Long conversationId,
                            Map<String, Object> slotsDelta,
                            String currentTopic,
                            String lastIntent,
                            String lastRiskLevel,
                            String summary) {
        LocalDateTime now = LocalDateTime.now();
        CsConversationMemoryEntity existing = selectByConversation(tenantId, conversationId);

        if (existing == null) {
            // 第 1 步：首次写入 —— INSERT。slotsDelta 直接作为初始 slots。
            CsConversationMemoryEntity entity = new CsConversationMemoryEntity();
            entity.setTenantId(tenantId);
            entity.setConversationId(conversationId);
            entity.setCustomerId(customerId);
            entity.setSlotsJson(toJson(slotsDelta == null ? Map.of() : slotsDelta));
            entity.setCurrentTopic(currentTopic);
            entity.setLastIntent(lastIntent);
            entity.setLastRiskLevel(lastRiskLevel);
            entity.setSummary(summary);
            entity.setVersion(0);
            entity.setCreatedAt(now);
            entity.setUpdatedAt(now);
            conversationMemoryMapper.insert(entity);
            log.debug("会话记忆首次写入：tenantId={}, conversationId={}, slots={}",
                    tenantId, conversationId, slotsDelta);
            return;
        }

        // 第 2 步：已存在 —— UPDATE。slots 走合并语义（delta 覆盖 existing 同名 key，其它保留），
        // 其它字段按「null 表示不更新」语义处理（避免把上一轮的 currentTopic 误清空）。
        Map<String, Object> mergedSlots = mergeSlots(parseSlots(existing.getSlotsJson()), slotsDelta);
        existing.setSlotsJson(toJson(mergedSlots));
        if (currentTopic != null) {
            existing.setCurrentTopic(currentTopic);
        }
        if (lastIntent != null) {
            existing.setLastIntent(lastIntent);
        }
        if (lastRiskLevel != null) {
            existing.setLastRiskLevel(lastRiskLevel);
        }
        if (summary != null) {
            existing.setSummary(summary);
        }
        existing.setUpdatedAt(now);
        conversationMemoryMapper.updateById(existing);
        log.debug("会话记忆更新：tenantId={}, conversationId={}, mergedSlots={}",
                tenantId, conversationId, mergedSlots);
    }

    // ============================================================
    // 私有工具方法
    // ============================================================

    /** 按 (tenantId, conversationId) 唯一查一行；不存在返回 null。 */
    private CsConversationMemoryEntity selectByConversation(Long tenantId, Long conversationId) {
        LambdaQueryWrapper<CsConversationMemoryEntity> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(CsConversationMemoryEntity::getTenantId, tenantId)
                .eq(CsConversationMemoryEntity::getConversationId, conversationId);
        return conversationMemoryMapper.selectOne(wrapper);
    }

    /**
     * 把 slots_json 字符串反序列化成 Map；空串/异常都返回空 Map。
     *
     * <p>异常兜底很重要：JSONB 字段被人工改成非法 JSON 时不该让整个 AgentGraph 崩。</p>
     */
    private Map<String, Object> parseSlots(String slotsJson) {
        if (!StringUtils.hasText(slotsJson)) {
            return new LinkedHashMap<>();
        }
        try {
            Map<String, Object> parsed = objectMapper.readValue(slotsJson, SLOTS_TYPE);
            // 用 LinkedHashMap 保证可变性，mergeSlots 才能往里 put。
            return new LinkedHashMap<>(parsed);
        } catch (JsonProcessingException e) {
            log.warn("slots_json 解析失败，降级为空 Map：slotsJson={}, err={}", slotsJson, e.getMessage());
            return new LinkedHashMap<>();
        }
    }

    /**
     * 槽位合并：delta 的每个 entry 覆盖 existing 的同名 key，existing 独有的 key 保留。
     *
     * <p>这对应计划书「同会话内 Slot 覆盖规则：新值直接覆盖旧值」。
     * 例如 existing={activeOrderNo:RO-001, lastActionType:REFUND}，delta={activeOrderNo:RO-002}
     * → 合并后={activeOrderNo:RO-002, lastActionType:REFUND}。</p>
     */
    private Map<String, Object> mergeSlots(Map<String, Object> existing, Map<String, Object> delta) {
        Map<String, Object> merged = new LinkedHashMap<>(existing);
        if (delta != null) {
            merged.putAll(delta);
        }
        return merged;
    }

    /** Map → JSON 字符串；序列化失败（理论不会）兜底成 "{}"。 */
    private String toJson(Map<String, Object> slots) {
        try {
            return objectMapper.writeValueAsString(slots);
        } catch (JsonProcessingException e) {
            log.warn("slots 序列化失败，降级为空对象：slots={}, err={}", slots, e.getMessage());
            return "{}";
        }
    }
}
