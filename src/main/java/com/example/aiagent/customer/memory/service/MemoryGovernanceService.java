package com.example.aiagent.customer.memory.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.example.aiagent.customer.memory.entity.CsCustomerMemoryEventEntity;
import com.example.aiagent.customer.memory.mapper.CsCustomerMemoryEventMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 长期记忆治理服务 —— 阶段 D 核心。
 *
 * <p><b>职责</b>：长期记忆的「运维 / 批处理」操作，与 {@link CustomerAgentEventMemoryService}
 * 的「写入 + 召回」正交。包含四类治理动作：</p>
 * <ul>
 *   <li>{@link #archiveOldMemories} —— 主动遗忘：归档低 importance + 长期未访问的事件（软遗忘）。</li>
 *   <li>{@link #deleteCustomerMemories} —— 物理删除：客户行使「被遗忘权」时清空全部记忆（GDPR/个保法）。</li>
 *   <li>{@link #purgeExpiredHighPii} —— 物理删除过期的 HIGH PII 记忆（合规要求）。</li>
 *   <li>{@link #restoreArchivedMemory} —— 恢复误归档的记忆事件（软遗忘的反向治理动作）。</li>
 *   <li>{@link #listCustomerMemories} —— 查询某客户记忆，给治理面板用（可观测）。</li>
 * </ul>
 *
 * <p><b>为什么不放进 {@link CustomerAgentEventMemoryService}</b>：职责不同 ——
 * EventMemoryService 是「实时读写」（写入点 + 召回，被 AgentGraph 主链路调用），
 * 本服务是「离线批处理」（手动 POST 触发，运维/合规场景）。
 * 拆开后 EventMemoryService 保持精简（不混入运维逻辑），本服务可独立演进（未来加 @Scheduled 也不影响主链路）。</p>
 *
 * <p><b>调度方式</b>：手动 POST 接口触发（对齐项目现有风格：PendingActionController.expireOverdue /
 * QualityController.check）。不引 @Scheduled/@EnableScheduling，避免线程池配置复杂度，
 * 多实例时人工可控。如需自动化，未来加 @Scheduled 或外部调度（Airflow/K8s CronJob）调这些 API 即可。</p>
 *
 * <p><b>关键设计巧思</b>：</p>
 * <ul>
 *   <li>召回链路（阶段 C 写的）已自动尊重 {@code archived_at}（{@code IS NULL} 过滤），
 *       本服务只写 archived_at 字段就完成了「软遗忘」—— <b>零侵入召回代码</b>。</li>
 *   <li>embedding 行靠 FK {@code ON DELETE CASCADE} 自动清，删除逻辑<b>不用碰 embedding 表</b>。</li>
 *   <li>不做 importance 衰减重算（会让向量化状态失配），用 archived_at 软遗忘等价覆盖业务目标。</li>
 * </ul>
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class MemoryGovernanceService {

    /** 归档阈值：importance < 0.3 的事件进入归档候选（ORDER_QUERIED=0.3 不归档，<0.3 才归档）。 */
    private static final BigDecimal ARCHIVE_THRESHOLD = new BigDecimal("0.3000");
    /** 归档候选的「长期未访问」阈值：180 天（last_accessed_at 距今 > 180 天 OR 为 NULL）。 */
    private static final int ARCHIVE_INACTIVE_DAYS = 180;
    /** HIGH PII 等级常量（purgeExpiredHighPii 用）。 */
    private static final String PII_HIGH = "HIGH";

    private final CsCustomerMemoryEventMapper eventMapper;

    /**
     * 主动遗忘：归档低 importance + 长期未访问的事件（软遗忘）。
     *
     * <p><b>归档条件</b>（同时满足）：</p>
     * <ol>
     *   <li>{@code importance < 0.3}：低价值事件（高频查询类，长期看没必要保留在主召回池）。</li>
     *   <li>{@code archived_at IS NULL}：尚未归档（避免重复归档）。</li>
     *   <li>{@code last_accessed_at < now-180d OR last_accessed_at IS NULL}：长期未被召回的。
     *       <b>NULL 处理</b>：阶段 B/C 早期事件写入时 markAccessed 还没接入，last_accessed_at 是 NULL，
     *       这些老事件也该归档（用 OR isNull 兜底）。</li>
     * </ol>
     *
     * <p><b>软遗忘 vs 物理删除</b>：写 archived_at 让召回 SQL 自动排除（IS NULL 过滤），
     * 但事件行仍保留（审计可回溯）。客户投诉"为什么这么判"时能查出"系统当时基于这条记忆决策"。</p>
     *
     * @param tenantId 租户 ID（多租户硬隔离，避免误归档别的租户的记忆）
     * @return 归档条数（便于审计/上报）
     */
    public int archiveOldMemories(Long tenantId) {
        LocalDateTime cutoff = LocalDateTime.now().minusDays(ARCHIVE_INACTIVE_DAYS);
        // 第 1 步：查询归档候选。and(w -> w.lt(...).or().isNull(...)) 处理 last_accessed_at 的 NULL。
        List<CsCustomerMemoryEventEntity> stale = eventMapper.selectList(new LambdaQueryWrapper<CsCustomerMemoryEventEntity>()
                .eq(CsCustomerMemoryEventEntity::getTenantId, tenantId)
                .lt(CsCustomerMemoryEventEntity::getImportance, ARCHIVE_THRESHOLD)
                .isNull(CsCustomerMemoryEventEntity::getArchivedAt)
                .and(w -> w.lt(CsCustomerMemoryEventEntity::getLastAccessedAt, cutoff)
                        .or().isNull(CsCustomerMemoryEventEntity::getLastAccessedAt)));
        if (stale.isEmpty()) {
            log.info("归档任务完成（无候选）：tenantId={}", tenantId);
            return 0;
        }
        // 第 2 步：批量写 archived_at + updated_at。
        // 不用一条 UPDATE SQL 是因为要同时更新 updated_at（项目约定手动 set），逐条 updateById 最稳。
        LocalDateTime now = LocalDateTime.now();
        for (CsCustomerMemoryEventEntity e : stale) {
            e.setArchivedAt(now);
            e.setUpdatedAt(now);
            eventMapper.updateById(e);
        }
        log.info("归档任务完成：tenantId={}, count={}", tenantId, stale.size());
        return stale.size();
    }

    /**
     * 物理删除某客户全部记忆（被遗忘权 / GDPR / 个保法）。
     *
     * <p><b>触发场景</b>：客户主动行使「被遗忘权」，要求清空自己的全部记忆数据。</p>
     *
     * <p><b>embedding 表的处理</b>：cs_customer_memory_embedding.memory_event_id 外键带
     * {@code ON DELETE CASCADE}，事件行物理删除时向量行自动跟着删，<b>本方法不用单独清 embedding 表</b>。</p>
     *
     * <p><b>不可逆</b>：物理删除（不是 archived_at 软删除）。调用方（Controller）应做权限校验 +
     * 二次确认，避免误删。</p>
     *
     * @param tenantId   租户 ID（多租户硬隔离，防越权删别人租户的客户）
     * @param customerId 客户 ID
     * @return 删除条数
     */
    public int deleteCustomerMemories(Long tenantId, Long customerId) {
        // eventMapper.delete 返回受影响行数；embedding 行靠 FK CASCADE 自动清。
        int count = eventMapper.delete(new LambdaQueryWrapper<CsCustomerMemoryEventEntity>()
                .eq(CsCustomerMemoryEventEntity::getTenantId, tenantId)
                .eq(CsCustomerMemoryEventEntity::getCustomerId, customerId));
        log.info("客户记忆已物理删除（被遗忘权）：tenantId={}, customerId={}, count={}", tenantId, customerId, count);
        return count;
    }

    /**
     * 物理删除过期的 HIGH PII 记忆（合规要求）。
     *
     * <p><b>条件</b>：{@code pii_level='HIGH' AND expires_at IS NOT NULL AND expires_at < now}。
     * HIGH PII（手机号/身份证/银行卡原文）过期后必须物理删除（不只是 archived_at 软遗忘），
     * 这是数据合规的硬要求。</p>
     *
     * <p><b>阶段 G 后的闭环</b>：{@link MemoryPiiSanitizer} 会在长期记忆写入前识别高敏 PII，
     * 把 {@code pii_level} 写成 {@code HIGH}，并强制写 {@code expires_at}。
     * 因此本方法不再只是“架子就位”，而是真正负责把过期 HIGH PII 物理删除。</p>
     *
     * @param tenantId 租户 ID
     * @return 删除条数
     */
    public int purgeExpiredHighPii(Long tenantId) {
        int count = eventMapper.delete(new LambdaQueryWrapper<CsCustomerMemoryEventEntity>()
                .eq(CsCustomerMemoryEventEntity::getTenantId, tenantId)
                .eq(CsCustomerMemoryEventEntity::getPiiLevel, PII_HIGH)
                .isNotNull(CsCustomerMemoryEventEntity::getExpiresAt)
                .lt(CsCustomerMemoryEventEntity::getExpiresAt, LocalDateTime.now()));
        log.info("HIGH PII 过期清理：tenantId={}, count={}", tenantId, count);
        return count;
    }

    /**
     * 恢复一条已归档的长期记忆事件。
     *
     * <p><b>为什么需要 restore</b>：阶段 D 的 archive 是软遗忘（写 {@code archived_at}），
     * 本质上是把记忆从召回池里移出去，而不是删除证据。软遗忘的优势之一就是可逆：
     * 如果合规人员或业务专家确认某条记忆被误归档，可以把 {@code archived_at} 清空，让召回 SQL
     * 再次把它纳入候选。</p>
     *
     * <p><b>为什么要求 tenantId + customerId + memoryEventId 三个条件</b>：
     * 仅按 memoryEventId 恢复虽然也能命中主键，但治理 API 面向多租户和客户维度；
     * 三重条件能防止“拿到别的租户/客户的 eventId 后误恢复”的越权风险。</p>
     *
     * <p><b>返回 0 的含义</b>：不存在、不是该租户/客户的事件、或本来就未归档，都会返回 0。
     * Controller 会把返回值写入治理审计，便于后续排查“为什么点了恢复但没有变化”。</p>
     *
     * @param tenantId      租户 ID
     * @param customerId    客户 ID
     * @param memoryEventId 长期记忆事件 ID
     * @return 恢复条数（0 或 1）
     */
    public int restoreArchivedMemory(Long tenantId, Long customerId, Long memoryEventId) {
        // 第 1 步：按 tenant/customer/event 三重条件取事件，避免跨租户或跨客户误恢复。
        CsCustomerMemoryEventEntity event = eventMapper.selectOne(new LambdaQueryWrapper<CsCustomerMemoryEventEntity>()
                .eq(CsCustomerMemoryEventEntity::getId, memoryEventId)
                .eq(CsCustomerMemoryEventEntity::getTenantId, tenantId)
                .eq(CsCustomerMemoryEventEntity::getCustomerId, customerId)
                .last("LIMIT 1"));
        if (event == null || event.getArchivedAt() == null) {
            log.info("记忆恢复跳过：tenantId={}, customerId={}, memoryEventId={}, reason=not_found_or_not_archived",
                    tenantId, customerId, memoryEventId);
            return 0;
        }

        // 第 2 步：清空 archived_at 即可恢复召回资格。
        // 阶段 C 的召回 SQL 已统一使用 archived_at IS NULL 过滤，所以这里不需要改召回逻辑。
        event.setArchivedAt(null);
        event.setUpdatedAt(LocalDateTime.now());
        eventMapper.updateById(event);
        log.info("记忆已恢复：tenantId={}, customerId={}, memoryEventId={}", tenantId, customerId, memoryEventId);
        return 1;
    }

    /**
     * 查询某客户的记忆事件列表（治理面板 / 审计用）。
     *
     * <p>按 created_at 倒序，含归档状态（archivedAt 是否非空），便于前端判断"这条记忆还在用还是已归档"。</p>
     *
     * @param tenantId   租户 ID
     * @param customerId 客户 ID
     * @param limit      返回条数上限（默认 50，由 Controller 传入）
     * @return 记忆事件 Map 列表，每条含 id/eventType/content/importance/archivedAt 等
     */
    public List<Map<String, Object>> listCustomerMemories(Long tenantId, Long customerId, int limit) {
        List<CsCustomerMemoryEventEntity> events = eventMapper.selectList(new LambdaQueryWrapper<CsCustomerMemoryEventEntity>()
                .eq(CsCustomerMemoryEventEntity::getTenantId, tenantId)
                .eq(CsCustomerMemoryEventEntity::getCustomerId, customerId)
                .orderByDesc(CsCustomerMemoryEventEntity::getCreatedAt)
                .last("LIMIT " + Math.max(1, Math.min(limit, 500))));   // 钳制到 [1,500] 防过大查询
        List<Map<String, Object>> result = new ArrayList<>(events.size());
        for (CsCustomerMemoryEventEntity e : events) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", e.getId());
            item.put("eventType", e.getEventType());
            item.put("sourceType", e.getSourceType());
            item.put("content", e.getContent());
            item.put("importance", e.getImportance());
            item.put("confidence", e.getConfidence());
            item.put("piiLevel", e.getPiiLevel());
            item.put("expiresAt", e.getExpiresAt());
            item.put("archived", e.getArchivedAt() != null);          // boolean 便于前端判断
            item.put("archivedAt", e.getArchivedAt());
            item.put("lastAccessedAt", e.getLastAccessedAt());
            item.put("createdAt", e.getCreatedAt());
            result.add(item);
        }
        return result;
    }
}
