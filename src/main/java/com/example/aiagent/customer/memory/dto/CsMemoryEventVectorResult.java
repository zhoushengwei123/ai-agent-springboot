package com.example.aiagent.customer.memory.dto;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 长期事件向量检索结果（阶段 C）。
 *
 * <p>由 {@code CsCustomerMemoryEventEmbeddingMapper.searchByVector} 返回，
 * 是「向量召回 + JOIN 事件表」的投影：既有向量距离（distance，用于排序），
 * 又有事件元数据（eventType/content/confidence 等，用于组装召回结果给 prompt）。</p>
 *
 * <p>对应计划书 §7.2 的 relatedMemories 输出结构 —— score 字段（相似度）由 service 层
 * 用 {@code 1 - distance} 转换后塞进 Map，不直接在 SQL 算（保持 SQL 简单）。</p>
 *
 * @param eventId       事件 ID
 * @param eventType     事件类型（BUSINESS_ACTION_EXECUTED 等）
 * @param content       人可读事件描述（用于向量召回 + 注入 prompt）
 * @param sourceType    来源类型（BUSINESS_ACTION/TOOL_RESULT 等）
 * @param confidence    置信度
 * @param importance    重要性
 * @param customerId    客户 ID
 * @param conversationId 来源会话 ID（可空）
 * @param createdAt     事件创建时间（阶段 I 新增：finalScore 的 recency 项需要）
 * @param distance      余弦距离（0~2，越小越相似；service 层转 similarity = 1 - distance）
 */
public record CsMemoryEventVectorResult(
        Long eventId,
        String eventType,
        String content,
        String sourceType,
        BigDecimal confidence,
        BigDecimal importance,
        Long customerId,
        Long conversationId,
        LocalDateTime createdAt,
        double distance
) {
}
