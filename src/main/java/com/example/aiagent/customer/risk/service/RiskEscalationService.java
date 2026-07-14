package com.example.aiagent.customer.risk.service;

import com.example.aiagent.customer.risk.dto.RiskEscalationActionRequest;
import com.example.aiagent.customer.risk.dto.RiskEscalationActionResponse;
import com.example.aiagent.customer.risk.entity.CsComplaintCaseEntity;
import com.example.aiagent.customer.risk.entity.CsRiskEscalationEntity;
import com.example.aiagent.customer.risk.mapper.CsComplaintCaseMapper;
import com.example.aiagent.customer.risk.mapper.CsRiskEscalationMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.Locale;

/**
 * 风险升级工作流服务（阶段 7）。
 *
 * <p>负责创建和管理风险升级记录。当风险检测识别到 HIGH/CRITICAL 时自动创建升级记录（OPEN 状态），
 * 主管通过 {@link #processAction} accept/resolve/cancel。</p>
 *
 * <p>联动设计：主管 RESOLVE 升级时，自动把关联的 complaint_case 推进到 RESOLVED；
 * 主管 CANCEL 时，complaint_case 保持原状态（可能是 OPEN，等待其他处理）。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class RiskEscalationService {

    private static final String STATUS_OPEN = "OPEN";
    private static final String STATUS_ACCEPTED = "ACCEPTED";
    private static final String STATUS_RESOLVED = "RESOLVED";
    private static final String STATUS_CANCELLED = "CANCELLED";
    private static final String COMPLAINT_RESOLVED = "RESOLVED";
    private static final String COMPLAINT_ESCALATED = "ESCALATED";

    private final CsRiskEscalationMapper escalationMapper;
    private final CsComplaintCaseMapper complaintCaseMapper;

    /**
     * 自动创建风险升级记录。
     *
     * <p>调用时机：{@link RiskAssessmentService} 在风险等级 HIGH/CRITICAL 时调用。
     * escalationLevel 按 riskLevel 决定：CRITICAL→MANAGER，HIGH→SUPERVISOR。</p>
     */
    @Transactional
    public CsRiskEscalationEntity createEscalation(Long tenantId, Long riskEventId, Long complaintCaseId,
                                                    Long ticketId, String riskLevel, String reason) {
        LocalDateTime now = LocalDateTime.now();
        CsRiskEscalationEntity entity = new CsRiskEscalationEntity();
        entity.setTenantId(tenantId);
        entity.setRiskEventId(riskEventId);
        entity.setComplaintId(complaintCaseId);
        entity.setTicketId(ticketId);
        // CRITICAL → MANAGER，HIGH → SUPERVISOR。
        entity.setEscalationLevel("CRITICAL".equals(riskLevel) ? "MANAGER" : "SUPERVISOR");
        entity.setEscalationStatus(STATUS_OPEN);
        entity.setEscalationReason(reason);
        entity.setCreatedAt(now);
        entity.setUpdatedAt(now);
        escalationMapper.insert(entity);
        return entity;
    }

    /**
     * 主管处理风险升级（accept/resolve/cancel）。
     *
     * <p>调用时机：主管在客服工作台点击「接受」「解决」「取消」。
     * accept → ACCEPTED（开始处理），resolve → RESOLVED + 联动 complaint_case 推进，
     * cancel → CANCELLED（升级被取消）。</p>
     */
    @Transactional
    public RiskEscalationActionResponse processAction(RiskEscalationActionRequest request) {
        CsRiskEscalationEntity escalation = escalationMapper.selectById(request.escalationId());
        if (escalation == null || !request.tenantId().equals(escalation.getTenantId())) {
            throw new IllegalArgumentException("升级记录不存在或不属于当前租户 escalationId=" + request.escalationId());
        }

        String action = request.action().trim().toUpperCase(Locale.ROOT);
        String newEscalationStatus = switch (action) {
            case "ACCEPT" -> STATUS_ACCEPTED;
            case "RESOLVE" -> STATUS_RESOLVED;
            case "CANCEL" -> STATUS_CANCELLED;
            default -> throw new IllegalArgumentException("action 必须是 ACCEPT/RESOLVE/CANCEL，实际=" + action);
        };

        LocalDateTime now = LocalDateTime.now();
        escalation.setEscalationStatus(newEscalationStatus);
        escalation.setEscalatedTo(request.supervisorId());
        if (STATUS_RESOLVED.equals(newEscalationStatus) || STATUS_CANCELLED.equals(newEscalationStatus)) {
            escalation.setResolvedAt(now);
        }
        escalation.setUpdatedAt(now);
        escalationMapper.updateById(escalation);

        // 联动推进 complaint_case。
        String complaintCaseStatus = null;
        if (escalation.getComplaintId() != null) {
            CsComplaintCaseEntity complaint = complaintCaseMapper.selectById(escalation.getComplaintId());
            if (complaint != null) {
                if (STATUS_ACCEPTED.equals(newEscalationStatus)) {
                    complaintCaseStatus = COMPLAINT_ESCALATED;
                    complaint.setComplaintStatus(COMPLAINT_ESCALATED);
                    complaint.setEscalatedTo(request.supervisorId());
                    complaint.setEscalatedAt(now);
                } else if (STATUS_RESOLVED.equals(newEscalationStatus)) {
                    complaintCaseStatus = COMPLAINT_RESOLVED;
                    complaint.setComplaintStatus(COMPLAINT_RESOLVED);
                    complaint.setResolutionSummary(request.comment());
                    complaint.setResolvedAt(now);
                }
                complaint.setUpdatedAt(now);
                complaintCaseMapper.updateById(complaint);
            }
        }

        String message = switch (newEscalationStatus) {
            case STATUS_ACCEPTED -> "升级已接受，开始处理";
            case STATUS_RESOLVED -> "升级已解决，投诉案件已联动推进";
            case STATUS_CANCELLED -> "升级已取消";
            default -> "操作完成";
        };
        return new RiskEscalationActionResponse(request.escalationId(), newEscalationStatus, complaintCaseStatus, message);
    }
}
