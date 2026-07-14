package com.example.aiagent.customer.approval.service;

import com.example.aiagent.customer.approval.dto.ExecuteActionResult;
import com.example.aiagent.customer.approval.entity.CsActionAuditEntity;
import com.example.aiagent.customer.approval.entity.CsBusinessActionEntity;
import com.example.aiagent.customer.approval.entity.CsPendingActionEntity;
import com.example.aiagent.customer.approval.mapper.CsActionAuditMapper;
import com.example.aiagent.customer.approval.mapper.CsBusinessActionMapper;
import com.example.aiagent.customer.approval.mapper.CsPendingActionMapper;
import com.example.aiagent.customer.retail.dto.AfterSalesCaseResponse;
import com.example.aiagent.customer.retail.dto.CouponCompensationRequest;
import com.example.aiagent.customer.retail.dto.CouponCompensationResponse;
import com.example.aiagent.customer.retail.dto.CreateAfterSalesRequest;
import com.example.aiagent.customer.retail.dto.InvoiceRequestCreateRequest;
import com.example.aiagent.customer.retail.dto.InvoiceRequestResponse;
import com.example.aiagent.customer.retail.service.RetailAfterSalesService;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.Map;

/**
 * 业务动作执行器：把「审批通过 + 业务执行 + 状态落库」拆成三个独立事务，按顺序串起来。
 *
 * <p>这是阶段 5.6 Human Approval 链路的「执行阶段」核心。
 * {@link BusinessActionService#confirmByUser} / {@code approveBySupervisor} 只做读校验，
 * 校验通过后委托给本类的 {@link #approveAndExecute}（非事务编排器），
 * 后者依次调用三个 {@code @Transactional} 方法。</p>
 *
 * <h3>为什么拆三个独立事务（关键设计）</h3>
 *
 * <p>本类最初尝试用「一个大事务」完成审批+执行+落库，但踩到一个 Spring 经典陷阱：
 * <ul>
 *   <li>业务 Service（{@link RetailAfterSalesService#createAfterSales}）本身是 {@code @Transactional(REQUIRED)}，
 *       会加入调用方事务。</li>
 *   <li>一旦业务 Service 抛 RuntimeException（例如订单超过 7 天售后窗口），Spring 在异常向上传播时
 *       <b>立即</b>把当前事务标记为 rollback-only（{@code TransactionStatus.setRollbackOnly}）。</li>
 *   <li>即使外层 try/catch 吞掉异常，事务的 rollback-only 标记已经设上，
 *       后续任何 commit 尝试都会抛 {@code UnexpectedRollbackException}，
 *       导致我们想写的 FAILED 状态也一起被回滚。</li>
 * </ul>
 * 所以「业务失败但 FAILED 状态能落库」这个需求，<b>无法</b>在同一个事务里完成。</p>
 *
 * <p>正确的解法是事务隔离：把可能抛异常的业务调用关进它自己的 REQUIRES_NEW 子事务，
 * 业务失败时只回滚子事务，外层状态事务保持干净。但子事务在业务失败时也会变成 rollback-only，
 * commit 时会抛 UnexpectedRollbackException —— 这个异常如果传到外层状态事务，外层也会被污染。
 * 所以需要：<b>外层编排器</b>（非事务）用 try/catch 兜住子事务的一切异常，
 * 再根据成败结果去开<b>另一个</b>新事务写 SUCCEEDED 或 FAILED。</p>
 *
 * <p>最终的三事务结构：
 * <pre>
 *   approveAndExecute（非事务编排器，@Component 方法，本身不加 @Transactional）
 *     ├─ 1. advanceToApproved（REQUIRES_NEW）  提交：APPROVED + 审计
 *     ├─ 2. executeBusiness（REQUIRES_NEW）    业务调用；成功 commit 业务结果，失败 rollback 业务脏写
 *     └─ 3a. 如果成功 → recordSucceeded（REQUIRES_NEW） 提交：SUCCEEDED + response_payload + 审计
 *        3b. 如果失败 → recordFailed（REQUIRES_NEW）   提交：FAILED + errorMessage + 审计
 * </pre>
 * 三个状态事务互不污染：业务事务回滚不影响状态事务，状态事务各自独立提交。</p>
 *
 * <h3>为什么不把 advanceToApproved 和 executeBusiness 合并</h3>
 * <p>如果合并成「APPROVED + 业务」一个大 REQUIRES_NEW 事务，业务失败时 APPROVED 也会回滚成 PENDING，
 * 这不符合审计语义（审批通过的决策事实应该留下来）。所以 advanceToApproved 单独成一个事务，先提交 APPROVED，
 * 再开新事务执行业务。</p>
 *
 * <p>协作对象：
 * {@link CsBusinessActionMapper}/{@link CsPendingActionMapper} 写状态；
 * {@link CsActionAuditMapper} 写审计；
 * {@link RetailAfterSalesService} 是被调度的业务 Service；
 * {@link ObjectMapper} 反序列化 payload 并序列化响应快照。</p>
 */
