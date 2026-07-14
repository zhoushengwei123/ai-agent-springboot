package com.example.aiagent.customer.memory.controller;

import com.example.aiagent.customer.memory.messaging.MemoryEmbeddingOutboxPublishService;
import com.example.aiagent.customer.memory.service.MemoryGovernanceAuditService;
import com.example.aiagent.customer.memory.service.MemoryEmbeddingOutboxService;
import com.example.aiagent.customer.memory.service.MemoryRecallLogService;
import com.example.aiagent.customer.memory.service.MemoryGovernanceService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 客户长期记忆治理 Controller（阶段 D / E / F / G / H）。
 *
 * <p><b>定位</b>：长期记忆的「运维 / 合规」API 集中入口。区别于 chat-graph（运行时读写记忆），
 * 本 Controller 提供「手动触发的批处理」操作：归档、删除、查询。给运维 / 客服后台 / 合规审计用。</p>
 *
 * <p><b>调度方式</b>：手动 POST/DELETE 触发（对齐项目现有风格：PendingActionController.expireOverdue /
 * QualityController.check）。不引 @Scheduled，未来如需自动化可由外部调度（K8s CronJob / Airflow）
 * 周期调这些 API。</p>
 *
 * <p><b>多租户硬隔离</b>：所有接口强制 {@code @RequestParam Long tenantId}（不接受 body 里隐式传）。
 * DELETE 尤其重要 —— 防止跨租户误删别人租户的客户记忆。</p>
 *
 * <p><b>阶段 F 权限与审计</b>：所有治理接口都要求 {@code operatorId/operatorRole/reason/requestId}
 * 这组治理上下文（requestId 可为空，但建议前端/工单系统必传）。当前版本没有接 Spring Security，
 * operatorRole 仍由请求参数传入，只做最小角色白名单校验；后续接真实登录态时，Controller 签名可以不变，
 * 只需要把这些字段从认证上下文取出来。</p>
 *
 * <p><b>路径前缀</b>：{@code /api/v1/cs/memory/...}，customer 域统一 {@code /api/v1/cs/} 前缀。</p>
 */
@RestController
@RequiredArgsConstructor
@RequestMapping(value = "/api/v1/cs/memory", produces = MediaType.APPLICATION_JSON_VALUE + ";charset=UTF-8")
public class CustomerMemoryController {

    /** 默认查询条数上限（治理面板单页展示）。 */
    private static final int DEFAULT_LIST_LIMIT = 50;

    private final MemoryGovernanceService memoryGovernanceService;
    /**
     * 阶段 F 新增：治理审计与权限占位服务。
     *
     * <p>Controller 每个入口遵循同一套路：
     * 先构造 {@code GovernanceAuditCommand}，再做角色/reason/confirm 校验，
     * 然后执行真实治理动作，最后写 SUCCESS/FAILED/DENIED 审计。</p>
     */
    private final MemoryGovernanceAuditService memoryGovernanceAuditService;
    /**
     * 阶段 H 新增：长期记忆 embedding Outbox Worker。
     *
     * <p>治理 API 负责手动触发 outbox 处理和查询任务状态；真正的向量生成与重试策略放在 Service 层。</p>
     */
    private final MemoryEmbeddingOutboxService memoryEmbeddingOutboxService;
    /**
     * 阶段 K 新增：Polling Publisher 服务。
     *
     * <p>POST /embedding-outbox/run 的语义在阶段 K 改为"立即触发一次 Polling Publisher 投递"
     * （不再是阶段 H 的"消费 outbox 生成向量"，消费已由 @KafkaListener 接管）。</p>
     */
    private final MemoryEmbeddingOutboxPublishService memoryEmbeddingOutboxPublishService;
    /**
     * 阶段 E 新增：记忆召回日志查询服务。
     *
     * <p>治理 Controller 不只负责“删记忆/归档记忆”，也要能回答“本轮到底召回了哪些记忆”。
     * 因此这里暴露只读查询接口，方便 Apifox、前端治理面板和后续 Eval 调试复用。</p>
     */
    private final MemoryRecallLogService memoryRecallLogService;

