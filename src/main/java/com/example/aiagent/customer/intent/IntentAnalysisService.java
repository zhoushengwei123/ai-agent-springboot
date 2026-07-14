package com.example.aiagent.customer.intent;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.example.aiagent.customer.entity.CsConversationEntity;
import com.example.aiagent.customer.entity.CsMessageEntity;
import com.example.aiagent.customer.entity.CsTicketEntity;
import com.example.aiagent.customer.mapper.CsConversationMapper;
import com.example.aiagent.customer.mapper.CsMessageMapper;
import com.example.aiagent.customer.mapper.CsTenantMapper;
import com.example.aiagent.customer.mapper.CsTicketMapper;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 客服意图识别应用服务。
 *
 * <p>这个类负责阶段 2 / 12.5 的“分析 + 写回”闭环：
 * 可以直接分析一段文本，也可以根据已入库的 {@code cs_message} 执行分析，并把结果写回
 * {@code cs_message.intent_code/risk_level/metadata}、{@code cs_conversation.current_intent/sentiment/risk_level/metadata}，
 * 如果会话已经有关联工单，还会同步更新工单的类型、风险、情绪和升级标记。</p>
 *
 * <p>它不负责创建会话、不负责追加消息、不负责真正分配队列。
 * 创建和追加仍由 {@code CustomerFoundationService} 负责；工单分配会在后续“工单自动分流”阶段继续做。
 * 这样设计可以避免把“基础数据写入”和“分类路由策略”混在一个 Service 中。</p>
 */
@Service
@RequiredArgsConstructor
public class IntentAnalysisService {

    private static final String OPEN_STATUS = "OPEN";
    private static final String ASSIGNED_STATUS = "ASSIGNED";
    private static final String PENDING_CUSTOMER_STATUS = "PENDING_CUSTOMER";
    private static final String PENDING_INTERNAL_STATUS = "PENDING_INTERNAL";
    private static final String EMPTY_JSON = "{}";

    private final IntentRouter intentRouter;
    private final CsTenantMapper tenantMapper;
    private final CsMessageMapper messageMapper;
    private final CsConversationMapper conversationMapper;
    private final CsTicketMapper ticketMapper;
    private final ObjectMapper objectMapper;

    /**
     * 直接分析一段文本，不写数据库。
     *
     * <p>调用时机：Apifox 调试规则、前端想提前预判用户输入分类时调用。
     * tenantId 表示租户边界；messageText 表示待分析文本。
     * 返回值是意图、业务类型、情绪、风险和路由建议。
     * 副作用：无，只做内存规则识别。</p>
     */
    @Transactional(readOnly = true)
    public IntentAnalysisResponse analyzeText(Long tenantId, String messageText) {
        requireTenantExists(tenantId);
        return intentRouter.analyze(tenantId, messageText);
    }

    /**
     * 分析一条已入库消息，并把结果写回消息、会话和关联工单。
     *
     * <p>调用时机：客户消息入库后自动调用，或 Apifox 根据 messageId 手动补跑分析时调用。
     * tenantId 表示当前租户；messageId 表示 {@code cs_message.id}。
     * 返回值包含消息 ID、会话 ID 和分析结果。
     * 关键副作用：会更新 {@code cs_message}、{@code cs_conversation}，并在存在关联工单时更新 {@code cs_ticket}。</p>
     */
    @Transactional
    public AnalyzeMessageResponse analyzeMessageAndPersist(Long tenantId, Long messageId) {
        requireTenantExists(tenantId);
        CsMessageEntity message = requireMessageInTenant(tenantId, messageId);
        CsConversationEntity conversation = requireConversationInTenant(tenantId, message.getConversationId());

        // 第 1 步：先对消息文本做规则识别。
        // 这里不直接查工单，因为意图分析只依赖消息文本；工单只是后续被写回的下游状态。
        IntentAnalysisResponse result = intentRouter.analyze(tenantId, message.getContentText());

        // 第 2 步：写回消息级结果。
        // 消息表保存“当时这条消息被判断为什么”，后续质检、回放、训练样本都依赖这个事实记录。
        message.setIntentCode(result.intentCode());
        message.setRiskLevel(result.riskLevel());
        message.setMetadata(buildAnalysisMetadata(result));
        messageMapper.updateById(message);

        // 第 3 步：写回会话级聚合状态。
        // 会话列表和客服工作台通常看当前主意图、当前情绪、当前风险，所以不能只更新消息表。
        conversation.setCurrentIntent(result.intentCode());
        conversation.setSentiment(result.sentiment());
        conversation.setRiskLevel(result.riskLevel());
        conversation.setMetadata(buildAnalysisMetadata(result));
        conversation.setUpdatedAt(LocalDateTime.now());
        conversationMapper.updateById(conversation);

        // 第 4 步：如果当前会话已有未关闭工单，同步更新工单分类和风险。
        // 阶段 2 不创建工单，只同步已有工单；真正的自动建单和分流留给阶段 3/工单自动分流阶段。
        updateOpenTicketIfExists(tenantId, conversation.getId(), result);

        return new AnalyzeMessageResponse(
                tenantId,
                message.getId(),
                conversation.getId(),
                result
        );
    }

