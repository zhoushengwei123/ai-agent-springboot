package com.example.aiagent.customer.risk.service;

import com.example.aiagent.customer.risk.entity.CsComplaintCaseEntity;
import com.example.aiagent.customer.risk.mapper.CsComplaintCaseMapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 投诉案件管理服务（阶段 7）。
 *
 * <p>负责投诉案件的创建和状态推进。当风险检测识别到 HIGH/CRITICAL 风险时，
 * {@link RiskAssessmentService} 调用本服务自动创建投诉案件（OPEN 状态）。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ComplaintCaseService {

    private static final String STATUS_OPEN = "OPEN";
    private static final String STATUS_INVESTIGATING = "INVESTIGATING";
    private static final String STATUS_ESCALATED = "ESCALATED";
    private static final String STATUS_RESOLVED = "RESOLVED";
    private static final String STATUS_CLOSED = "CLOSED";
    private static final DateTimeFormatter BUSINESS_NO_FORMATTER = DateTimeFormatter.ofPattern("yyyyMMddHHmmssSSS");

    private final CsComplaintCaseMapper complaintCaseMapper;
    private final ObjectMapper objectMapper;

    /**
     * 从高风险会话/工单自动创建投诉案件。
     *
     * <p>调用时机：{@link RiskAssessmentService} 在风险等级 HIGH/CRITICAL 时调用。
     * 自动推断 complaintType（从 riskType 映射）和 complaintChannel（默认 CHAT）。</p>
     */
    @Transactional
    public CsComplaintCaseEntity openComplaintCase(Long tenantId, Long customerId, Long conversationId,
                                                    Long ticketId, String riskLevel, String riskType,
                                                    String complaintSummary) {
        LocalDateTime now = LocalDateTime.now();
        CsComplaintCaseEntity entity = new CsComplaintCaseEntity();
        entity.setTenantId(tenantId);
        entity.setComplaintNo("CP-" + tenantId + "-" + BUSINESS_NO_FORMATTER.format(now));
        entity.setCustomerId(customerId);
        entity.setConversationId(conversationId);
        entity.setTicketId(ticketId);
        entity.setComplaintChannel("CHAT");
        entity.setComplaintType(mapRiskTypeToComplaintType(riskType));
        entity.setComplaintStatus(STATUS_OPEN);
        entity.setRiskLevel(riskLevel);
        entity.setComplaintSummary(complaintSummary);
        entity.setMetadata(toJson(Map.of("source", "stage-7-risk-assessment", "riskType", riskType)));
        entity.setCreatedAt(now);
        entity.setUpdatedAt(now);
        complaintCaseMapper.insert(entity);
        return entity;
    }

    /**
     * 推进投诉案件状态。
     *
     * <p>调用时机：主管处理升级时联动推进。</p>
     */
    @Transactional
    public void updateStatus(Long complaintCaseId, String status, String resolutionSummary) {
        CsComplaintCaseEntity entity = complaintCaseMapper.selectById(complaintCaseId);
        if (entity == null) {
            return;
        }
        entity.setComplaintStatus(status);
        if (hasText(resolutionSummary)) {
            entity.setResolutionSummary(resolutionSummary);
        }
        if (STATUS_RESOLVED.equals(status) || STATUS_CLOSED.equals(status)) {
            entity.setResolvedAt(LocalDateTime.now());
        }
        entity.setUpdatedAt(LocalDateTime.now());
        complaintCaseMapper.updateById(entity);
    }

    /**
     * 把 riskType 映射到 complaintType。
     */
    private String mapRiskTypeToComplaintType(String riskType) {
        if (riskType == null) {
            return "SERVICE";
        }
        return switch (riskType) {
            case "REGULATORY" -> "REGULATORY";
            case "LEGAL_THREAT" -> "LEGAL_THREAT";
            case "ABUSE" -> "SERVICE";
            default -> "SERVICE";
        };
    }

    private boolean hasText(String s) {
        return s != null && !s.trim().isEmpty();
    }

    private String toJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception e) {
            return "{}";
        }
    }
}