    /**
     * 查询某客户的记忆事件列表（治理面板 / 审计用）。
     *
     * <p>GET /api/v1/cs/memory/customers/{customerId}?tenantId=1&limit=50
     * &operatorId=100&operatorRole=COMPLIANCE&reason=case-review&requestId=REQ-001</p>
     *
     * @return 记忆事件 Map 列表（按 created_at 倒序，含 archived 标记）
     */
    @GetMapping("/customers/{customerId}")
    public List<Map<String, Object>> listCustomerMemories(@PathVariable("customerId") Long customerId,
                                                          @RequestParam("tenantId") Long tenantId,
                                                          @RequestParam(value = "limit", defaultValue = "50") int limit,
                                                          @RequestParam(value = "operatorId", required = false) Long operatorId,
                                                          @RequestParam(value = "operatorRole", required = false) String operatorRole,
                                                          @RequestParam(value = "reason", required = false) String reason,
                                                          @RequestParam(value = "requestId", required = false) String requestId) {
        int effectiveLimit = limit <= 0 ? DEFAULT_LIST_LIMIT : limit;
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("customerId", customerId);
        payload.put("limit", effectiveLimit);
        MemoryGovernanceAuditService.GovernanceAuditCommand command = memoryGovernanceAuditService.command(
                tenantId,
                MemoryGovernanceAuditService.ACTION_LIST,
                MemoryGovernanceAuditService.TARGET_CUSTOMER,
                customerId,
                operatorId,
                operatorRole,
                reason,
                requestId,
                payload);
        memoryGovernanceAuditService.requireReadAccess(command);
        try {
            List<Map<String, Object>> result = memoryGovernanceService.listCustomerMemories(tenantId, customerId, effectiveLimit);
            memoryGovernanceAuditService.recordSuccess(command, result.size());
            return result;
        } catch (RuntimeException e) {
            memoryGovernanceAuditService.recordFailure(command, e);
            throw e;
        }
    }