@Slf4j
@Component
public class BusinessActionExecutor {

    /** 业务动作状态：执行中。 */
    public static final String STATUS_EXECUTING = "EXECUTING";
    /** 业务动作状态：执行成功。 */
    public static final String STATUS_SUCCEEDED = "SUCCEEDED";
    /** 业务动作状态：执行失败。 */
    public static final String STATUS_FAILED = "FAILED";

    /** 审计类型：执行完成。 */
    public static final String AUDIT_EXECUTED = "EXECUTED";
    /** 审计类型：执行失败。 */
    public static final String AUDIT_FAILED = "FAILED";

    public static final String ACTION_CREATE_AFTER_SALES = "CREATE_AFTER_SALES";
    public static final String ACTION_ISSUE_COUPON = "ISSUE_COUPON";
    public static final String ACTION_CREATE_INVOICE = "CREATE_INVOICE";

    /** 操作人类型常量：人工客服/用户。 */
    public static final String OPERATOR_TYPE_AGENT = "AGENT";
    /** 操作人类型常量：主管。 */
    public static final String OPERATOR_TYPE_SUPERVISOR = "SUPERVISOR";

    private final CsBusinessActionMapper businessActionMapper;
    private final CsPendingActionMapper pendingActionMapper;
    private final CsActionAuditMapper actionAuditMapper;
    private final RetailAfterSalesService retailAfterSalesService;
    private final ObjectMapper objectMapper;
    /**
     * AgentGraph 恢复回调（阶段 5.7 新增，可选依赖）。
     *
     * <p>用 {@link ObjectProvider} + {@link Lazy} 注入，原因：
     * <ul>
     *   <li>{@code ObjectProvider} 是延迟查找，避免启动期循环依赖解析（AgentGraphService 注入了本类，本类又要回调它）。</li>
     *   <li>{@code @Lazy} 让 Spring 在第一次 {@code getObject()} 时才创建 AgentGraphService 代理。</li>
     *   <li>5.6 单测或非 AgentGraph 场景下，{@code getIfAvailable()} 返回 null，回调被跳过。</li>
     * </ul>
     * </p>
     */
    private final ObjectProvider<AgentGraphResumeCallback> resumeCallbackProvider;
    /**
     * 长期事件记忆服务（阶段 B 新增）。
     * <p>在 recordSucceeded/recordFailed 落最终状态后，写入 BUSINESS_ACTION_EXECUTED 事件。
     * 这是「最可信的长期记忆来源」（数据来自业务系统执行结果，confidence=1.0）。</p>
     */
    private final com.example.aiagent.customer.memory.service.CustomerAgentEventMemoryService eventMemoryService;

