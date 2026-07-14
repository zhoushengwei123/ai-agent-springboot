package com.example.aiagent.customer.memory.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.example.aiagent.customer.memory.entity.CsMemoryGovernanceAuditEntity;
import com.example.aiagent.customer.memory.mapper.CsMemoryGovernanceAuditMapper;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 长期记忆治理审计服务（阶段 F）。
 *
 * <p><b>职责</b>：把“治理 API 的权限占位校验”和“治理动作审计落库”集中放在一个服务里，
 * Controller 只负责组装请求上下文和调用业务服务，避免每个接口散落一份 operatorRole 判断、
 * reason 校验和审计插入代码。</p>
 *
 * <p><b>为什么叫权限占位</b>：当前学习项目还没有完整登录态 / Spring Security / RBAC。
 * 因此本阶段先用请求参数里的 {@code operatorId/operatorRole} 做最小角色白名单：
 * READ 类动作允许 ADMIN/SUPERVISOR/COMPLIANCE，写/删/恢复类动作允许 ADMIN/COMPLIANCE。
 * 这不是最终安全边界，但它把企业级接口契约提前固定下来，后续接真实认证时只需要把参数来源
 * 从 request param 换成登录态。</p>
 *
 * <p><b>审计策略</b>：成功写 SUCCESS，业务异常写 FAILED，权限/参数不满足写 DENIED。
 * DENIED 也要落库，因为合规上“谁尝试越权访问客户记忆”同样是重要事实。</p>
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class MemoryGovernanceAuditService {

    public static final String ACTION_LIST = "LIST";
    public static final String ACTION_LIST_RECALL_LOG = "LIST_RECALL_LOG";
    public static final String ACTION_LIST_AUDIT = "LIST_AUDIT";
    public static final String ACTION_ARCHIVE_OLD = "ARCHIVE_OLD";
    public static final String ACTION_DELETE_CUSTOMER = "DELETE_CUSTOMER";
    public static final String ACTION_PURGE_HIGH_PII = "PURGE_HIGH_PII";
    public static final String ACTION_RUN_GOVERNANCE = "RUN_GOVERNANCE";
    public static final String ACTION_RESTORE = "RESTORE";
    public static final String ACTION_LIST_EMBEDDING_OUTBOX = "LIST_EMBEDDING_OUTBOX";
    public static final String ACTION_RUN_EMBEDDING_OUTBOX = "RUN_EMBEDDING_OUTBOX";
    // 阶段 K 新增：Kafka 投递链路的治理动作。
    /** 手动触发 Polling Publisher 投递（@Scheduled 自动触发不写审计，避免审计洪流；手动触发才记）。 */
    public static final String ACTION_PUBLISH_EMBEDDING_OUTBOX = "PUBLISH_EMBEDDING_OUTBOX";
    /** 重投 DLT 失败消息（治理补偿入口）。 */
    public static final String ACTION_REPLAY_EMBEDDING_DLT = "REPLAY_EMBEDDING_DLT";

    public static final String TARGET_CUSTOMER = "CUSTOMER";
    public static final String TARGET_CONVERSATION = "CONVERSATION";
    public static final String TARGET_TENANT = "TENANT";
    public static final String TARGET_AUDIT_LOG = "AUDIT_LOG";
    public static final String TARGET_EMBEDDING_OUTBOX = "EMBEDDING_OUTBOX";
    /** 阶段 K 新增：Kafka 死信队列目标类型。 */
    public static final String TARGET_KAFKA_DLT = "KAFKA_DLT";

    private static final String STATUS_SUCCESS = "SUCCESS";
    private static final String STATUS_FAILED = "FAILED";
    private static final String STATUS_DENIED = "DENIED";

    /** 只读治理动作：主管可看，但不能执行物理删除/恢复等写操作。 */
    private static final Set<String> READ_ROLES = Set.of("ADMIN", "SUPERVISOR", "COMPLIANCE");
    /** 写/删/恢复动作：只给管理员和合规角色，避免一线主管误触发破坏性治理。 */
    private static final Set<String> MUTATION_ROLES = Set.of("ADMIN", "COMPLIANCE");
    /** 审计日志本身更敏感：只允许管理员/合规查看，不给普通主管读取所有人的操作流水。 */
    private static final Set<String> AUDIT_ROLES = Set.of("ADMIN", "COMPLIANCE");

    private static final int MAX_AUDIT_LIST_LIMIT = 500;
    private static final int MAX_ERROR_MESSAGE_LENGTH = 1000;

    private final CsMemoryGovernanceAuditMapper auditMapper;
    private final ObjectMapper objectMapper;

    /**
     * 治理动作审计命令。
     *
     * <p>用 record 的原因：它是一次请求的不可变快照，天然适合在“校验、执行、落审计”
     * 三个步骤之间传递。业务执行过程中不应该偷偷改 operatorRole/reason 等关键审计字段。</p>
     */
    public record GovernanceAuditCommand(Long tenantId,
                                         String actionType,
                                         String targetType,
                                         Long targetCustomerId,
                                         Long operatorId,
                                         String operatorRole,
                                         String reason,
                                         String requestId,
                                         Map<String, Object> requestPayload) {
    }

    /**
     * 创建审计命令，统一做 trim/role 大写/Map 防御性拷贝。
     *
     * @param tenantId         租户 ID
     * @param actionType       治理动作类型
     * @param targetType       治理目标类型
     * @param targetCustomerId 目标客户 ID，租户级动作可为空
     * @param operatorId       操作人 ID，当前阶段来自请求参数
     * @param operatorRole     操作人角色，当前阶段来自请求参数
     * @param reason           操作原因
     * @param requestId        外部请求 ID / 工单 ID / trace 占位
     * @param requestPayload   请求参数快照
     * @return 标准化后的审计命令
     */
    public GovernanceAuditCommand command(Long tenantId,
                                          String actionType,
                                          String targetType,
                                          Long targetCustomerId,
                                          Long operatorId,
                                          String operatorRole,
                                          String reason,
                                          String requestId,
                                          Map<String, Object> requestPayload) {
        Map<String, Object> payload = requestPayload == null ? Map.of() : new LinkedHashMap<>(requestPayload);
        return new GovernanceAuditCommand(
                tenantId,
                normalizeCode(actionType),
                normalizeCode(targetType),
                targetCustomerId,
                operatorId,
                normalizeRole(operatorRole),
                trimToNull(reason),
                trimToNull(requestId),
                payload
        );
    }

    /**
     * 校验只读治理权限。
     *
     * <p>即使是 LIST，也要求 reason。客户长期记忆属于敏感数据，企业审计要能回答
     * “为什么这个人看了客户记忆”。</p>
     *
     * @param command 本次治理动作上下文
     */
    public void requireReadAccess(GovernanceAuditCommand command) {
        requireAllowed(command, READ_ROLES, true, false);
    }

    /**
     * 校验审计日志读取权限。
     *
     * <p>审计日志能看到所有人的操作行为，比单个客户记忆列表更敏感，所以只允许 ADMIN/COMPLIANCE。</p>
     *
     * @param command 本次治理动作上下文
     */
    public void requireAuditReadAccess(GovernanceAuditCommand command) {
        requireAllowed(command, AUDIT_ROLES, true, false);
    }

    /**
     * 校验写类治理权限（归档、清理、恢复、一键治理）。
     *
     * @param command 本次治理动作上下文
     */
    public void requireMutationAccess(GovernanceAuditCommand command) {
        requireAllowed(command, MUTATION_ROLES, true, false);
    }

    /**
     * 校验物理删除权限。
     *
     * <p>DELETE_CUSTOMER 是不可逆物理删除，比软归档更危险，因此除了角色和 reason，还要求
     * {@code confirm=true}。这相当于 API 层的二次确认占位，后续可以升级成 confirmationCode
     * 或审批单号。</p>
     *
     * @param command 本次治理动作上下文
     */
    public void requireConfirmedDeleteAccess(GovernanceAuditCommand command) {
        requireAllowed(command, MUTATION_ROLES, true, true);
    }

    /**
     * 记录成功审计。
     *
     * <p>审计写入失败不应该反向让已经完成的治理动作失败，所以这里捕获异常并打 warn。
     * 真正企业生产可把失败审计写到本地 fallback log / MQ dead-letter，本项目先保持主链路简单。</p>
     *
     * @param command       治理动作上下文
     * @param affectedCount 影响条数
     * @return 审计记录 ID；若审计写入失败则返回 null
     */
    public Long recordSuccess(GovernanceAuditCommand command, int affectedCount) {
        return record(command, STATUS_SUCCESS, affectedCount, null);
    }

    /**
     * 记录业务执行失败审计。
     *
     * @param command 治理动作上下文
     * @param error   业务异常
     * @return 审计记录 ID；若审计写入失败则返回 null
     */
    public Long recordFailure(GovernanceAuditCommand command, Throwable error) {
        String message = error == null ? "unknown error" : error.getMessage();
        return record(command, STATUS_FAILED, 0, message);
    }

    /**
     * 查询最近治理审计记录，供治理后台 / Apifox 验收使用。
     *
     * <p>这里只做轻量列表，不做复杂报表。limit 被钳制到 [1,500]，避免一次把审计表扫爆。</p>
     *
     * @param tenantId   租户 ID
     * @param operatorId 可选操作人过滤
     * @param actionType 可选动作类型过滤
     * @param limit      返回上限
     * @return 审计记录 Map 列表
     */
    public List<Map<String, Object>> listRecentAudits(Long tenantId, Long operatorId, String actionType, int limit) {
        LambdaQueryWrapper<CsMemoryGovernanceAuditEntity> wrapper = new LambdaQueryWrapper<CsMemoryGovernanceAuditEntity>()
                .eq(CsMemoryGovernanceAuditEntity::getTenantId, tenantId)
                .orderByDesc(CsMemoryGovernanceAuditEntity::getCreatedAt)
                .orderByDesc(CsMemoryGovernanceAuditEntity::getId)
                .last("LIMIT " + Math.max(1, Math.min(limit, MAX_AUDIT_LIST_LIMIT)));
        if (operatorId != null) {
            wrapper.eq(CsMemoryGovernanceAuditEntity::getOperatorId, operatorId);
        }
        if (StringUtils.hasText(actionType)) {
            wrapper.eq(CsMemoryGovernanceAuditEntity::getActionType, normalizeCode(actionType));
        }
        return auditMapper.selectList(wrapper).stream()
                .map(this::toMap)
                .toList();
    }

    /**
     * 统一权限校验入口。
     *
     * <p>校验顺序有意保持为：operatorId -> role -> reason -> confirm。
     * 这样错误信息更接近真实 API 使用体验：先告诉调用方缺身份，再告诉角色不足，
     * 最后才检查业务确认参数。</p>
     */
    private void requireAllowed(GovernanceAuditCommand command,
                                Set<String> allowedRoles,
                                boolean requireReason,
                                boolean requireConfirm) {
        if (command.operatorId() == null) {
            deny(command, HttpStatus.BAD_REQUEST, "operatorId is required for memory governance audit");
        }
        if (!StringUtils.hasText(command.operatorRole())) {
            deny(command, HttpStatus.BAD_REQUEST, "operatorRole is required for memory governance audit");
        }
        if (!allowedRoles.contains(command.operatorRole())) {
            deny(command, HttpStatus.FORBIDDEN,
                    "operatorRole " + command.operatorRole() + " is not allowed for action " + command.actionType());
        }
        if (requireReason && !StringUtils.hasText(command.reason())) {
            deny(command, HttpStatus.BAD_REQUEST, "reason is required for memory governance audit");
        }
        if (requireConfirm && !Boolean.TRUE.equals(command.requestPayload().get("confirm"))) {
            deny(command, HttpStatus.BAD_REQUEST, "confirm=true is required for irreversible memory deletion");
        }
    }

    /**
     * 记录 DENIED 后抛出 HTTP 异常。
     *
     * <p>这里先写审计再抛异常，保证“越权尝试”不会因为 Controller 提前返回 4xx 而丢失。</p>
     */
    private void deny(GovernanceAuditCommand command, HttpStatus status, String message) {
        record(command, STATUS_DENIED, 0, message);
        throw new ResponseStatusException(status, message);
    }

    /**
     * 追加一条治理审计流水。
     */
    private Long record(GovernanceAuditCommand command, String status, int affectedCount, String errorMessage) {
        try {
            CsMemoryGovernanceAuditEntity audit = new CsMemoryGovernanceAuditEntity();
            audit.setTenantId(command.tenantId());
            audit.setActionType(command.actionType());
            audit.setActionStatus(status);
            audit.setTargetType(command.targetType());
            audit.setTargetCustomerId(command.targetCustomerId());
            audit.setOperatorId(command.operatorId());
            audit.setOperatorRole(command.operatorRole());
            audit.setReason(command.reason());
            audit.setRequestId(command.requestId());
            audit.setRequestJson(toJson(command.requestPayload()));
            audit.setAffectedCount(Math.max(0, affectedCount));
            audit.setErrorMessage(truncate(errorMessage, MAX_ERROR_MESSAGE_LENGTH));
            audit.setCreatedAt(LocalDateTime.now());
            audit.setTraceId(command.requestId());
            auditMapper.insert(audit);
            return audit.getId();
        } catch (RuntimeException e) {
            log.warn("长期记忆治理审计写入失败：actionType={}, status={}, error={}",
                    command.actionType(), status, e.getMessage());
            return null;
        }
    }

    /**
     * 把请求快照安全序列化成 JSONB 字符串。
     */
    private String toJson(Map<String, Object> payload) {
        try {
            return objectMapper.writeValueAsString(payload == null ? Map.of() : payload);
        } catch (JsonProcessingException e) {
            log.warn("长期记忆治理请求快照 JSON 序列化失败：{}", e.getMessage());
            return "{\"jsonSerializeFailed\":true}";
        }
    }

    /**
     * 把审计实体转成 Controller 可直接返回的 Map。
     */
    private Map<String, Object> toMap(CsMemoryGovernanceAuditEntity audit) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("id", audit.getId());
        item.put("tenantId", audit.getTenantId());
        item.put("actionType", audit.getActionType());
        item.put("actionStatus", audit.getActionStatus());
        item.put("targetType", audit.getTargetType());
        item.put("targetCustomerId", audit.getTargetCustomerId());
        item.put("operatorId", audit.getOperatorId());
        item.put("operatorRole", audit.getOperatorRole());
        item.put("reason", audit.getReason());
        item.put("requestId", audit.getRequestId());
        item.put("requestJson", audit.getRequestJson());
        item.put("affectedCount", audit.getAffectedCount());
        item.put("errorMessage", audit.getErrorMessage());
        item.put("createdAt", audit.getCreatedAt());
        item.put("traceId", audit.getTraceId());
        return item;
    }

    private String normalizeRole(String value) {
        return normalizeCode(value);
    }

    private String normalizeCode(String value) {
        String trimmed = trimToNull(value);
        return trimmed == null ? null : trimmed.toUpperCase(Locale.ROOT);
    }

    private String trimToNull(String value) {
        if (!StringUtils.hasText(value)) {
            return null;
        }
        return value.trim();
    }

    private String truncate(String value, int maxLength) {
        if (value == null || value.length() <= maxLength) {
            return value;
        }
        return value.substring(0, maxLength);
    }
}