    /**
     * 查询某客户最近的长期记忆召回日志。
     *
     * <p>GET /api/v1/cs/memory/recall-logs/customers/{customerId}?tenantId=1&limit=20
     * &operatorId=100&operatorRole=COMPLIANCE&reason=recall-debug&requestId=REQ-002</p>
     *
     * <p>典型 debug 顺序：先调 chat-graph 触发 MemoryLoad，再用 customerId 查最近日志，
     * 看 candidates / adoptedIds / recallMs，判断“为什么召回了这些记忆”。</p>
     */
    @GetMapping("/recall-logs/customers/{customerId}")
    public List<Map<String, Object>> listCustomerRecallLogs(@PathVariable("customerId") Long customerId,
                                                            @RequestParam("tenantId") Long tenantId,
                                                            @RequestParam(value = "limit", defaultValue = "20") int limit,
                                                            @RequestParam(value = "operatorId", required = false) Long operatorId,
                                                            @RequestParam(value = "operatorRole", required = false) String operatorRole,
                                                            @RequestParam(value = "reason", required = false) String reason,
                                                            @RequestParam(value = "requestId", required = false) String requestId) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("customerId", customerId);
        payload.put("limit", limit);
        MemoryGovernanceAuditService.GovernanceAuditCommand command = memoryGovernanceAuditService.command(
                tenantId,
                MemoryGovernanceAuditService.ACTION_LIST_RECALL_LOG,
                MemoryGovernanceAuditService.TARGET_CUSTOMER,
                customerId,
                operatorId,
                operatorRole,
                reason,
                requestId,
                payload);
        memoryGovernanceAuditService.requireReadAccess(command);
        try {
            List<Map<String, Object>> result = memoryRecallLogService.listCustomerRecallLogs(tenantId, customerId, limit);
            memoryGovernanceAuditService.recordSuccess(command, result.size());
            return result;
        } catch (RuntimeException e) {
            memoryGovernanceAuditService.recordFailure(command, e);
            throw e;
        }
    }

    /**
     * 查询某会话最近的长期记忆召回日志。
     *
     * <p>GET /api/v1/cs/memory/recall-logs/conversations/{conversationId}?tenantId=1&limit=20
     * &operatorId=100&operatorRole=COMPLIANCE&reason=single-run-debug&requestId=REQ-003</p>
     *
     * <p>按 conversationId 查比按 customerId 更聚焦，适合单轮接口验收：
     * response 里拿到 conversationId 后，立即看该会话最近的 MemoryLoad 召回记录。</p>
     */
    @GetMapping("/recall-logs/conversations/{conversationId}")
    public List<Map<String, Object>> listConversationRecallLogs(@PathVariable("conversationId") Long conversationId,
                                                                @RequestParam("tenantId") Long tenantId,
                                                                @RequestParam(value = "limit", defaultValue = "20") int limit,
                                                                @RequestParam(value = "operatorId", required = false) Long operatorId,
                                                                @RequestParam(value = "operatorRole", required = false) String operatorRole,
                                                                @RequestParam(value = "reason", required = false) String reason,
                                                                @RequestParam(value = "requestId", required = false) String requestId) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("conversationId", conversationId);
        payload.put("limit", limit);
        MemoryGovernanceAuditService.GovernanceAuditCommand command = memoryGovernanceAuditService.command(
                tenantId,
                MemoryGovernanceAuditService.ACTION_LIST_RECALL_LOG,
                MemoryGovernanceAuditService.TARGET_CONVERSATION,
                null,
                operatorId,
                operatorRole,
                reason,
                requestId,
                payload);
        memoryGovernanceAuditService.requireReadAccess(command);
        try {
            List<Map<String, Object>> result = memoryRecallLogService.listConversationRecallLogs(tenantId, conversationId, limit);
            memoryGovernanceAuditService.recordSuccess(command, result.size());
            return result;
        } catch (RuntimeException e) {
            memoryGovernanceAuditService.recordFailure(command, e);
            throw e;
        }
    }

    /**
     * 物理删除某客户全部记忆（被遗忘权 / GDPR / 个保法）。
     *
     * <p>DELETE /api/v1/cs/memory/customers/{customerId}?tenantId=1
     * &operatorId=100&operatorRole=COMPLIANCE&reason=right-to-be-forgotten&requestId=REQ-004&confirm=true</p>
     *
     * <p><b>不可逆</b>：物理删除（embedding 行靠 FK CASCADE 自动清）。
     * 阶段 F 起必须带 {@code confirm=true}，并把 operator/reason/requestId/affectedCount 写入审计表。</p>
     *
     * @return {@code {deletedCount: N, auditId: X}}
     */
    @DeleteMapping("/customers/{customerId}")
    public Map<String, Object> deleteCustomerMemories(@PathVariable("customerId") Long customerId,
                                                      @RequestParam("tenantId") Long tenantId,
                                                      @RequestParam(value = "operatorId", required = false) Long operatorId,
                                                      @RequestParam(value = "operatorRole", required = false) String operatorRole,
                                                      @RequestParam(value = "reason", required = false) String reason,
                                                      @RequestParam(value = "requestId", required = false) String requestId,
                                                      @RequestParam(value = "confirm", defaultValue = "false") boolean confirm) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("customerId", customerId);
        payload.put("confirm", confirm);
        MemoryGovernanceAuditService.GovernanceAuditCommand command = memoryGovernanceAuditService.command(
                tenantId,
                MemoryGovernanceAuditService.ACTION_DELETE_CUSTOMER,
                MemoryGovernanceAuditService.TARGET_CUSTOMER,
                customerId,
                operatorId,
                operatorRole,
                reason,
                requestId,
                payload);
        memoryGovernanceAuditService.requireConfirmedDeleteAccess(command);
        try {
            int count = memoryGovernanceService.deleteCustomerMemories(tenantId, customerId);
            Long auditId = memoryGovernanceAuditService.recordSuccess(command, count);
            return responseWithAudit("deletedCount", count, auditId);
        } catch (RuntimeException e) {
            memoryGovernanceAuditService.recordFailure(command, e);
            throw e;
        }
    }

    /**
     * 手动触发主动遗忘：归档低 importance + 长期未访问的事件。
     *
     * <p>POST /api/v1/cs/memory/archive-old?tenantId=1
     * &operatorId=100&operatorRole=COMPLIANCE&reason=scheduled-cleanup&requestId=REQ-005</p>
     *
     * <p>归档条件：{@code importance<0.3 AND (last_accessed_at<now-180d OR IS NULL) AND archived_at IS NULL}。
     * 软遗忘 —— 召回 SQL 自动排除（IS NULL 过滤），事件行保留可审计。</p>
     *
     * @return {@code {archivedCount: N, auditId: X}}
     */
    @PostMapping("/archive-old")
    public Map<String, Object> archiveOldMemories(@RequestParam("tenantId") Long tenantId,
                                                  @RequestParam(value = "operatorId", required = false) Long operatorId,
                                                  @RequestParam(value = "operatorRole", required = false) String operatorRole,
                                                  @RequestParam(value = "reason", required = false) String reason,
                                                  @RequestParam(value = "requestId", required = false) String requestId) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("tenantId", tenantId);
        MemoryGovernanceAuditService.GovernanceAuditCommand command = memoryGovernanceAuditService.command(
                tenantId,
                MemoryGovernanceAuditService.ACTION_ARCHIVE_OLD,
                MemoryGovernanceAuditService.TARGET_TENANT,
                null,
                operatorId,
                operatorRole,
                reason,
                requestId,
                payload);
        memoryGovernanceAuditService.requireMutationAccess(command);
        try {
            int count = memoryGovernanceService.archiveOldMemories(tenantId);
            Long auditId = memoryGovernanceAuditService.recordSuccess(command, count);
            return responseWithAudit("archivedCount", count, auditId);
        } catch (RuntimeException e) {
            memoryGovernanceAuditService.recordFailure(command, e);
            throw e;
        }
    }

    /**
     * 手动触发 HIGH PII 过期清理。
     *
     * <p>POST /api/v1/cs/memory/purge-high-pii?tenantId=1
     * &operatorId=100&operatorRole=COMPLIANCE&reason=pii-retention-expired&requestId=REQ-006</p>
     *
     * <p>阶段 G 起 {@code MemoryPiiSanitizer} 会写入 HIGH PII 与 expires_at，
     * 因此这个接口已经是端到端物理清理闭环。</p>
     *
     * @return {@code {purgedCount: N, auditId: X}}
     */
    @PostMapping("/purge-high-pii")
    public Map<String, Object> purgeExpiredHighPii(@RequestParam("tenantId") Long tenantId,
                                                   @RequestParam(value = "operatorId", required = false) Long operatorId,
                                                   @RequestParam(value = "operatorRole", required = false) String operatorRole,
                                                   @RequestParam(value = "reason", required = false) String reason,
                                                   @RequestParam(value = "requestId", required = false) String requestId) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("tenantId", tenantId);
        MemoryGovernanceAuditService.GovernanceAuditCommand command = memoryGovernanceAuditService.command(
                tenantId,
                MemoryGovernanceAuditService.ACTION_PURGE_HIGH_PII,
                MemoryGovernanceAuditService.TARGET_TENANT,
                null,
                operatorId,
                operatorRole,
                reason,
                requestId,
                payload);
        memoryGovernanceAuditService.requireMutationAccess(command);
        try {
            int count = memoryGovernanceService.purgeExpiredHighPii(tenantId);
            Long auditId = memoryGovernanceAuditService.recordSuccess(command, count);
            return responseWithAudit("purgedCount", count, auditId);
        } catch (RuntimeException e) {
            memoryGovernanceAuditService.recordFailure(command, e);
            throw e;
        }
    }

    /**
     * 一键治理：archive + purge 一起跑。
     *
     * <p>POST /api/v1/cs/memory/governance/run?tenantId=1
     * &operatorId=100&operatorRole=COMPLIANCE&reason=manual-governance-run&requestId=REQ-007</p>
     *
     * <p>便于定时任务 / 外部调度一次调两个动作。返回两个 count 便于审计。</p>
     *
     * @return {@code {archivedCount: N, purgedHighPiiCount: M, auditId: X}}
     */
    @PostMapping("/governance/run")
    public Map<String, Object> runGovernance(@RequestParam("tenantId") Long tenantId,
                                             @RequestParam(value = "operatorId", required = false) Long operatorId,
                                             @RequestParam(value = "operatorRole", required = false) String operatorRole,
                                             @RequestParam(value = "reason", required = false) String reason,
                                             @RequestParam(value = "requestId", required = false) String requestId) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("tenantId", tenantId);
        MemoryGovernanceAuditService.GovernanceAuditCommand command = memoryGovernanceAuditService.command(
                tenantId,
                MemoryGovernanceAuditService.ACTION_RUN_GOVERNANCE,
                MemoryGovernanceAuditService.TARGET_TENANT,
                null,
                operatorId,
                operatorRole,
                reason,
                requestId,
                payload);
        memoryGovernanceAuditService.requireMutationAccess(command);
        try {
            int archived = memoryGovernanceService.archiveOldMemories(tenantId);
            int purged = memoryGovernanceService.purgeExpiredHighPii(tenantId);
            Long auditId = memoryGovernanceAuditService.recordSuccess(command, archived + purged);
            // 用 LinkedHashMap 保证 JSON 字段顺序固定（便于日志/前端展示）。
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("archivedCount", archived);
            result.put("purgedHighPiiCount", purged);
            result.put("auditId", auditId);
            return result;
        } catch (RuntimeException e) {
            memoryGovernanceAuditService.recordFailure(command, e);
            throw e;
        }
    }

    /**
     * 恢复一条已归档的长期记忆。
     *
     * <p>POST /api/v1/cs/memory/customers/{customerId}/memories/{memoryEventId}/restore?tenantId=1
     * &operatorId=100&operatorRole=COMPLIANCE&reason=false-positive-archive&requestId=REQ-008</p>
     *
     * <p>这是软遗忘的反向治理动作：只清空 archived_at，不改 content/embedding。
     * 如果事件不存在或未归档，返回 restoredCount=0，仍会写 SUCCESS 审计，表示“这次恢复请求已处理”。</p>
     *
     * @return {@code {restoredCount: N, auditId: X}}
     */
    @PostMapping("/customers/{customerId}/memories/{memoryEventId}/restore")
    public Map<String, Object> restoreArchivedMemory(@PathVariable("customerId") Long customerId,
                                                     @PathVariable("memoryEventId") Long memoryEventId,
                                                     @RequestParam("tenantId") Long tenantId,
                                                     @RequestParam(value = "operatorId", required = false) Long operatorId,
                                                     @RequestParam(value = "operatorRole", required = false) String operatorRole,
                                                     @RequestParam(value = "reason", required = false) String reason,
                                                     @RequestParam(value = "requestId", required = false) String requestId) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("customerId", customerId);
        payload.put("memoryEventId", memoryEventId);
        MemoryGovernanceAuditService.GovernanceAuditCommand command = memoryGovernanceAuditService.command(
                tenantId,
                MemoryGovernanceAuditService.ACTION_RESTORE,
                MemoryGovernanceAuditService.TARGET_CUSTOMER,
                customerId,
                operatorId,
                operatorRole,
                reason,
                requestId,
                payload);
        memoryGovernanceAuditService.requireMutationAccess(command);
        try {
            int count = memoryGovernanceService.restoreArchivedMemory(tenantId, customerId, memoryEventId);
            Long auditId = memoryGovernanceAuditService.recordSuccess(command, count);
            return responseWithAudit("restoredCount", count, auditId);
        } catch (RuntimeException e) {
            memoryGovernanceAuditService.recordFailure(command, e);
            throw e;
        }
    }

    /**
     * 查询最近的长期记忆治理审计记录。
     *
     * <p>GET /api/v1/cs/memory/governance/audits?tenantId=1
     * &operatorId=100&operatorRole=COMPLIANCE&reason=audit-review&requestId=REQ-009&limit=50</p>
     *
     * <p>这个接口读取的是“谁操作过治理 API”的流水，所以权限比普通 LIST 更严格：
     * 只允许 ADMIN/COMPLIANCE。该查询本身也会写一条 LIST_AUDIT 审计。</p>
     */
    @GetMapping("/governance/audits")
    public List<Map<String, Object>> listGovernanceAudits(@RequestParam("tenantId") Long tenantId,
                                                          @RequestParam(value = "targetOperatorId", required = false) Long targetOperatorId,
                                                          @RequestParam(value = "actionType", required = false) String actionType,
                                                          @RequestParam(value = "limit", defaultValue = "50") int limit,
                                                          @RequestParam(value = "operatorId", required = false) Long operatorId,
                                                          @RequestParam(value = "operatorRole", required = false) String operatorRole,
                                                          @RequestParam(value = "reason", required = false) String reason,
                                                          @RequestParam(value = "requestId", required = false) String requestId) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("targetOperatorId", targetOperatorId);
        payload.put("actionType", actionType);
        payload.put("limit", limit);
        MemoryGovernanceAuditService.GovernanceAuditCommand command = memoryGovernanceAuditService.command(
                tenantId,
                MemoryGovernanceAuditService.ACTION_LIST_AUDIT,
                MemoryGovernanceAuditService.TARGET_AUDIT_LOG,
                null,
                operatorId,
                operatorRole,
                reason,
                requestId,
                payload);
        memoryGovernanceAuditService.requireAuditReadAccess(command);
        try {
            List<Map<String, Object>> result = memoryGovernanceAuditService.listRecentAudits(tenantId, targetOperatorId, actionType, limit);
            memoryGovernanceAuditService.recordSuccess(command, result.size());
            return result;
        } catch (RuntimeException e) {
            memoryGovernanceAuditService.recordFailure(command, e);
            throw e;
        }
    }

    /**
     * 查询长期记忆 embedding Outbox 任务。
     *
     * <p>GET /api/v1/cs/memory/embedding-outbox?tenantId=1&status=PENDING&limit=50
     * &operatorId=100&operatorRole=COMPLIANCE&reason=embedding-backlog-check&requestId=REQ-010</p>
     *
     * <p>这是 Stage H 的可观测入口。它让治理面板能看到哪些长期记忆还没生成向量、
     * 哪些任务正在等待重试、哪些已经最终失败。</p>
     */
    @GetMapping("/embedding-outbox")
    public List<Map<String, Object>> listEmbeddingOutbox(@RequestParam("tenantId") Long tenantId,
                                                         @RequestParam(value = "status", required = false) String status,
                                                         @RequestParam(value = "limit", defaultValue = "50") int limit,
                                                         @RequestParam(value = "operatorId", required = false) Long operatorId,
                                                         @RequestParam(value = "operatorRole", required = false) String operatorRole,
                                                         @RequestParam(value = "reason", required = false) String reason,
                                                         @RequestParam(value = "requestId", required = false) String requestId) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("status", status);
        payload.put("limit", limit);
        MemoryGovernanceAuditService.GovernanceAuditCommand command = memoryGovernanceAuditService.command(
                tenantId,
                MemoryGovernanceAuditService.ACTION_LIST_EMBEDDING_OUTBOX,
                MemoryGovernanceAuditService.TARGET_EMBEDDING_OUTBOX,
                null,
                operatorId,
                operatorRole,
                reason,
                requestId,
                payload);
        memoryGovernanceAuditService.requireReadAccess(command);
        try {
            List<Map<String, Object>> result = memoryEmbeddingOutboxService.listOutbox(tenantId, status, limit);
            memoryGovernanceAuditService.recordSuccess(command, result.size());
            return result;
        } catch (RuntimeException e) {
            memoryGovernanceAuditService.recordFailure(command, e);
            throw e;
        }
    }

    /**
     * 手动触发 Polling Publisher 投递（阶段 K：语义变更）。
     *
     * <p>POST /api/v1/cs/memory/embedding-outbox/run?tenantId=1
     * &operatorId=100&operatorRole=COMPLIANCE&reason=manual-publish&requestId=REQ-011</p>
     *
     * <p><b>阶段 K 变更</b>：原阶段 H 这个接口调 {@code processDue} 直接消费生成向量；
     * 阶段 K 起消费由 @KafkaListener 接管，这个接口改成"立即触发一次 Polling Publisher 投递"。
     * 适用场景：</p>
     * <ul>
     *   <li>@Scheduled 周期未到但想立即投递（如刚部署完想立刻把 backlog 清掉）。</li>
     *   <li>外部调度（K8s CronJob）想精确控制投递时机，不依赖应用内 @Scheduled。</li>
     * </ul>
     *
     * <p>limit 参数已不再生效（Polling Publisher 的批量大小由 customer.memory.kafka.publisher.batch-size 控制），
     * 但为兼容旧调用保留参数签名，标 @Deprecated 提示。</p>
     */
    @PostMapping("/embedding-outbox/run")
    public Map<String, Object> runEmbeddingOutbox(@RequestParam("tenantId") Long tenantId,
                                                  @RequestParam(value = "limit", defaultValue = "20") @Deprecated int limit,
                                                  @RequestParam(value = "operatorId", required = false) Long operatorId,
                                                  @RequestParam(value = "operatorRole", required = false) String operatorRole,
                                                  @RequestParam(value = "reason", required = false) String reason,
                                                  @RequestParam(value = "requestId", required = false) String requestId) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("limit", limit);
        MemoryGovernanceAuditService.GovernanceAuditCommand command = memoryGovernanceAuditService.command(
                tenantId,
                MemoryGovernanceAuditService.ACTION_PUBLISH_EMBEDDING_OUTBOX,
                MemoryGovernanceAuditService.TARGET_EMBEDDING_OUTBOX,
                null,
                operatorId,
                operatorRole,
                reason,
                requestId,
                payload);
        memoryGovernanceAuditService.requireMutationAccess(command);
        try {
            MemoryEmbeddingOutboxPublishService.PublishResult result =
                    memoryEmbeddingOutboxPublishService.publishPending(tenantId);
            Long auditId = memoryGovernanceAuditService.recordSuccess(command, result.published());
            return result.toMap(auditId);
        } catch (RuntimeException e) {
            memoryGovernanceAuditService.recordFailure(command, e);
            throw e;
        }
    }

    /**
     * 重投 DLT 失败消息（阶段 K 新增：治理补偿入口）。
     *
     * <p>POST /api/v1/cs/memory/embedding-outbox/dlt/replay?tenantId=1&outboxId=99
     * &operatorId=100&operatorRole=COMPLIANCE&reason=embedding-service-recovered&requestId=REQ-012</p>
     *
     * <p>把指定 outboxId 的 FAILED 任务重置为 PENDING + 清空 kafka_published_at，
     * Polling Publisher 下个周期会重新投递到主 topic，@KafkaListener 重新消费。</p>
     *
     * <p><b>注意</b>：调用前应确认失败原因已修复（如 embedding 服务已恢复），
     * 否则会再次进 DLT。本接口只重置 DB 状态，不直接消费 Kafka DLT topic
     * （DLT topic 里的消息作为只读审计副本保留，可 kafka-ui 查询）。</p>
     *
     * @return {@code {replayed: true/false, auditId: X}}
     */
    @PostMapping("/embedding-outbox/dlt/replay")
    public Map<String, Object> replayDlt(@RequestParam("tenantId") Long tenantId,
                                          @RequestParam("outboxId") Long outboxId,
                                          @RequestParam(value = "operatorId", required = false) Long operatorId,
                                          @RequestParam(value = "operatorRole", required = false) String operatorRole,
                                          @RequestParam(value = "reason", required = false) String reason,
                                          @RequestParam(value = "requestId", required = false) String requestId) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("outboxId", outboxId);
        MemoryGovernanceAuditService.GovernanceAuditCommand command = memoryGovernanceAuditService.command(
                tenantId,
                MemoryGovernanceAuditService.ACTION_REPLAY_EMBEDDING_DLT,
                MemoryGovernanceAuditService.TARGET_KAFKA_DLT,
                null,
                operatorId,
                operatorRole,
                reason,
                requestId,
                payload);
        memoryGovernanceAuditService.requireMutationAccess(command);
        try {
            boolean replayed = memoryEmbeddingOutboxService.resetForReplay(outboxId);
            Long auditId = memoryGovernanceAuditService.recordSuccess(command, replayed ? 1 : 0);
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("replayed", replayed);
            result.put("auditId", auditId);
            return result;
        } catch (RuntimeException e) {
            memoryGovernanceAuditService.recordFailure(command, e);
            throw e;
        }
    }

    /**
     * 组装带 auditId 的治理响应。
     *
     * <p>Map.of 不允许 value 为 null，而审计写入失败时 auditId 会是 null；
     * 因此这里用 LinkedHashMap，既允许 null，也保持 JSON 字段顺序稳定。</p>
     */
    private Map<String, Object> responseWithAudit(String countField, int count, Long auditId) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put(countField, count);
        result.put("auditId", auditId);
        return result;
    }
}