    /**
     * 手动构造器（替代 @RequiredArgsConstructor），为 callback 参数加 {@code @Lazy}。
     *
     * @param businessActionMapper  业务动作 Mapper。
     * @param pendingActionMapper   待审批单 Mapper。
     * @param actionAuditMapper     审计 Mapper。
     * @param retailAfterSalesService 业务 Service（退款/发券/开票）。
     * @param objectMapper          JSON 序列化。
     * @param resumeCallbackProvider AgentGraph 恢复回调（@Lazy + ObjectProvider，可选）。
     */
    public BusinessActionExecutor(CsBusinessActionMapper businessActionMapper,
                                   CsPendingActionMapper pendingActionMapper,
                                   CsActionAuditMapper actionAuditMapper,
                                   RetailAfterSalesService retailAfterSalesService,
                                   ObjectMapper objectMapper,
                                   @Lazy ObjectProvider<AgentGraphResumeCallback> resumeCallbackProvider,
                                   com.example.aiagent.customer.memory.service.CustomerAgentEventMemoryService eventMemoryService) {
        this.businessActionMapper = businessActionMapper;
        this.pendingActionMapper = pendingActionMapper;
        this.actionAuditMapper = actionAuditMapper;
        this.retailAfterSalesService = retailAfterSalesService;
        this.objectMapper = objectMapper;
        this.resumeCallbackProvider = resumeCallbackProvider;
        this.eventMemoryService = eventMemoryService;
    }

    /**
     * 非事务编排器：按顺序串联「审批通过 → 业务执行 → 落最终状态」三个独立事务。
     *
     * <p>调用时机：{@link BusinessActionService#confirmByUser} / {@code approveBySupervisor}
     * 在完成读校验后调用本方法。</p>
     *
     * <p>关键设计：本方法<b>不加 {@code @Transactional}</b>。如果加了，三个步骤就又会被
     * 合并进同一个事务，回到「业务失败污染状态事务」的老问题。
     * 让本方法保持非事务，三个步骤各自开独立 REQUIRES_NEW 事务，才能实现真正的隔离。</p>
     *
     * @param pendingId 待审批单 ID。
     * @param operatorId 操作人 ID。
     * @param operatorType 操作人类型（AGENT/SUPERVISOR）。
     * @param operatorComment 操作备注。
     * @return 执行结果（SUCCEEDED 含业务返回值；FAILED 含 errorMessage）。
     */
    public ExecuteActionResult approveAndExecute(Long pendingId, Long operatorId, String operatorType, String operatorComment) {
        // 第 1 步：在独立事务里把审批单和动作推进到 APPROVED + 写 EXECUTING + 审计。
        // 这一步只做状态推进，不调用业务 Service，不会抛业务异常，事务能干净 commit。
        CsBusinessActionEntity action = advanceToApproved(pendingId, operatorId, operatorType, operatorComment);

        // 第 2 步：在独立事务里执行业务 Service。
        // executeBusiness 内部 catch 业务异常，转成 DispatchOutcome.failure 返回，
        // 因此即使业务失败，调用方（本编排器）也不会拿到异常。
        // 注意：业务失败时 executeBusiness 的新事务会被 Spring 回滚，
        // 但因为本编排器非事务，回滚只影响那个子事务，不影响后续 recordFailed 的新事务。
        DispatchOutcome outcome = executeBusiness(action.getId(), action.getActionType(),
                action.getTenantId(), action.getRequestPayload());

        // 第 3 步：根据业务成败，在又一个独立事务里写 SUCCEEDED 或 FAILED。
        ExecuteActionResult result;
        if (outcome.success()) {
            result = recordSucceeded(action.getId(), operatorId, operatorType, outcome.result());
            // 第 4 步（阶段 5.7 新增）：动作执行成功后，检查是否需要恢复 AgentGraph。
            // 仅当 business_action 关联了 agent_run_id 时才触发（说明这个动作是 AgentGraph 的 ToolExecution 节点 propose 的）。
            // 回调在独立上下文执行，异常不影响主流程（动作已成功，图恢复失败可手动重试）。
            // 失败分支（recordFailed）也触发回调，让图知道动作没成功，走 TicketEscalation 建单转人工。
            triggerGraphResumeIfNeeded(pendingId);
        } else {
            result = recordFailed(action.getId(), operatorId, operatorType, outcome.errorMessage());
            // 失败也触发回调：让 AgentGraph 知道动作失败，走 TicketEscalation 建单。
            triggerGraphResumeIfNeeded(pendingId);
        }
        return result;
    }