    /**
     * 校验租户是否存在。
     *
     * <p>tenantId 表示调用方声明的租户边界。
     * 返回值无业务使用，只要租户不存在就抛出异常。
     * 副作用：无，只读查询；这一步是所有分析接口的入口保护。</p>
     */
    private void requireTenantExists(Long tenantId) {
        if (tenantId == null) {
            throw new IllegalArgumentException("tenantId 不能为空");
        }
        if (tenantMapper.selectById(tenantId) == null) {
            throw new IllegalArgumentException("租户不存在 tenantId=" + tenantId);
        }
    }

    /**
     * 校验消息是否存在且属于当前租户。
     *
     * <p>tenantId 表示当前租户；messageId 表示待分析消息主键。
     * 返回值是通过校验的消息实体。
     * 副作用：无；如果消息不属于当前租户，会直接抛 400，防止跨租户分析和写回。</p>
     */
    private CsMessageEntity requireMessageInTenant(Long tenantId, Long messageId) {
        if (messageId == null) {
            throw new IllegalArgumentException("messageId 不能为空");
        }
        CsMessageEntity message = messageMapper.selectById(messageId);
        if (message == null || !tenantId.equals(message.getTenantId())) {
            throw new IllegalArgumentException("消息不存在或不属于当前租户 messageId=" + messageId);
        }
        return message;
    }

    /**
     * 校验会话是否存在且属于当前租户。
     *
     * <p>tenantId 表示当前租户；conversationId 来自消息记录。
     * 返回值是通过校验的会话实体。
     * 副作用：无；这一步能防止脏数据导致消息和会话跨租户关联。</p>
     */
    private CsConversationEntity requireConversationInTenant(Long tenantId, Long conversationId) {
        CsConversationEntity conversation = conversationMapper.selectById(conversationId);
        if (conversation == null || !tenantId.equals(conversation.getTenantId())) {
            throw new IllegalArgumentException("会话不存在或不属于当前租户 conversationId=" + conversationId);
        }
        return conversation;
    }

    /**
     * 同步更新当前会话下的未关闭工单。
     *
     * <p>tenantId 表示当前租户；conversationId 表示会话主键；result 表示意图识别结果。
     * 返回值无。
     * 关键副作用：如果存在 OPEN/ASSIGNED/PENDING 状态工单，会更新 ticket_type、risk_level、sentiment、escalated、metadata。</p>
     */
    private void updateOpenTicketIfExists(Long tenantId, Long conversationId, IntentAnalysisResponse result) {
        LambdaQueryWrapper<CsTicketEntity> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(CsTicketEntity::getTenantId, tenantId);
        wrapper.eq(CsTicketEntity::getConversationId, conversationId);
        wrapper.in(CsTicketEntity::getTicketStatus, OPEN_STATUS, ASSIGNED_STATUS, PENDING_CUSTOMER_STATUS, PENDING_INTERNAL_STATUS);
        wrapper.orderByDesc(CsTicketEntity::getId);
        wrapper.last("LIMIT 1");

        CsTicketEntity ticket = ticketMapper.selectOne(wrapper);
        if (ticket == null) {
            return;
        }

        ticket.setTicketType(result.intentCode());
        ticket.setRiskLevel(result.riskLevel());
        ticket.setSentiment(result.sentiment());
        ticket.setEscalated(result.shouldEscalate());
        ticket.setMetadata(buildAnalysisMetadata(result));
        ticket.setUpdatedAt(LocalDateTime.now());
        ticketMapper.updateById(ticket);
    }

    /**
     * 将分析结果序列化为 JSONB 字段内容。
     *
     * <p>result 表示本次意图识别结果。
     * 返回值是可写入 PostgreSQL JSONB 字段的 JSON 字符串。
     * 副作用：无；如果序列化失败返回空 JSON，避免因为 metadata 失败影响主状态写回。</p>
     */
    private String buildAnalysisMetadata(IntentAnalysisResponse result) {
        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("intentAnalysis", result);
        metadata.put("analyzedAt", LocalDateTime.now().toString());
        // 第 3 步：写入分析版本。
        // 阶段 12.5 起，底层已经从“纯规则”升级为“规则优先 + LLM 语义补充”；
        // 把版本写进 metadata，后续排查线上误判时才能区分是旧规则阶段还是 Hybrid 阶段的结果。
        metadata.put("analysisVersion", "stage-12.5-hybrid-v1");

        try {
            return objectMapper.writeValueAsString(metadata);
        } catch (JsonProcessingException exception) {
            return EMPTY_JSON;
        }
    }
}
