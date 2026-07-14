package com.example.aiagent.customer.approval.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.example.aiagent.customer.approval.dto.CreateActionCommand;
import com.example.aiagent.customer.approval.dto.CreateActionResult;
import com.example.aiagent.customer.approval.dto.ExecuteActionResult;
import com.example.aiagent.customer.approval.dto.PendingActionDetailResponse;
import com.example.aiagent.customer.approval.dto.PendingActionResponse;
import com.example.aiagent.customer.approval.dto.PendingActionSummary;
import com.example.aiagent.customer.approval.entity.CsActionAuditEntity;
import com.example.aiagent.customer.approval.entity.CsBusinessActionEntity;
import com.example.aiagent.customer.approval.entity.CsPendingActionEntity;
import com.example.aiagent.customer.approval.mapper.CsActionAuditMapper;
import com.example.aiagent.customer.approval.mapper.CsBusinessActionMapper;
import com.example.aiagent.customer.approval.mapper.CsPendingActionMapper;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * 阶段 5.6 Human Approval / pending_action 安全动作链路的核心编排器。
 *
 * <p>这个类负责把「AI 想执行的有副作用动作」转成「可审计、可确认、可恢复」的 pending_action 单据，
 * 并在用户确认或主管审批通过后，恢复执行真正的业务 Service。</p>
 *
 * <p>它不负责：
 * <ul>
 *   <li>模型对话编排 —— 那是 {@code CustomerAgentActionChatService} 的职责。</li>
 *   <li>真正的业务规则（资格判断、金额上限、券有效期）—— 那归 {@link RetailAfterSalesService} 等业务 Service。</li>
 *   <li>HTTP 协议解析 —— 那归 {@code PendingActionController}。</li>
 * </ul>
 * 它的定位是「动作生命周期的状态机 + 业务 Service 的调度器 + 审计流水写入器」。</p>
 *
 * <p>核心安全原则：
 * <ol>
 *   <li>模型只「请求」，后端才「执行」。{@code createPendingAction} 只落 business_action + pending_action + audit，绝不调用业务 Service。</li>
 *   <li>高风险动作（金额超阈值或被标记 HIGH/CRITICAL）必须主管审批，用户单次确认无效。</li>
 *   <li>confirmToken 是单次令牌，确认时必须匹配，防止「拿到 id 就能确认」的越权。</li>
 *   <li>所有状态变迁追加一条审计，绝不 UPDATE 已有审计记录。</li>
 * </ol>
 * </p>
 *
 * <p>协作对象：
 * {@link CsBusinessActionMapper}/{@link CsPendingActionMapper}/{@link CsActionAuditMapper} 负责读写三张表；
 * {@link RetailAfterSalesService} 是执行阶段的被调度方；
 * {@link ObjectMapper} 负责把 requestPayload JSONB 反序列化回业务 Service 的入参。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class BusinessActionService {

    /** 业务动作编号前缀。 */
    private static final String ACTION_NO_PREFIX = "ACT";
    /** 业务动作状态：草稿（瞬时态，createPendingAction 直接跳到 PENDING_APPROVAL，几乎不会留在此状态）。 */
    private static final String STATUS_DRAFT = "DRAFT";
    /** 业务动作状态：待审批。 */
    private static final String STATUS_PENDING_APPROVAL = "PENDING_APPROVAL";
    /** 业务动作状态：已批准，待执行。 */
    private static final String STATUS_APPROVED = "APPROVED";
    /** 业务动作状态：执行中。 */
    private static final String STATUS_EXECUTING = "EXECUTING";
    /** 业务动作状态：执行成功（终态）。 */
    private static final String STATUS_SUCCEEDED = "SUCCEEDED";
    /** 业务动作状态：执行失败（可重试回到 PENDING_APPROVAL）。 */
    private static final String STATUS_FAILED = "FAILED";
    /** 业务动作状态：已拒绝（终态）。 */
    private static final String STATUS_REJECTED = "REJECTED";
    /** 业务动作状态：已取消（终态）。 */
    private static final String STATUS_CANCELLED = "CANCELLED";
    /** 业务动作状态：已过期（终态）。 */
    private static final String STATUS_EXPIRED = "EXPIRED";

    /** 审批状态：待审批。 */
    private static final String APPROVAL_PENDING = "PENDING";
    /** 审批状态：已通过。 */
    private static final String APPROVAL_APPROVED = "APPROVED";
    /** 审批状态：已拒绝。 */
    private static final String APPROVAL_REJECTED = "REJECTED";
    /** 审批状态：已过期。 */
    private static final String APPROVAL_EXPIRED = "EXPIRED";
    /** 审批状态：已取消。 */
    private static final String APPROVAL_CANCELLED = "CANCELLED";

    /** 风险等级：无。 */
    private static final String RISK_NONE = "NONE";
    /** 风险等级：低。 */
    private static final String RISK_LOW = "LOW";
    /** 风险等级：中。 */
    private static final String RISK_MEDIUM = "MEDIUM";
    /** 风险等级：高（必须人工审批）。 */
    private static final String RISK_HIGH = "HIGH";
    /** 风险等级：紧急（必须人工审批）。 */
    private static final String RISK_CRITICAL = "CRITICAL";

    /** 审计类型：创建动作。 */
    private static final String AUDIT_CREATED = "CREATED";
    /** 审计类型：发起审批请求。 */
    private static final String AUDIT_APPROVAL_REQUESTED = "APPROVAL_REQUESTED";
    /** 审计类型：审批通过。 */
    private static final String AUDIT_APPROVED = "APPROVED";
    /** 审计类型：审批拒绝。 */
    private static final String AUDIT_REJECTED = "REJECTED";
    /** 审计类型：取消。 */
    private static final String AUDIT_CANCELLED = "CANCELLED";
    /** 审计类型：过期。 */
    private static final String AUDIT_EXPIRED = "EXPIRED";
    /** 审计类型：执行完成。 */
    private static final String AUDIT_EXECUTED = "EXECUTED";
    /** 审计类型：执行失败。 */
    private static final String AUDIT_FAILED = "FAILED";

    /** 操作人类型：AI。 */
    private static final String OPERATOR_AI = "AI";
    /** 操作人类型：人工客服/用户。 */
    private static final String OPERATOR_AGENT = "AGENT";
    /** 操作人类型：主管。 */
    private static final String OPERATOR_SUPERVISOR = "SUPERVISOR";
    /** 操作人类型：系统（超时扫描等）。 */
    private static final String OPERATOR_SYSTEM = "SYSTEM";

    /** 动作类型：创建售后单（含退款）。 */
    public static final String ACTION_CREATE_AFTER_SALES = "CREATE_AFTER_SALES";
    /** 动作类型：发放优惠券补偿。 */
    public static final String ACTION_ISSUE_COUPON = "ISSUE_COUPON";
    /** 动作类型：创建发票补开申请。 */
    public static final String ACTION_CREATE_INVOICE = "CREATE_INVOICE";

    /**
     * 金额风险阈值（元）。
     * 申请金额 ≥ 该值的动作自动升级为 HIGH 风险，必须主管审批。
     * 该阈值是阶段 5.6 的演示配置；真实系统应按品类、租户、客户等级做配置化。
     */
    private static final BigDecimal HIGH_RISK_AMOUNT_THRESHOLD = new BigDecimal("500.00");

    /** 默认审批有效期（小时）。超过该时间未确认/审批的 PENDING 单会被扫描器置为 EXPIRED。 */
    private static final int DEFAULT_APPROVAL_TTL_HOURS = 24;

    private static final DateTimeFormatter BUSINESS_NO_TIME_FORMATTER = DateTimeFormatter.ofPattern("yyyyMMddHHmmssSSS");

    private final CsBusinessActionMapper businessActionMapper;
    private final CsPendingActionMapper pendingActionMapper;
    private final CsActionAuditMapper actionAuditMapper;
    private final ObjectMapper objectMapper;
    /**
     * 业务动作执行器，独立事务执行业务 Service。
     *
     * <p>注意：因为 {@link BusinessActionExecutor#execute} 和 {@link BusinessActionExecutor#recordFailure}
     * 都是 {@code REQUIRES_NEW}，自注入或他注入都不影响 Spring 的事务代理生效（只要通过 Bean 引用调用即可）。
     * 这里通过构造注入是 Lombok {@code @RequiredArgsConstructor} 的标准做法。</p>
     */
    private final BusinessActionExecutor businessActionExecutor;

    // ============================================================
    // 1. 创建待审批动作（模型 propose 阶段）
    // ============================================================

    /**
     * 创建一个待审批业务动作。
     *
     * <p>调用时机：{@code CustomerAgentActionTools} 的 {@code @Tool} 方法在确认模型入参后调用。
     * 这是阶段 5.6 的「安全闸门入口」：模型只能通过这个方法表达「我想执行动作」，
     * 而不能直接调用 {@link RetailAfterSalesService} 等业务 Service。</p>
     *
     * <p>关键副作用：
     * <ul>
     *   <li>写入一条 {@code cs_business_action}（DRAFT → PENDING_APPROVAL）。</li>
     *   <li>写入一条 {@code cs_pending_action}（PENDING，带 confirmToken 和 expiresAt）。</li>
     *   <li>追加两条 {@code cs_action_audit}（CREATED + APPROVAL_REQUESTED）。</li>
     * </ul>
     * 全部在同一事务内，任一步失败整体回滚。</p>
     *
     * @param command 工具层组装的命令，包含租户/客户/会话上下文、动作类型、请求快照、审批原因。
     * @return 给工具层返回的创建结果，含 pendingActionId、confirmToken、风险等级等。
     */
    @Transactional
    public CreateActionResult createPendingAction(CreateActionCommand command) {
        LocalDateTime now = LocalDateTime.now();

        // 第 1 步：根据动作类型和请求快照计算风险等级和是否需要人工审批。
        // 风险规则集中在 Service 而不是工具层，是为了让规则可被单独审计和调整。
        RiskAssessment risk = assessRisk(command.actionType(), command.requestPayload());

        // 第 2 步：构造业务动作主表实体。
        // actionStatus 直接置为 PENDING_APPROVAL，DRAFT 只是状态机里的瞬时态占位，不实际落库。
        CsBusinessActionEntity action = new CsBusinessActionEntity();
        action.setTenantId(command.tenantId());
        action.setActionNo(buildActionNo(command.tenantId(), now));
        action.setConversationId(command.conversationId());
        action.setActionType(command.actionType());
        action.setActionStatus(STATUS_PENDING_APPROVAL);
        action.setRiskLevel(risk.riskLevel());
        action.setRequiresApproval(risk.requiresHumanApproval());
        // 阶段 5.7：从 payload 读取 _agentRunId（由 CustomerAgentActionTools 写入），
        // 设置到 cs_business_action.agent_run_id。
        // 这样审批通过后 BusinessActionExecutor 能通过 agent_run_id 反查到要恢复的 AgentGraph。
        // 非 AgentGraph 场景（5.6 /chat-with-actions）下 payload 没有 _agentRunId，这里为 null，不影响 5.6。
        Long agentRunId = readLong(command.requestPayload(), "_agentRunId");
        if (agentRunId != null) {
            action.setAgentRunId(agentRunId);
        }
        action.setRequestPayload(toJson(command.requestPayload()));
        action.setCreatedAt(now);
        action.setUpdatedAt(now);
        businessActionMapper.insert(action);

        // 第 3 步：构造待审批单。
        // confirmToken 用 UUID，单次有效；expiresAt 让超时扫描器能独立运行。
        CsPendingActionEntity pending = new CsPendingActionEntity();
        pending.setTenantId(command.tenantId());
        pending.setBusinessActionId(action.getId());
        pending.setApprovalStatus(APPROVAL_PENDING);
        pending.setApprovalReason(command.approvalReason());
        pending.setRequestedBy(command.customerId());
        pending.setExpiresAt(now.plusHours(DEFAULT_APPROVAL_TTL_HOURS));
        pending.setCreatedAt(now);
        pending.setUpdatedAt(now);
        pendingActionMapper.insert(pending);

        // 第 4 步：把 confirmToken 写入 business_action 的 request_payload。
        // 这样确认接口不需要单独存 token 表，靠「token 在动作快照里 + 确认时比对」即可。
        // 注意：必须在 pending insert 之后，因为 token 是这里现场生成的。
        String confirmToken = UUID.randomUUID().toString().replace("-", "");
        Map<String, Object> enrichedPayload = new LinkedHashMap<>(command.requestPayload());
        enrichedPayload.put("_confirmToken", confirmToken);
        enrichedPayload.put("_pendingActionId", pending.getId());
        action.setRequestPayload(toJson(enrichedPayload));
        action.setUpdatedBy(command.customerId());
        action.setUpdatedAt(LocalDateTime.now());
        businessActionMapper.updateById(action);

        // 第 5 步：追加审计流水（CREATED + APPROVAL_REQUESTED）。
        // 分两条写是因为审批发起和动作创建是两个语义事件，便于后续按事件类型筛选审计。
        recordAudit(action.getId(), command.tenantId(), AUDIT_CREATED, OPERATOR_AI, command.customerId(),
                "AI 发起 " + command.actionType() + " 动作",
                Map.of("actionNo", action.getActionNo(), "riskLevel", risk.riskLevel()));
        recordAudit(action.getId(), command.tenantId(), AUDIT_APPROVAL_REQUESTED, OPERATOR_AI, command.customerId(),
                command.approvalReason(),
                Map.of(
                        "pendingActionId", pending.getId(),
                        "requiresHumanApproval", risk.requiresHumanApproval(),
                        "expiresAt", pending.getExpiresAt().toString()
                ));

        // 第 6 步：返回给工具层的结果。
        // nextStep 文案让模型在最终回复里有明确的「下一步」可参考。
        String nextStep = risk.requiresHumanApproval()
                ? "请告知用户：该动作已提交人工审批，审批通过后会执行，请耐心等待。"
                : "请告知用户动作编号和确认方式，用户确认后会自动执行。";

        return new CreateActionResult(
                pending.getId(),
                action.getId(),
                action.getActionNo(),
                action.getActionType(),
                action.getRiskLevel(),
                risk.requiresHumanApproval(),
                !risk.requiresHumanApproval(),
                confirmToken,
                pending.getExpiresAt().toString(),
                nextStep
        );
    }

    // ============================================================
    // 2. 用户自助确认（仅低风险）
    // ============================================================

    /**
     * 用户自助确认一个待审批动作。
     *
     * <p>调用时机：用户在前端点击「确认」按钮，前端调 {@code POST /pending-actions/{id}/confirm}。
     * 这个方法只能放行低风险动作；高风险动作必须走 {@link #approveBySupervisor}。</p>
     *
     * <p>事务边界（阶段 5.6 修订）：
     * 本方法本身<b>不加 {@code @Transactional}</b>，只做读校验。
     * 校验通过后委托给 {@link BusinessActionExecutor#approveAndExecute}（REQUIRES_NEW），
     * 让「审批推进 + 业务执行」在同一个独立事务里原子完成，避免审批事务和执行事务在同一行上互相锁等待。</p>
     *
     * @param pendingActionId 待审批单 ID（路径变量）。
     * @param tenantId 租户边界。
     * @param confirmToken 单次确认令牌，必须匹配创建时下发的 token。
     * @param operatorId 确认人 ID，通常是客户 ID。
     * @return 执行结果（含业务 Service 返回值）。
     */
    public ExecuteActionResult confirmByUser(Long pendingActionId, Long tenantId, String confirmToken, Long operatorId) {
        // 第 1 步：加载并校验审批单。
        // 必须按租户隔离查询，防止跨租户确认。
        CsPendingActionEntity pending = requirePendingForTenant(pendingActionId, tenantId);

        // 第 2 步：状态必须是 PENDING。
        // 已经 APPROVED/REJECTED/EXPIRED 的单不能再次确认。
        requireApprovalStatus(pending, APPROVAL_PENDING, "当前审批单状态不是 PENDING，无法确认");

        // 第 3 步：未过期检查。
        // 这一步在扫描器之外再加一道防线，避免「扫描器还没跑到、用户已经确认了过期单」。
        if (pending.getExpiresAt() != null && pending.getExpiresAt().isBefore(LocalDateTime.now())) {
            // 过期需要写库（推进状态 + 审计），用独立事务的 executor 之外的小事务完成。
            // 这里直接走 markExpired 路径，避免污染 confirm 的事务边界。
            markExpiredAndThrow(pending, tenantId, "确认时发现审批单已过期");
        }

        CsBusinessActionEntity action = businessActionMapper.selectById(pending.getBusinessActionId());

        // 第 4 步：高风险动作拒绝用户自助确认。
        // 这是阶段 5.6 的安全底线：高风险必须主管审批，用户自己点确认无效。
        if (Boolean.TRUE.equals(action.getRequiresApproval())) {
            throw new IllegalStateException("该动作标记为需要人工审批（riskLevel=" + action.getRiskLevel()
                    + "），用户不能自助确认，请联系主管审批");
        }

        // 第 5 步：校验 confirmToken。
        // token 在创建动作时一次性写入 request_payload，这里反查比对。
        // 比对失败说明调用方没有拿到合法 token（可能是越权调用），直接拒绝。
        String storedToken = readConfirmToken(action);
        if (!confirmToken.equals(storedToken)) {
            throw new IllegalArgumentException("confirmToken 不匹配，禁止确认");
        }

        // 第 6 步：委托给执行器在 REQUIRES_NEW 事务里完成「APPROVED → EXECUTING → SUCCEEDED/FAILED」。
        // 关键设计：审批推进和业务执行必须在同一事务，否则执行事务更新 business_action 同一行
        // 会等待审批事务释放行锁，甚至死锁（详见 BusinessActionExecutor 类注释）。
        return businessActionExecutor.approveAndExecute(pendingActionId, operatorId, OPERATOR_AGENT, "用户确认通过");
    }

    // ============================================================
    // 3. 主管审批（高风险必须走这条）
    // ============================================================

    /**
     * 主管审批通过一个待审批动作。
     *
     * <p>调用时机：主管在客服工作台点击「审批通过」，前端调 {@code POST /pending-actions/{id}/approve}。
     * 高风险动作必须走这条；低风险动作走这条也合法（相当于主管主动接管）。</p>
     *
     * <p>注意：本接口不需要 confirmToken，因为审批人身份由 supervisorId + 后续 RBAC 保证。
     * 阶段 5.6 先用 supervisorId 占位，后续接入权限系统时再补校验。</p>
     *
     * @param pendingActionId 待审批单 ID。
     * @param tenantId 租户边界。
     * @param supervisorId 主管 ID。
     * @param comment 审批备注。
     * @return 执行结果（含业务 Service 返回值）。
     */
    public ExecuteActionResult approveBySupervisor(Long pendingActionId, Long tenantId, Long supervisorId, String comment) {
        // 第 1 步：加载并校验审批单。
        CsPendingActionEntity pending = requirePendingForTenant(pendingActionId, tenantId);
        requireApprovalStatus(pending, APPROVAL_PENDING, "当前审批单状态不是 PENDING，无法审批");

        // 第 2 步：审批通过不需要校验 confirmToken（主管身份另算），也不需要校验过期时间是否刚好到。
        // 但仍然拒绝已经过期的单，避免主管审批一个已经被系统判定过期的动作。
        if (pending.getExpiresAt() != null && pending.getExpiresAt().isBefore(LocalDateTime.now())) {
            throw new IllegalStateException("审批单已过期，无法审批");
        }

        // 第 3 步：委托给执行器在 REQUIRES_NEW 事务里完成审批推进 + 业务执行。
        // 主管审批对低风险和高风险都合法（相当于主管主动接管低风险）。
        return businessActionExecutor.approveAndExecute(pendingActionId, supervisorId, OPERATOR_SUPERVISOR, comment);
    }

    // ============================================================
    // 4. 拒绝 / 取消
    // ============================================================

    /**
     * 拒绝一个待审批动作（审批方驳回）。
     *
     * <p>调用时机：主管或客服在审批界面选择「拒绝」。拒绝后动作进入 REJECTED 终态，不再执行。</p>
     *
     * <p>关键副作用：pending_action → REJECTED，business_action → REJECTED，追加 REJECTED 审计。</p>
     *
     * @param pendingActionId 待审批单 ID。
     * @param tenantId 租户边界。
     * @param operatorId 操作人 ID。
     * @param operatorType 操作人类型，AGENT 或 SUPERVISOR。
     * @param reason 拒绝原因。
     * @return 动作最终状态（REJECTED）。
     */
    @Transactional
    public ExecuteActionResult reject(Long pendingActionId, Long tenantId, Long operatorId, String operatorType, String reason) {
        CsPendingActionEntity pending = requirePendingForTenant(pendingActionId, tenantId);
        requireApprovalStatus(pending, APPROVAL_PENDING, "当前审批单状态不是 PENDING，无法拒绝");

        LocalDateTime now = LocalDateTime.now();
        pending.setApprovalStatus(APPROVAL_REJECTED);
        pending.setApprovedBy(operatorId);
        pending.setApprovedAt(now);
        pending.setUpdatedAt(now);
        pendingActionMapper.updateById(pending);

        CsBusinessActionEntity action = businessActionMapper.selectById(pending.getBusinessActionId());
        action.setActionStatus(STATUS_REJECTED);
        action.setUpdatedBy(operatorId);
        action.setUpdatedAt(now);
        businessActionMapper.updateById(action);

        recordAudit(action.getId(), tenantId, AUDIT_REJECTED, operatorType, operatorId,
                "拒绝动作：" + reason, Map.of("reason", reason));

        return new ExecuteActionResult(
                action.getId(), action.getActionNo(), action.getActionType(),
                STATUS_REJECTED, Map.of("rejected", true, "reason", reason), null
        );
    }

    /**
     * 取消一个待审批动作（发起方撤回）。
     *
     * <p>调用时机：发起方（用户或 AI）主动撤回动作。取消和拒绝的差异只在语义：取消是发起方撤回，拒绝是审批方驳回。</p>
     *
     * @param pendingActionId 待审批单 ID。
     * @param tenantId 租户边界。
     * @param operatorId 操作人 ID。
     * @param reason 取消原因，可为空。
     * @return 动作最终状态（CANCELLED）。
     */
    @Transactional
    public ExecuteActionResult cancel(Long pendingActionId, Long tenantId, Long operatorId, String reason) {
        CsPendingActionEntity pending = requirePendingForTenant(pendingActionId, tenantId);
        requireApprovalStatus(pending, APPROVAL_PENDING, "当前审批单状态不是 PENDING，无法取消");

        LocalDateTime now = LocalDateTime.now();
        pending.setApprovalStatus(APPROVAL_CANCELLED);
        pending.setApprovedBy(operatorId);
        pending.setApprovedAt(now);
        pending.setUpdatedAt(now);
        pendingActionMapper.updateById(pending);

        CsBusinessActionEntity action = businessActionMapper.selectById(pending.getBusinessActionId());
        action.setActionStatus(STATUS_CANCELLED);
        action.setUpdatedBy(operatorId);
        action.setUpdatedAt(now);
        businessActionMapper.updateById(action);

        recordAudit(action.getId(), tenantId, AUDIT_CANCELLED, OPERATOR_AGENT, operatorId,
                "取消动作" + (StringUtils.hasText(reason) ? "：" + reason : ""), Map.of("reason", reason));

        return new ExecuteActionResult(
                action.getId(), action.getActionNo(), action.getActionType(),
                STATUS_CANCELLED, Map.of("cancelled", true, "reason", reason), null
        );
    }

    // ============================================================
    // 5. 超时扫描（系统任务，阶段 5.6 暴露接口但不自动调度）
    // ============================================================

    /**
     * 扫描并把已过期的 PENDING 审批单置为 EXPIRED。
     *
     * <p>调用时机：运维通过 {@code POST /api/v1/cs/pending-actions/expire-overdue} 触发，
     * 或后续接入定时任务（@Scheduled）自动调用。阶段 5.6 先做手动触发，验证状态机即可。</p>
     *
     * <p>关键副作用：把所有 expires_at < now 且 approval_status=PENDING 的单批量置为 EXPIRED，
     * 并把对应 business_action 也置为 EXPIRED，追加 EXPIRED 审计。</p>
     *
     * @param tenantId 租户边界。
     * @return 被置为过期的审批单数量。
     */
    @Transactional
    public int expireOverdue(Long tenantId) {
        // 第 1 步：查询当前租户下所有已过期但仍 PENDING 的审批单。
        List<CsPendingActionEntity> overdue = pendingActionMapper.selectList(new LambdaQueryWrapper<CsPendingActionEntity>()
                .eq(CsPendingActionEntity::getTenantId, tenantId)
                .eq(CsPendingActionEntity::getApprovalStatus, APPROVAL_PENDING)
                .lt(CsPendingActionEntity::getExpiresAt, LocalDateTime.now()));

        LocalDateTime now = LocalDateTime.now();
        for (CsPendingActionEntity pending : overdue) {
            pending.setApprovalStatus(APPROVAL_EXPIRED);
            pending.setUpdatedAt(now);
            pendingActionMapper.updateById(pending);

            CsBusinessActionEntity action = businessActionMapper.selectById(pending.getBusinessActionId());
            action.setActionStatus(STATUS_EXPIRED);
            action.setUpdatedAt(now);
            businessActionMapper.updateById(action);

            recordAudit(action.getId(), tenantId, AUDIT_EXPIRED, OPERATOR_SYSTEM, null,
                    "审批单超过 " + DEFAULT_APPROVAL_TTL_HOURS + " 小时未处理，自动过期",
                    Map.of("expiresAt", pending.getExpiresAt().toString()));
        }
        return overdue.size();
    }

    // ============================================================
    // 6. 查询接口
    // ============================================================

    /**
     * 按租户和可选状态列出待审批动作。
     *
     * @param tenantId 租户边界。
     * @param approvalStatus 可选审批状态过滤（PENDING/APPROVED/REJECTED/EXPIRED/CANCELLED），为空则全部。
     * @return 待审批动作列表项（精简视图，不含 payload）。
     */
    public List<PendingActionResponse> listByTenant(Long tenantId, String approvalStatus) {
        LambdaQueryWrapper<CsPendingActionEntity> wrapper = new LambdaQueryWrapper<CsPendingActionEntity>()
                .eq(CsPendingActionEntity::getTenantId, tenantId)
                .orderByDesc(CsPendingActionEntity::getId);
        if (StringUtils.hasText(approvalStatus)) {
            wrapper.eq(CsPendingActionEntity::getApprovalStatus, approvalStatus.toUpperCase(Locale.ROOT));
        }
        List<CsPendingActionEntity> pendings = pendingActionMapper.selectList(wrapper);
        if (pendings.isEmpty()) {
            return List.of();
        }

        // 一次性把对应的 business_action 全查出来，避免 N+1。
        List<Long> actionIds = pendings.stream().map(CsPendingActionEntity::getBusinessActionId).toList();
        Map<Long, CsBusinessActionEntity> actionMap = businessActionMapper
                .selectBatchIds(actionIds)
                .stream()
                .collect(java.util.stream.Collectors.toMap(CsBusinessActionEntity::getId, a -> a));

        List<PendingActionResponse> result = new ArrayList<>(pendings.size());
        for (CsPendingActionEntity pending : pendings) {
            CsBusinessActionEntity action = actionMap.get(pending.getBusinessActionId());
            if (action == null) {
                continue;
            }
            result.add(new PendingActionResponse(
                    pending.getId(),
                    action.getId(),
                    action.getActionNo(),
                    action.getActionType(),
                    action.getActionStatus(),
                    pending.getApprovalStatus(),
                    action.getRiskLevel(),
                    Boolean.TRUE.equals(action.getRequiresApproval()),
                    action.getConversationId(),
                    action.getTicketId(),
                    pending.getApprovalReason(),
                    pending.getExpiresAt() == null ? null : pending.getExpiresAt().toString(),
                    pending.getCreatedAt().toString()
            ));
        }
        return result;
    }

    /**
     * 查询单个待审批动作详情（含请求/响应快照和审计流水）。
     *
     * @param pendingActionId 待审批单 ID。
     * @param tenantId 租户边界。
     * @return 详情响应。
     */
    public PendingActionDetailResponse getDetail(Long pendingActionId, Long tenantId) {
        CsPendingActionEntity pending = requirePendingForTenant(pendingActionId, tenantId);
        CsBusinessActionEntity action = businessActionMapper.selectById(pending.getBusinessActionId());

        List<CsActionAuditEntity> audits = actionAuditMapper.selectList(new LambdaQueryWrapper<CsActionAuditEntity>()
                .eq(CsActionAuditEntity::getTenantId, tenantId)
                .eq(CsActionAuditEntity::getBusinessActionId, action.getId())
                .orderByAsc(CsActionAuditEntity::getCreatedAt)
                .orderByAsc(CsActionAuditEntity::getId));

        List<PendingActionDetailResponse.AuditEntry> auditEntries = audits.stream()
                .map(a -> new PendingActionDetailResponse.AuditEntry(
                        a.getAuditType(),
                        a.getOperatorType(),
                        a.getOperatorId(),
                        a.getAuditSummary(),
                        a.getCreatedAt().toString()
                ))
                .toList();

        // requestPayload 里的 _confirmToken 不能暴露到详情接口，这里过滤掉。
        Map<String, Object> requestPayload = parsePayload(action.getRequestPayload());
        if (requestPayload != null) {
            requestPayload = new LinkedHashMap<>(requestPayload);
            requestPayload.remove("_confirmToken");
        }

        return new PendingActionDetailResponse(
                pending.getId(),
                action.getId(),
                action.getActionNo(),
                action.getActionType(),
                action.getActionStatus(),
                pending.getApprovalStatus(),
                action.getRiskLevel(),
                Boolean.TRUE.equals(action.getRequiresApproval()),
                action.getConversationId(),
                action.getTicketId(),
                parseCustomerIdFromPayload(requestPayload),
                action.getTenantId(),
                pending.getApprovalReason(),
                requestPayload,
                parsePayload(action.getResponsePayload()),
                action.getErrorMessage(),
                pending.getExpiresAt() == null ? null : pending.getExpiresAt().toString(),
                pending.getCreatedAt().toString(),
                auditEntries
        );
    }

    // ============================================================
    // 7. 内部：过期处理（审批推进 + 业务执行已下沉到 BusinessActionExecutor）
    // ============================================================

    /**
     * 把审批单和动作标记为 EXPIRED，写审计，然后抛异常阻止后续确认。
     *
     * <p>调用时机：{@link #confirmByUser} 在第 3 步发现审批单已过期时调用。
     * 这里用 {@code @Transactional} 保证 EXPIRED 状态推进 + 审计原子落库。
     * 方法名以 AndThrow 结尾，明确告诉调用方它一定会抛异常。</p>
     *
     * @param pending 已确认过期的审批单实体。
     * @param tenantId 租户边界。
     * @param reason 给审计记录的原因。
     */
    @Transactional
    public void markExpiredAndThrow(CsPendingActionEntity pending, Long tenantId, String reason) {
        LocalDateTime now = LocalDateTime.now();
        pending.setApprovalStatus(APPROVAL_EXPIRED);
        pending.setUpdatedAt(now);
        pendingActionMapper.updateById(pending);

        CsBusinessActionEntity action = businessActionMapper.selectById(pending.getBusinessActionId());
        action.setActionStatus(STATUS_EXPIRED);
        action.setUpdatedAt(now);
        businessActionMapper.updateById(action);

        recordAudit(action.getId(), tenantId, AUDIT_EXPIRED, OPERATOR_SYSTEM, null, reason, Map.of());
        throw new IllegalStateException("审批单已过期，无法确认");
    }

    // ============================================================
    // 8. 工具方法：风险判定、审计、序列化、校验
    // ============================================================

    /**
     * 风险等级判定。
     *
     * <p>调用时机：{@link #createPendingAction} 创建动作前。
     * 返回 {@link RiskAssessment}，包含 riskLevel 和 requiresHumanApproval。</p>
     *
     * <p>规则（阶段 5.6 演示版）：
     * <ul>
     *   <li>CREATE_AFTER_SALES：申请金额 ≥ 500 元 → HIGH（必须人工审批）；否则 LOW。</li>
     *   <li>ISSUE_COUPON：券面额 ≥ 500 元 → HIGH；否则 LOW。</li>
     *   <li>CREATE_INVOICE：发票金额来自订单实付，无法在 propose 阶段精确判断，保守按 LOW 处理。</li>
     *   <li>其它未知类型：CRITICAL（必须人工审批），避免漏判。</li>
     * </ul>
     * 该规则可被 customer.requestPayload 里的 riskLevel 字段覆盖，
     * 让前置意图识别（投诉类）直接强制高风险。</p>
     */
    private RiskAssessment assessRisk(String actionType, Map<String, Object> payload) {
        // 第 1 步：如果工具层已经传了显式 riskLevel（例如投诉场景强制 HIGH），直接采用。
        String explicitRisk = readString(payload, "riskLevel");
        if (StringUtils.hasText(explicitRisk)) {
            String normalized = explicitRisk.toUpperCase(Locale.ROOT);
            boolean needsHuman = RISK_HIGH.equals(normalized) || RISK_CRITICAL.equals(normalized) || RISK_MEDIUM.equals(normalized);
            return new RiskAssessment(normalized, needsHuman);
        }

        // 第 2 步：按动作类型 + 金额做默认判定。
        BigDecimal amount = readAmountForRisk(actionType, payload);
        if (amount != null && amount.compareTo(HIGH_RISK_AMOUNT_THRESHOLD) >= 0) {
            return new RiskAssessment(RISK_HIGH, true);
        }

        // 第 3 步：未知动作类型保守判 CRITICAL。
        if (!ACTION_CREATE_AFTER_SALES.equals(actionType)
                && !ACTION_ISSUE_COUPON.equals(actionType)
                && !ACTION_CREATE_INVOICE.equals(actionType)) {
            return new RiskAssessment(RISK_CRITICAL, true);
        }
        return new RiskAssessment(RISK_LOW, false);
    }

    /**
     * 按动作类型从 payload 里取用于风险判定的金额字段。
     */
    private BigDecimal readAmountForRisk(String actionType, Map<String, Object> payload) {
        return switch (actionType) {
            case ACTION_CREATE_AFTER_SALES -> readBigDecimal(payload, "requestedAmount");
            case ACTION_ISSUE_COUPON -> readBigDecimal(payload, "couponAmount");
            default -> null;
        };
    }

    /**
     * 追加一条审计记录。
     *
     * <p>调用时机：每个状态变迁点。本方法是「只追加不修改」原则的落地点。</p>
     */
    private void recordAudit(Long businessActionId, Long tenantId, String auditType,
                             String operatorType, Long operatorId, String summary, Map<String, Object> payload) {
        CsActionAuditEntity audit = new CsActionAuditEntity();
        audit.setTenantId(tenantId);
        audit.setBusinessActionId(businessActionId);
        audit.setAuditType(auditType);
        audit.setOperatorType(operatorType);
        audit.setOperatorId(operatorId);
        audit.setAuditSummary(summary);
        audit.setAuditPayload(toJson(payload));
        audit.setCreatedAt(LocalDateTime.now());
        actionAuditMapper.insert(audit);
    }

    /**
     * 生成业务动作编号。
     */
    private String buildActionNo(Long tenantId, LocalDateTime now) {
        return ACTION_NO_PREFIX + "-" + tenantId + "-" + BUSINESS_NO_TIME_FORMATTER.format(now);
    }

    /**
     * 加载并校验审批单的租户归属。
     */
    private CsPendingActionEntity requirePendingForTenant(Long pendingActionId, Long tenantId) {
        CsPendingActionEntity pending = pendingActionMapper.selectById(pendingActionId);
        if (pending == null || !tenantId.equals(pending.getTenantId())) {
            throw new IllegalArgumentException("审批单不存在或不属于当前租户 pendingActionId=" + pendingActionId);
        }
        return pending;
    }

    /**
     * 校验审批单状态。
     */
    private void requireApprovalStatus(CsPendingActionEntity pending, String expected, String message) {
        if (!expected.equals(pending.getApprovalStatus())) {
            throw new IllegalStateException(message + "（当前状态=" + pending.getApprovalStatus() + "）");
        }
    }

    /**
     * 从 business_action.request_payload 读出 confirmToken。
     */
    private String readConfirmToken(CsBusinessActionEntity action) {
        Map<String, Object> payload = parsePayload(action.getRequestPayload());
        if (payload == null) {
            return null;
        }
        Object token = payload.get("_confirmToken");
        return token == null ? null : token.toString();
    }

    /**
     * 从 request_payload 解析 customerId（详情接口展示用）。
     */
    private Long parseCustomerIdFromPayload(Map<String, Object> payload) {
        if (payload == null) {
            return null;
        }
        return readLong(payload, "customerId");
    }

    /**
     * 把对象序列化为 JSON 字符串；失败时返回 "{}"，避免影响主流程。
     */
    private String toJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException exception) {
            log.warn("序列化失败，降级为空 JSON object", exception);
            return "{}";
        }
    }

    /**
     * 把 JSONB 字符串反序列化为 Map。
     */
    private Map<String, Object> parsePayload(String json) {
        if (!StringUtils.hasText(json)) {
            return null;
        }
        try {
            return objectMapper.readValue(json, new TypeReference<Map<String, Object>>() {
            });
        } catch (JsonProcessingException exception) {
            log.warn("反序列化 payload 失败 json={}", json, exception);
            return null;
        }
    }

    private String readString(Map<String, Object> payload, String key) {
        Object value = payload.get(key);
        return value == null ? null : value.toString();
    }

    private Long readLong(Map<String, Object> payload, String key) {
        Object value = payload.get(key);
        if (value == null) {
            return null;
        }
        if (value instanceof Number number) {
            return number.longValue();
        }
        try {
            return Long.parseLong(value.toString());
        } catch (NumberFormatException exception) {
            return null;
        }
    }

    private BigDecimal readBigDecimal(Map<String, Object> payload, String key) {
        Object value = payload.get(key);
        if (value == null) {
            return null;
        }
        if (value instanceof BigDecimal decimal) {
            return decimal;
        }
        if (value instanceof Number number) {
            return new BigDecimal(number.toString());
        }
        try {
            return new BigDecimal(value.toString());
        } catch (NumberFormatException exception) {
            return null;
        }
    }

    /**
     * 风险判定结果。
     *
     * @param riskLevel 风险等级（NONE/LOW/MEDIUM/HIGH/CRITICAL）。
     * @param requiresHumanApproval 是否必须人工审批。
     */
    private record RiskAssessment(String riskLevel, boolean requiresHumanApproval) {
    }

    /**
     * 把单条 PendingAction 转成 Agent 响应里展示的 Summary。
     *
     * <p>调用时机：{@code CustomerAgentActionChatService} 在响应里汇总本轮生成的动作。
     * 单独抽成 public 方法是因为工具层和 Service 层都要用。</p>
     *
     * @param pending 待审批单实体。
     * @param action 业务动作实体。
     * @param summary 给前端展示的一句话摘要。
     */
    public PendingActionSummary toSummary(CsPendingActionEntity pending, CsBusinessActionEntity action, String summary) {
        return new PendingActionSummary(
                pending.getId(),
                action.getId(),
                action.getActionNo(),
                action.getActionType(),
                action.getActionStatus(),
                pending.getApprovalStatus(),
                action.getRiskLevel(),
                Boolean.TRUE.equals(action.getRequiresApproval()),
                summary
        );
    }
}