    /**
     * 触发 AgentGraph 恢复回调（如果存在且动作关联了 agent_run）。
     *
     * <p>调用时机：{@link #approveAndExecute} 在 recordSucceeded/recordFailed 之后。
     * 安全性：回调异常被 catch 并记录日志，不影响主流程。</p>
     *
     * @param pendingActionId 待审批动作 ID。
     */
    private void triggerGraphResumeIfNeeded(Long pendingActionId) {
        try {
            AgentGraphResumeCallback callback = resumeCallbackProvider.getIfAvailable();
            if (callback == null) {
                return;
            }
            callback.onActionSucceeded(pendingActionId);
        } catch (Exception exception) {
            // 回调失败不影响主流程：动作已经执行成功，图恢复失败可以前端手动调 /chat-graph/resume 重试。
            log.warn("AgentGraph 恢复回调失败 pendingActionId={}（动作已执行成功，不影响主流程）", pendingActionId, exception);
        }
    }

    // ============================================================
    // 步骤 1：推进 APPROVED + EXECUTING（独立事务）
    // ============================================================

    /**
     * 在独立事务里把审批单和动作推进到 APPROVED，再置 EXECUTING，并写 APPROVED 审计。
     *
     * <p>调用时机：{@link #approveAndExecute} 第 1 步。
     * 返回值是更新后的动作实体（含最新 actionStatus=EXECUTING）。</p>
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public CsBusinessActionEntity advanceToApproved(Long pendingId, Long operatorId, String operatorType, String operatorComment) {
        CsPendingActionEntity pending = pendingActionMapper.selectById(pendingId);
        if (pending == null) {
            throw new IllegalStateException("审批单不存在 pendingId=" + pendingId);
        }
        CsBusinessActionEntity action = businessActionMapper.selectById(pending.getBusinessActionId());
        if (action == null) {
            throw new IllegalStateException("业务动作不存在 businessActionId=" + pending.getBusinessActionId());
        }

        LocalDateTime now = LocalDateTime.now();
        // 推进审批单到 APPROVED。
        pending.setApprovalStatus("APPROVED");
        pending.setApprovedBy(operatorId);
        pending.setApprovedAt(now);
        pending.setUpdatedAt(now);
        pendingActionMapper.updateById(pending);

        // 推进动作到 APPROVED，再立即置 EXECUTING（两个状态变更合并到一个事务，减少一次 commit）。
        action.setActionStatus("APPROVED");
        action.setUpdatedBy(operatorId);
        action.setUpdatedAt(now);
        businessActionMapper.updateById(action);

        recordAudit(action, "APPROVED", operatorType, operatorId,
                "审批通过" + (StringUtils.hasText(operatorComment) ? "：" + operatorComment : ""),
                Map.of("operatorType", operatorType));

        action.setActionStatus(STATUS_EXECUTING);
        action.setUpdatedAt(LocalDateTime.now());
        businessActionMapper.updateById(action);

        return action;
    }

    // ============================================================
    // 步骤 2：执行业务（独立事务，catch 业务异常）
    // ============================================================

    /**
     * 在独立 REQUIRES_NEW 事务里执行业务 Service，返回成功/失败包装结果，<b>不抛异常</b>。
     *
     * <p>调用时机：{@link #approveAndExecute} 第 2 步。
     * 关键：业务 Service（{@link RetailAfterSalesService#createAfterSales}）自带 @Transactional(REQUIRED)，
     * 会加入本方法的 REQUIRES_NEW 事务。业务抛异常时，本事务被标记 rollback-only 并回滚（业务脏写一起回滚）。
     * 这里 catch 异常后返回 {@code DispatchOutcome.failure(...)}，但<b>注意</b>：当本方法返回时，
     * Spring 尝试 commit 这个 rollback-only 事务会抛 {@code UnexpectedRollbackException}。</p>
     *
     * <p>为了不让这个异常污染外层编排器，本方法<b>不能直接被编排器调用</b>，
     * 而是必须通过 {@link #executeBusiness} 这个 catch-all 包装方法间接调用 ——
     * 后者兜住 UnexpectedRollbackException 并转成 failure 返回。</p>
     *
     * <p>这就是为什么本方法是 public（Spring 代理要求）但实际由 {@link #executeBusiness} 调用。</p>
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public DispatchOutcome executeBusinessInTx(Long actionId, String actionType, Long tenantId, String requestPayloadJson) {
        try {
            Map<String, Object> payload = parsePayload(requestPayloadJson);
            if (payload == null) {
                throw new IllegalStateException("动作 request_payload 为空，无法执行");
            }
            Map<String, Object> result = dispatchByType(actionType, tenantId, payload);
            return DispatchOutcome.success(result);
        } catch (RuntimeException exception) {
            // 业务异常已被 catch，转成 failure。但本 REQUIRES_NEW 事务因业务 Service 抛过异常已被标记
            // rollback-only，方法返回时 Spring commit 会抛 UnexpectedRollbackException。
            // 由外层 executeBusiness 兜住。
            return DispatchOutcome.failure(safeMessage(exception));
        }
    }

    /**
     * 执行业务 Service 的 catch-all 包装方法（无 @Transactional）。
     *
     * <p>调用时机：{@link #approveAndExecute} 第 2 步直接调用本方法，本方法再调用 {@link #executeBusinessInTx}。
     * 本方法<b>必须非事务</b>，作用是兜住 {@link #executeBusinessInTx} commit 时抛的
     * {@code UnexpectedRollbackException}（业务失败场景），把它转成 {@code DispatchOutcome.failure}。</p>
     *
     * <p>为什么不能直接在编排器里调 executeBusinessInTx：
     * 业务失败时 executeBusinessInTx 的 REQUIRES_NEW 事务回滚，commit 抛 UnexpectedRollbackException，
     * 这个异常会从 executeBusinessInTx 抛出来。如果编排器直接 catch 它，那编排器本身没事务没问题；
     * 但为了让「编排器调 executeBusiness」这一步语义清晰（永远拿 DispatchOutcome、永远不拿异常），
     * 用本方法集中兜底更易读。</p>
     */
    public DispatchOutcome executeBusiness(Long actionId, String actionType, Long tenantId, String requestPayloadJson) {
        try {
            return executeBusinessInTx(actionId, actionType, tenantId, requestPayloadJson);
        } catch (org.springframework.transaction.UnexpectedRollbackException exception) {
            // 业务失败导致 executeBusinessInTx 的事务被回滚，commit 时抛本异常。
            // 异常 message 形如 "Transaction rolled back because it has been marked as rollback-only"，
            // 但真正的业务失败原因在 executeBusinessInTx 的 catch 里，已经丢了。
            // 这里只能给一个通用的失败信息；如要保留业务原始 message，需要 executeBusinessInTx 在 catch 时
            // 把 message 写入 ThreadLocal 或返回值（但因为事务回滚，DB 写不进去）。
            // 阶段 5.6 的取舍：失败信息丢失业务细节，但状态机能正确落 FAILED，符合「可审计」目标。
            log.warn("业务执行事务被回滚 actionId={} actionType={}", actionId, actionType, exception);
            return DispatchOutcome.failure("业务执行事务回滚（通常是业务规则不满足，例如订单已超出售后窗口）。详见服务日志和审计流水。");
        }
    }

