package com.example.aiagent.customer.risk.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.example.aiagent.customer.intent.IntentAnalysisResponse;
import com.example.aiagent.customer.intent.IntentAnalysisService;
import com.example.aiagent.customer.risk.dto.ComplaintCaseResponse;
import com.example.aiagent.customer.risk.dto.RiskAssessRequest;
import com.example.aiagent.customer.risk.dto.RiskAssessmentResponse;
import com.example.aiagent.customer.risk.dto.RiskEventResponse;
import com.example.aiagent.customer.risk.entity.CsComplaintCaseEntity;
import com.example.aiagent.customer.risk.entity.CsRiskEventEntity;
import com.example.aiagent.customer.risk.entity.CsRiskRuleEntity;
import com.example.aiagent.customer.risk.mapper.CsComplaintCaseMapper;
import com.example.aiagent.customer.risk.mapper.CsRiskEventMapper;
import com.example.aiagent.customer.risk.mapper.CsRiskRuleMapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 风险评估核心服务（阶段 7）。
 *
 * <p>这个类是阶段 7 的「大脑」，实现<b>规则+LLM 两层风险判断</b>：</p>
 *
 * <pre>
 * 用户消息
 *   ↓
 * 第 1 层：规则检测（IntentAnalysisService，已有）
 *   - 关键词匹配 + cs_risk_rule 表补充规则
 *   - 命中 HIGH/CRITICAL → riskSource=RULE
 *   ↓ 规则未检出 HIGH/CRITICAL？
 * 第 2 层：LLM 语义补充（LlmRiskAssessor，新增）
 *   - 判断 paraphrased threat（变体表达）
 *   - 命中 HIGH/CRITICAL → riskSource=LLM
 *   ↓
 * 落 cs_risk_event（标注 risk_source）
 * HIGH/CRITICAL → 创建 complaint_case + risk_escalation
 * </pre>
 *
 * <p>设计原则：
 * <ul>
 *   <li>规则优先（更快更稳），LLM 补充语义盲区。</li>
 *   <li>LLM 只在规则未检出时才调（省 token）。</li>
 *   <li>LLM 失败降级为 NONE（不阻塞主流程）。</li>
 *   <li>两层结果都落 cs_risk_event（审计完整）。</li>
 * </ul>
 * </p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class RiskAssessmentService {

    private static final String RISK_NONE = "NONE";
    private static final String RISK_HIGH = "HIGH";
    private static final String RISK_CRITICAL = "CRITICAL";

    private static final String SOURCE_RULE = "RULE";
    private static final String SOURCE_LLM = "LLM";

    private static final String HANDLED_OPEN = "OPEN";
    private static final String HANDLED_ESCALATED = "ESCALATED";

    private final IntentAnalysisService intentAnalysisService;
    private final LlmRiskAssessor llmRiskAssessor;
    private final ComplaintCaseService complaintCaseService;
    private final RiskEscalationService riskEscalationService;
    private final CsRiskEventMapper riskEventMapper;
    private final CsRiskRuleMapper riskRuleMapper;
    private final CsComplaintCaseMapper complaintCaseMapper;
    private final ObjectMapper objectMapper;

    /**
     * 执行规则+LLM 两层风险判断。
     *
     * <p>调用时机：
     * <ul>
     *   <li>AgentGraph 的 TicketEscalation 节点在转人工时调用。</li>
     *   <li>前端通过 /api/v1/cs/risk/assess 手动触发。</li>
     * </ul>
     * 返回值含最终风险等级、来源、落库的 riskEventId，以及高风险时自动创建的 complaintCaseId 和 escalationId。</p>
     */
    @Transactional
    public RiskAssessmentResponse assessRisk(RiskAssessRequest request) {
        // 第 1 层：规则检测（复用已有 IntentAnalysisService）。
        IntentAnalysisResponse ruleResult = intentAnalysisService.analyzeText(request.tenantId(), request.messageText());
        // 补充 cs_risk_rule 表的租户规则（在 RuleBasedIntentRouter 硬编码之外额外匹配）。
        List<String> extraMatchedKeywords = matchDbRiskRules(request.tenantId(), request.messageText());

        String ruleRiskLevel = ruleResult.riskLevel();
        List<String> allMatchedKeywords = new ArrayList<>(ruleResult.matchedKeywords());
        allMatchedKeywords.addAll(extraMatchedKeywords);

        // 判断规则层是否已检出高风险。
        boolean ruleHitHigh = RISK_HIGH.equals(ruleRiskLevel) || RISK_CRITICAL.equals(ruleRiskLevel);

        // 第 2 层：LLM 语义补充（仅当规则未检出 HIGH/CRITICAL 时才调）。
        LlmRiskAssessor.LlmRiskResult llmResult = LlmRiskAssessor.LlmRiskResult.none();
        if (!ruleHitHigh) {
            llmResult = llmRiskAssessor.assess(request.messageText());
        }

        // 综合两层结果，决定最终风险等级和来源。
        String finalRiskLevel;
        String finalRiskSource;
        String finalRiskType;
        String llmReason = null;

        if (ruleHitHigh) {
            finalRiskLevel = ruleRiskLevel;
            finalRiskSource = SOURCE_RULE;
            finalRiskType = inferRiskType(allMatchedKeywords);
        } else if (llmResult.hasRisk()) {
            finalRiskLevel = llmResult.riskLevel();
            finalRiskSource = SOURCE_LLM;
            finalRiskType = llmResult.riskType();
            llmReason = llmResult.reason();
        } else {
            finalRiskLevel = RISK_NONE;
            finalRiskSource = SOURCE_RULE;
            finalRiskType = RISK_NONE;
        }

        boolean shouldEscalate = RISK_HIGH.equals(finalRiskLevel) || RISK_CRITICAL.equals(finalRiskLevel);

        // 落 cs_risk_event（审计核心）。
        CsRiskEventEntity riskEvent = recordRiskEvent(
                request.tenantId(), request.conversationId(), request.ticketId(),
                finalRiskType, finalRiskLevel, finalRiskSource,
                buildRiskSummary(request.messageText(), allMatchedKeywords, llmReason),
                buildRiskPayload(allMatchedKeywords, llmReason, ruleResult)
        );

        // 高风险 → 自动创建 complaint_case + risk_escalation。
        Long complaintCaseId = null;
        Long escalationId = null;
        if (shouldEscalate) {
            CsComplaintCaseEntity complaint = complaintCaseService.openComplaintCase(
                    request.tenantId(), null, request.conversationId(), request.ticketId(),
                    finalRiskLevel, finalRiskType,
                    "风险来源=" + finalRiskSource + "，用户消息=" + truncate(request.messageText(), 100));
            complaintCaseId = complaint.getId();

            var escalation = riskEscalationService.createEscalation(
                    request.tenantId(), riskEvent.getId(), complaintCaseId, request.ticketId(),
                    finalRiskLevel, "风险等级=" + finalRiskLevel + "，来源=" + finalRiskSource);
            escalationId = escalation.getId();

            // 更新 risk_event 状态为 ESCALATED。
            riskEvent.setHandledStatus(HANDLED_ESCALATED);
            riskEvent.setUpdatedAt(LocalDateTime.now());
            riskEventMapper.updateById(riskEvent);
        }

        return new RiskAssessmentResponse(
                finalRiskLevel, finalRiskSource, finalRiskType,
                allMatchedKeywords, llmReason, shouldEscalate,
                riskEvent.getId(), complaintCaseId, escalationId
        );
    }

    /**
     * 查询租户的风险事件列表。
     */
    public List<RiskEventResponse> listRiskEvents(Long tenantId, Long conversationId) {
        LambdaQueryWrapper<CsRiskEventEntity> wrapper = new LambdaQueryWrapper<CsRiskEventEntity>()
                .eq(CsRiskEventEntity::getTenantId, tenantId)
                .orderByDesc(CsRiskEventEntity::getId);
        if (conversationId != null) {
            wrapper.eq(CsRiskEventEntity::getConversationId, conversationId);
        }
        return riskEventMapper.selectList(wrapper).stream()
                .map(e -> new RiskEventResponse(
                        e.getId(), e.getRiskType(), e.getRiskLevel(), e.getRiskSource(),
                        e.getRiskSummary(), e.getHandledStatus(),
                        e.getConversationId(), e.getTicketId(),
                        e.getCreatedAt() == null ? null : e.getCreatedAt().toString()
                ))
                .toList();
    }

    /**
     * 查询投诉案件详情。
     */
    public ComplaintCaseResponse getComplaintCase(Long complaintCaseId, Long tenantId) {
        CsComplaintCaseEntity entity = complaintCaseMapper.selectOne(new LambdaQueryWrapper<CsComplaintCaseEntity>()
                .eq(CsComplaintCaseEntity::getId, complaintCaseId)
                .eq(CsComplaintCaseEntity::getTenantId, tenantId));
        if (entity == null) {
            throw new IllegalArgumentException("投诉案件不存在或不属于当前租户 complaintCaseId=" + complaintCaseId);
        }
        return new ComplaintCaseResponse(
                entity.getId(), entity.getComplaintNo(), entity.getComplaintChannel(),
                entity.getComplaintType(), entity.getComplaintStatus(), entity.getRiskLevel(),
                entity.getComplaintSummary(), entity.getResolutionSummary(),
                entity.getTicketId(),
                entity.getCreatedAt() == null ? null : entity.getCreatedAt().toString()
        );
    }

    // ============================================================
    // 内部方法
    // ============================================================

    /**
     * 加载 cs_risk_rule 表的 ACTIVE 规则，补充匹配硬编码关键词之外的变体。
     */
    private List<String> matchDbRiskRules(Long tenantId, String messageText) {
        if (!StringUtils.hasText(messageText)) {
            return List.of();
        }
        List<CsRiskRuleEntity> rules = riskRuleMapper.selectList(new LambdaQueryWrapper<CsRiskRuleEntity>()
                .eq(CsRiskRuleEntity::getTenantId, tenantId)
                .eq(CsRiskRuleEntity::getRuleStatus, "ACTIVE"));
        List<String> matched = new ArrayList<>();
        String lowerText = messageText.toLowerCase(Locale.ROOT);
        for (CsRiskRuleEntity rule : rules) {
            if (!StringUtils.hasText(rule.getMatchPattern())) {
                continue;
            }
            // matchPattern 是管道分隔的关键词（如 "12345|消协|市场监管"）。
            String[] keywords = rule.getMatchPattern().split("\\|");
            for (String keyword : keywords) {
                String trimmed = keyword.trim();
                if (StringUtils.hasText(trimmed) && lowerText.contains(trimmed.toLowerCase(Locale.ROOT))) {
                    matched.add(trimmed);
                }
            }
        }
        return matched;
    }

    /**
     * 从匹配的关键词推断风险类型。
     */
    private String inferRiskType(List<String> matchedKeywords) {
        if (matchedKeywords.isEmpty()) {
            return "COMPLAINT";
        }
        String combined = String.join(",", matchedKeywords);
        if (combined.contains("监管") || combined.contains("12315") || combined.contains("消协") || combined.contains("315")) {
            return "REGULATORY";
        }
        if (combined.contains("律师") || combined.contains("起诉") || combined.contains("法院")) {
            return "LEGAL_THREAT";
        }
        if (combined.contains("曝光") || combined.contains("微博") || combined.contains("媒体")) {
            return "COMPLAINT";
        }
        if (combined.contains("骗子") || combined.contains("诈骗") || combined.contains("骗钱")) {
            return "COMPLAINT";
        }
        return "COMPLAINT";
    }

    /**
     * 落 cs_risk_event。
     */
    private CsRiskEventEntity recordRiskEvent(Long tenantId, Long conversationId, Long ticketId,
                                               String riskType, String riskLevel, String riskSource,
                                               String riskSummary, String riskPayload) {
        LocalDateTime now = LocalDateTime.now();
        CsRiskEventEntity entity = new CsRiskEventEntity();
        entity.setTenantId(tenantId);
        entity.setConversationId(conversationId);
        entity.setTicketId(ticketId);
        entity.setRiskType(riskType);
        entity.setRiskLevel(riskLevel);
        entity.setRiskSource(riskSource);
        entity.setRiskSummary(riskSummary);
        entity.setRiskPayload(riskPayload);
        entity.setHandledStatus(HANDLED_OPEN);
        entity.setCreatedAt(now);
        entity.setUpdatedAt(now);
        riskEventMapper.insert(entity);
        return entity;
    }

    private String buildRiskSummary(String messageText, List<String> matchedKeywords, String llmReason) {
        StringBuilder sb = new StringBuilder();
        sb.append("用户消息：").append(truncate(messageText, 80));
        if (!matchedKeywords.isEmpty()) {
            sb.append("；命中关键词：").append(String.join(",", matchedKeywords));
        }
        if (StringUtils.hasText(llmReason)) {
            sb.append("；LLM 判断：").append(llmReason);
        }
        return sb.toString();
    }

    private String buildRiskPayload(List<String> matchedKeywords, String llmReason,
                                     IntentAnalysisResponse ruleResult) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("matchedKeywords", matchedKeywords);
        payload.put("llmReason", llmReason);
        payload.put("ruleIntentCode", ruleResult.intentCode());
        payload.put("ruleSentiment", ruleResult.sentiment());
        return toJson(payload);
    }

    private String truncate(String text, int maxLen) {
        if (text == null) {
            return "";
        }
        return text.length() > maxLen ? text.substring(0, maxLen) + "..." : text;
    }

    private String toJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception e) {
            return "{}";
        }
    }
}
