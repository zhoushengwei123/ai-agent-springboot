package com.example.aiagent.customer.risk.controller;

import com.example.aiagent.customer.risk.dto.ComplaintCaseResponse;
import com.example.aiagent.customer.risk.dto.RiskAssessRequest;
import com.example.aiagent.customer.risk.dto.RiskAssessmentResponse;
import com.example.aiagent.customer.risk.dto.RiskEscalationActionRequest;
import com.example.aiagent.customer.risk.dto.RiskEscalationActionResponse;
import com.example.aiagent.customer.risk.dto.RiskEventResponse;
import com.example.aiagent.customer.risk.service.RiskAssessmentService;
import com.example.aiagent.customer.risk.service.RiskEscalationService;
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

/**
 * 阶段 7 投诉与舆情升级 HTTP 入口。
 *
 * <p>这个 Controller 对外暴露 {@code /api/v1/cs/risk/**}，
 * 提供风险判断、风险事件查询、投诉案件查看、主管升级处理 4 类接口。</p>
 *
 * <p>和前面阶段的关系：
 * 阶段 5.7 的 AgentGraph 在 TicketEscalation 节点会内部调用 {@link RiskAssessmentService} 自动落 risk_event；
 * 本 Controller 提供的是手动入口（调试、主管工作台查询和处理）。</p>
 */
@RestController
@RequiredArgsConstructor
@RequestMapping(value = "/api/v1/cs/risk", produces = MediaType.APPLICATION_JSON_VALUE + ";charset=UTF-8")
public class RiskController {

    private final RiskAssessmentService riskAssessmentService;
    private final RiskEscalationService riskEscalationService;

    /**
     * 手动触发风险判断（规则+LLM 两层）。
     *
     * <p>接口：http://localhost:18081/api/v1/cs/risk/assess</p>
     *
     * <p>body：</p>
     * <pre>{@code
     * {
     *   "tenantId": 1,
     *   "messageText": "我要投诉到 12315 和消协",
     *   "conversationId": 100,
     *   "ticketId": 50
     * }
     * }</pre>
     */
    @PostMapping(value = "/assess", consumes = MediaType.APPLICATION_JSON_VALUE)
    public RiskAssessmentResponse assess(@Valid @RequestBody RiskAssessRequest request) {
        // Service 内部会跑规则检测 → LLM 补充 → 落 risk_event → 高风险时创建 complaint + escalation。
        return riskAssessmentService.assessRisk(request);
    }

    /**
     * 查看风险事件列表。
     *
     * <p>接口：http://localhost:18081/api/v1/cs/risk/events?tenantId=1&conversationId=100</p>
     *
     * <p>body：无</p>
     */
    @GetMapping("/events")
    public List<RiskEventResponse> listEvents(@RequestParam("tenantId") Long tenantId,
                                              @RequestParam(value = "conversationId", required = false) Long conversationId) {
        return riskAssessmentService.listRiskEvents(tenantId, conversationId);
    }

    /**
     * 查看投诉案件详情。
     *
     * <p>接口：http://localhost:18081/api/v1/cs/risk/complaints/{id}?tenantId=1</p>
     *
     * <p>body：无</p>
     */
    @GetMapping("/complaints/{id}")
    public ComplaintCaseResponse getComplaint(@PathVariable("id") Long id,
                                              @RequestParam("tenantId") Long tenantId) {
        return riskAssessmentService.getComplaintCase(id, tenantId);
    }

    /**
     * 主管处理风险升级（accept/resolve/cancel）。
     *
     * <p>接口：http://localhost:18081/api/v1/cs/risk/escalations/{id}/action</p>
     *
     * <p>body：</p>
     * <pre>{@code
     * {
     *   "escalationId": 200,
     *   "tenantId": 1,
     *   "supervisorId": 1,
     *   "action": "RESOLVE",
     *   "comment": "已联系客户并退款"
     * }
     * }</pre>
     */
    @PostMapping(value = "/escalations/{id}/action", consumes = MediaType.APPLICATION_JSON_VALUE)
    public RiskEscalationActionResponse processEscalationAction(@PathVariable("id") Long id,
                                                                @Valid @RequestBody RiskEscalationActionRequest request) {
        // 路径变量 id 是冗余的（body 里也有 escalationId），但保留 REST 风格。
        // 如果 body 和 path 不一致，以 body 为准。
        return riskEscalationService.processAction(request);
    }
}