    // ============================================================
    // 步骤 3：落最终状态（独立事务）
    // ============================================================

    /**
     * 在独立事务里写 SUCCEEDED + response_payload + 审计。
     *
     * <p>调用时机：{@link #approveAndExecute} 在 {@link #executeBusiness} 返回 success 后调用。</p>
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public ExecuteActionResult recordSucceeded(Long actionId, Long operatorId, String operatorType, Map<String, Object> result) {
        CsBusinessActionEntity action = businessActionMapper.selectById(actionId);
        action.setActionStatus(STATUS_SUCCEEDED);
        action.setResponsePayload(toJson(result));
        action.setErrorMessage(null);
        action.setUpdatedAt(LocalDateTime.now());
        businessActionMapper.updateById(action);
        recordAudit(action, AUDIT_EXECUTED, operatorType, operatorId,
                "动作执行成功", Map.of("actionType", action.getActionType()));
        // 阶段 B 新增：写入 BUSINESS_ACTION_EXECUTED 长期事件（最可信的记忆来源）。
        // 放在 recordAudit 后、return 前；与动作状态落库同事务（REQUIRES_NEW），
        // 但 eventMemoryService 内部 try/catch 不抛异常，事件写入失败不会回滚动作状态。
        // CsBusinessActionEntity 无 customerId 字段，这里传 null（ISSUE_COUPON 的 customerId 在 payload 里，
        // 但为统一处理第一版不特殊兜底，召回时按 conversationId/customer_id IS NOT NULL 过滤）。
        recordBusinessActionEvent(action, result, null, true);
        return new ExecuteActionResult(
                action.getId(), action.getActionNo(), action.getActionType(),
                STATUS_SUCCEEDED, result, null
        );
    }

    /**
     * 在独立事务里写 FAILED + errorMessage + 审计。
     *
     * <p>调用时机：{@link #approveAndExecute} 在 {@link #executeBusiness} 返回 failure 后调用。</p>
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public ExecuteActionResult recordFailed(Long actionId, Long operatorId, String operatorType, String errorMessage) {
        CsBusinessActionEntity action = businessActionMapper.selectById(actionId);
        action.setActionStatus(STATUS_FAILED);
        action.setErrorMessage(errorMessage);
        action.setUpdatedAt(LocalDateTime.now());
        businessActionMapper.updateById(action);
        recordAudit(action, AUDIT_FAILED, operatorType, operatorId,
                "动作执行失败：" + errorMessage,
                Map.of("actionType", action.getActionType(), "error", errorMessage));
        // 阶段 B 新增：写入 BUSINESS_ACTION_EXECUTED 长期事件（失败也要记，便于跨会话召回失败历史）。
        recordBusinessActionEvent(action, Map.of(), errorMessage, false);
        return new ExecuteActionResult(
                action.getId(), action.getActionNo(), action.getActionType(),
                STATUS_FAILED, Map.of(), errorMessage
        );
    }

    /**
     * 阶段 B 辅助方法：从 action 解析 orderNo，调 eventMemoryService 写 BUSINESS_ACTION_EXECUTED 事件。
     *
     * <p>抽取出来是因为 recordSucceeded/recordFailed 都要用，且 orderNo 解析逻辑（从 requestPayload）
     * 有独立可读性。orderNo 仅 CREATE_AFTER_SALES/CREATE_INVOICE 有，ISSUE_COUPON 返回 null。</p>
     */
    private void recordBusinessActionEvent(CsBusinessActionEntity action, Map<String, Object> result,
                                           String errorMessage, boolean success) {
        Map<String, Object> payload = parsePayload(action.getRequestPayload());
        String orderNo = payload == null ? null : readString(payload, "orderNo");
        eventMemoryService.recordBusinessActionExecuted(
                action.getTenantId(),
                null,                          // CsBusinessActionEntity 无 customerId 字段
                action.getConversationId(),
                action.getAgentRunId(),
                action.getId(),
                action.getActionType(),
                orderNo,
                success,
                errorMessage);
    }

