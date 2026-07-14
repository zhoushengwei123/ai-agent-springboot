package com.example.aiagent.customer.approval.controller;

import com.example.aiagent.customer.approval.dto.ApproveActionRequest;
import com.example.aiagent.customer.approval.dto.CancelActionRequest;
import com.example.aiagent.customer.approval.dto.ConfirmActionRequest;
import com.example.aiagent.customer.approval.dto.ExecuteActionResult;
import com.example.aiagent.customer.approval.dto.PendingActionDetailResponse;
import com.example.aiagent.customer.approval.dto.PendingActionResponse;
import com.example.aiagent.customer.approval.dto.RejectActionRequest;
import com.example.aiagent.customer.approval.service.BusinessActionExecutor;
import com.example.aiagent.customer.approval.service.BusinessActionService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * 阶段 5.6 待审批动作的 HTTP 入口。
 *
 * <p>这个 Controller 对外暴露 {@code /api/v1/cs/pending-actions/**}，
 * 负责「Human Approval / pending_action」链路的查询、确认、审批、拒绝、取消和过期扫描。</p>
 *
 * <p>职责边界：
 * 只做 HTTP 解析和参数透传，不写业务规则；业务规则集中在 {@link BusinessActionService}。
 * 所有写接口都按 tenantId 隔离，防止跨租户审批或执行别人的动作。</p>
 *
 * <p>和阶段 5.5 的关系：
 * 5.5 的 {@code CustomerAgentActionTools} 只生成 pending_action；
 * 真正的执行入口在本类的 {@code confirm} 和 {@code approve} 接口。</p>
 */
@RestController("csPendingActionController")
@RequiredArgsConstructor
@RequestMapping(value = "/api/v1/cs/pending-actions", produces = MediaType.APPLICATION_JSON_VALUE + ";charset=UTF-8")
public class PendingActionController {

    private final BusinessActionService businessActionService;

    /**
     * 列出待审批动作。
     *
     * <p>接口：http://localhost:18081/api/v1/cs/pending-actions?tenantId=1&status=PENDING</p>
     *
     * @param tenantId 租户 ID（query，必填）。
     * @param status 可选审批状态过滤：PENDING/APPROVED/REJECTED/EXPIRED/CANCELLED。
     * @return 待审批动作列表项。
     */
    @GetMapping
    public List<PendingActionResponse> list(@RequestParam("tenantId") Long tenantId,
                                            @RequestParam(value = "status", required = false) String status) {
        // Service 内部会按 tenantId 强制隔离查询，防止跨租户看到其它租户的待审批单。
        return businessActionService.listByTenant(tenantId, status);
    }

    /**
     * 查询单个待审批动作详情（含请求/响应快照和审计流水）。
     *
     * <p>接口：http://localhost:18081/api/v1/cs/pending-actions/{id}?tenantId=1</p>
     *
     * @param id 待审批单 ID（path）。
     * @param tenantId 租户 ID（query，必填）。
     * @return 详情响应，含 requestPayload、responsePayload 和 audits。
     */
    @GetMapping("/{id}")
    public PendingActionDetailResponse detail(@PathVariable("id") Long id,
                                              @RequestParam("tenantId") Long tenantId) {
        return businessActionService.getDetail(id, tenantId);
    }

    /**
     * 用户自助确认（仅低风险动作）。
     *
     * <p>接口：http://localhost:18081/api/v1/cs/pending-actions/{id}/confirm</p>
     *
     * <p>body：</p>
     *
     * <pre>{@code
     * {
     *   "tenantId": 1,
     *   "confirmToken": "abc123...",
     *   "operatorId": 1
     * }
     * }</pre>
     *
     * <p>低风险动作确认后立即执行业务 Service 并返回执行结果。
     * 高风险动作（requiresApproval=true）会返回 400，提示必须走人工审批。</p>
     *
     * @param id 待审批单 ID（path）。
     * @param request 请求 body，含 tenantId、confirmToken、operatorId。
     * @return 执行结果（SUCCEEDED 时含业务返回值，FAILED 时含 errorMessage）。
     */
    @PostMapping(value = "/{id}/confirm", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ExecuteActionResult confirm(@PathVariable("id") Long id,
                                       @Valid @RequestBody ConfirmActionRequest request) {
        // 第 1 步：从 path 读 pendingActionId，从 body 读 tenantId/confirmToken/operatorId。
        // path 变量是「操作对象」，body 是「安全上下文 + 单次令牌」。
        Long pendingActionId = id;
        Long tenantId = request.tenantId();
        String confirmToken = request.confirmToken();
        Long operatorId = request.operatorId();

        // 第 2 步：调用 Service 执行用户确认链路。
        // Service 内部会校验租户归属、状态、过期、高风险阻断、confirmToken 匹配，然后执行业务。
        // 业务执行委托给 BusinessActionExecutor（REQUIRES_NEW），失败也会落 FAILED。
        return businessActionService.confirmByUser(pendingActionId, tenantId, confirmToken, operatorId);
    }

    /**
     * 主管审批通过（高风险动作必须走这条）。
     *
     * <p>接口：http://localhost:18081/api/v1/cs/pending-actions/{id}/approve</p>
     *
     * <p>body：</p>
     *
     * <pre>{@code
     * {
     *   "tenantId": 1,
     *   "supervisorId": 1001,
     *   "comment": "金额符合退款政策，同意"
     * }
     * }</pre>
     *
     * <p>审批通过后立即执行业务 Service 并返回执行结果。
     * 本接口不需要 confirmToken（审批人身份由 supervisorId + 后续 RBAC 保证）。</p>
     *
     * @param id 待审批单 ID（path）。
     * @param request 请求 body，含 tenantId、supervisorId、comment。
     * @return 执行结果。
     */
    @PostMapping(value = "/{id}/approve", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ExecuteActionResult approve(@PathVariable("id") Long id,
                                       @Valid @RequestBody ApproveActionRequest request) {
        Long pendingActionId = id;
        return businessActionService.approveBySupervisor(
                pendingActionId,
                request.tenantId(),
                request.supervisorId(),
                request.comment()
        );
    }

    /**
     * 拒绝待审批动作（审批方驳回）。
     *
     * <p>接口：http://localhost:18081/api/v1/cs/pending-actions/{id}/reject</p>
     *
     * <p>body：</p>
     *
     * <pre>{@code
     * {
     *   "tenantId": 1,
     *   "operatorId": 1001,
     *   "reason": "用户订单已超出售后期"
     * }
     * }</pre>
     *
     * <p>拒绝后动作进入 REJECTED 终态，不再执行。</p>
     *
     * @param id 待审批单 ID（path）。
     * @param request 请求 body，含 tenantId、operatorId、reason。
     * @return 动作最终状态（REJECTED）。
     */
    @PostMapping(value = "/{id}/reject", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ExecuteActionResult reject(@PathVariable("id") Long id,
                                      @Valid @RequestBody RejectActionRequest request) {
        Long pendingActionId = id;
        // 这里把 HTTP 层的 operatorId 直接当作 SUPERVISOR 类型；阶段 5.6 暂不区分客服/主管权限。
        return businessActionService.reject(
                pendingActionId,
                request.tenantId(),
                request.operatorId(),
                BusinessActionExecutor.OPERATOR_TYPE_SUPERVISOR,
                request.reason()
        );
    }

    /**
     * 取消待审批动作（发起方撤回）。
     *
     * <p>接口：http://localhost:18081/api/v1/cs/pending-actions/{id}/cancel</p>
     *
     * <p>body：</p>
     *
     * <pre>{@code
     * {
     *   "tenantId": 1,
     *   "operatorId": 1,
     *   "reason": "用户改主意了"
     * }
     * }</pre>
     *
     * @param id 待审批单 ID（path）。
     * @param request 请求 body。
     * @return 动作最终状态（CANCELLED）。
     */
    @PostMapping(value = "/{id}/cancel", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ExecuteActionResult cancel(@PathVariable("id") Long id,
                                      @Valid @RequestBody CancelActionRequest request) {
        Long pendingActionId = id;
        return businessActionService.cancel(
                pendingActionId,
                request.tenantId(),
                request.operatorId(),
                request.reason()
        );
    }

    /**
     * 扫描并标记过期审批单。
     *
     * <p>接口：http://localhost:18081/api/v1/cs/pending-actions/expire-overdue?tenantId=1</p>
     *
     * <p>把所有 expires_at 已过期且仍 PENDING 的单批量置为 EXPIRED。
     * 阶段 5.6 先手动触发；后续可接入 {@code @Scheduled} 自动调度。</p>
     *
     * @param tenantId 租户 ID（query，必填）。
     * @return 被标记过期的审批单数量。
     */
    @PostMapping("/expire-overdue")
    public Map<String, Integer> expireOverdue(@RequestParam("tenantId") Long tenantId) {
        int count = businessActionService.expireOverdue(tenantId);
        return Map.of("expiredCount", count);
    }
}