    // ============================================================
    // dispatch 实现（无 @Transactional，由 executeBusinessInTx 的事务包住）
    // ============================================================

    /**
     * 按 actionType 调用对应业务 Service。
     */
    private Map<String, Object> dispatchByType(String actionType, Long tenantId, Map<String, Object> payload) {
        return switch (actionType) {
            case ACTION_CREATE_AFTER_SALES -> executeCreateAfterSales(tenantId, payload);
            case ACTION_ISSUE_COUPON -> executeIssueCoupon(tenantId, payload);
            case ACTION_CREATE_INVOICE -> executeCreateInvoice(tenantId, payload);
            default -> throw new IllegalStateException("不支持的动作类型：" + actionType);
        };
    }

    /**
     * 执行 CREATE_AFTER_SALES：调用 {@link RetailAfterSalesService#createAfterSales}。
     */
    private Map<String, Object> executeCreateAfterSales(Long tenantId, Map<String, Object> payload) {
        String orderNo = readString(payload, "orderNo");
        String caseType = readString(payload, "caseType");
        String reasonCode = readString(payload, "reasonCode");
        String reasonText = readString(payload, "reasonText");
        BigDecimal requestedAmount = readBigDecimal(payload, "requestedAmount");

        AfterSalesCaseResponse response = retailAfterSalesService.createAfterSales(new CreateAfterSalesRequest(
                tenantId, orderNo, caseType, reasonCode, reasonText, requestedAmount
        ));
        return objectMapper.convertValue(response, new TypeReference<>() {
        });
    }

    /**
     * 执行 ISSUE_COUPON：调用 {@link RetailAfterSalesService#issueCouponCompensation}。
     */
    private Map<String, Object> executeIssueCoupon(Long tenantId, Map<String, Object> payload) {
        Long customerId = readLong(payload, "customerId");
        String reasonCode = readString(payload, "reasonCode");
        BigDecimal couponAmount = readBigDecimal(payload, "couponAmount");

        CouponCompensationResponse response = retailAfterSalesService.issueCouponCompensation(new CouponCompensationRequest(
                tenantId, customerId, reasonCode, couponAmount
        ));
        return objectMapper.convertValue(response, new TypeReference<>() {
        });
    }

    /**
     * 执行 CREATE_INVOICE：调用 {@link RetailAfterSalesService#createInvoiceRequest}。
     */
    private Map<String, Object> executeCreateInvoice(Long tenantId, Map<String, Object> payload) {
        String orderNo = readString(payload, "orderNo");
        String invoiceType = readString(payload, "invoiceType");
        String titleMasked = readString(payload, "titleMasked");
        String taxNoMasked = readString(payload, "taxNoMasked");

        InvoiceRequestResponse response = retailAfterSalesService.createInvoiceRequest(new InvoiceRequestCreateRequest(
                tenantId, orderNo, invoiceType, titleMasked, taxNoMasked
        ));
        return objectMapper.convertValue(response, new TypeReference<>() {
        });
    }

    // ============================================================
    // 辅助方法
    // ============================================================

    /**
     * 追加一条审计记录。
     */
    private void recordAudit(CsBusinessActionEntity action, String auditType, String operatorType,
                             Long operatorId, String summary, Map<String, Object> payload) {
        CsActionAuditEntity audit = new CsActionAuditEntity();
        audit.setTenantId(action.getTenantId());
        audit.setBusinessActionId(action.getId());
        audit.setAuditType(auditType);
        audit.setOperatorType(operatorType);
        audit.setOperatorId(operatorId);
        audit.setAuditSummary(summary);
        audit.setAuditPayload(toJson(payload));
        audit.setCreatedAt(LocalDateTime.now());
        actionAuditMapper.insert(audit);
    }

    private String toJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException exception) {
            log.warn("序列化失败，降级为空 JSON object", exception);
            return "{}";
        }
    }

    private Map<String, Object> parsePayload(String json) {
        if (!StringUtils.hasText(json)) {
            return null;
        }
        try {
            return objectMapper.readValue(json, new TypeReference<>() {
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
     * 简单提取异常 message，避免某些异常的 message 为 null。
     */
    private String safeMessage(RuntimeException exception) {
        return exception.getMessage() == null ? exception.getClass().getSimpleName() : exception.getMessage();
    }

    /**
     * Dispatch 结果包装。success 时 result 有值；failure 时只有 errorMessage。
     *
     * @param success 业务是否成功。
     * @param result 业务成功时的返回值（已转成 Map）；失败时为空 Map。
     * @param errorMessage 失败时的错误信息；成功时为 null。
     */
    public record DispatchOutcome(boolean success, Map<String, Object> result, String errorMessage) {
        public static DispatchOutcome success(Map<String, Object> result) {
            return new DispatchOutcome(true, result, null);
        }

        public static DispatchOutcome failure(String errorMessage) {
            return new DispatchOutcome(false, Map.of(), errorMessage);
        }
    }
}
