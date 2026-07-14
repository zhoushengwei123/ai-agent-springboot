package com.example.aiagent.customer.ticket.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.example.aiagent.customer.dto.CsTicketResponse;
import com.example.aiagent.customer.entity.CsTenantEntity;
import com.example.aiagent.customer.entity.CsTicketEntity;
import com.example.aiagent.customer.mapper.CsTenantMapper;
import com.example.aiagent.customer.mapper.CsTicketMapper;
import com.example.aiagent.customer.ticket.dto.TicketAssignmentResponse;
import com.example.aiagent.customer.ticket.dto.TicketBatchRouteRequest;
import com.example.aiagent.customer.ticket.dto.TicketBatchRouteResponse;
import com.example.aiagent.customer.ticket.dto.TicketDetailResponse;
import com.example.aiagent.customer.ticket.dto.TicketEventResponse;
import com.example.aiagent.customer.ticket.dto.TicketRouteRequest;
import com.example.aiagent.customer.ticket.dto.TicketRouteResponse;
import com.example.aiagent.customer.ticket.dto.TicketSlaResponse;
import com.example.aiagent.customer.ticket.entity.CsSupportQueueEntity;
import com.example.aiagent.customer.ticket.entity.CsTicketAssignmentEntity;
import com.example.aiagent.customer.ticket.entity.CsTicketEventEntity;
import com.example.aiagent.customer.ticket.entity.CsTicketRoutingLogEntity;
import com.example.aiagent.customer.ticket.entity.CsTicketRoutingRuleEntity;
import com.example.aiagent.customer.ticket.entity.CsTicketSlaEntity;
import com.example.aiagent.customer.ticket.entity.CsUserEntity;
import com.example.aiagent.customer.ticket.mapper.CsSupportQueueMapper;
import com.example.aiagent.customer.ticket.mapper.CsTicketAssignmentMapper;
import com.example.aiagent.customer.ticket.mapper.CsTicketEventMapper;
import com.example.aiagent.customer.ticket.mapper.CsTicketRoutingLogMapper;
import com.example.aiagent.customer.ticket.mapper.CsTicketRoutingRuleMapper;
import com.example.aiagent.customer.ticket.mapper.CsTicketSlaMapper;
import com.example.aiagent.customer.ticket.mapper.CsUserMapper;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * 阶段 5 工单自动分流服务。
 *
 * <p>这个类负责把阶段 4.5 创建的“最小 OPEN 工单”升级成生产级可处理对象：
 * 匹配分流规则、选择目标队列、选择目标客服、更新工单主表、写分配历史、写事件流、写 SLA、写分流日志。</p>
 *
 * <p>它不负责用 LLM 自主决定处理策略，也不负责执行退款、发券、开票等业务动作。
 * 原因是阶段 5 的目标是建设人工接管底座：当后续阶段 5.5 的 Spring AI Tool Calling 或阶段 5.7 的
 * LangGraph4j AgentGraph 遇到高风险/无法处理/需要人工审批时，必须有一个真实可分派、可审计的工单系统承接。</p>
 *
 * <p>协作对象：
 * {@link CsTicketMapper} 负责工单主表；
 * {@link CsTicketRoutingRuleMapper} 负责分流规则；
 * {@link CsSupportQueueMapper} 负责客服队列；
 * {@link CsUserMapper} 负责客服用户；
 * {@link CsTicketAssignmentMapper}、{@link CsTicketEventMapper}、{@link CsTicketSlaMapper}、
 * {@link CsTicketRoutingLogMapper} 负责分配、事件、SLA 和路由日志。</p>
 *
 * <p>为什么当前采用确定性规则而不是 LLM 分流：
 * 工单分流涉及 SLA、队列负载和风险接管，属于生产运营规则，必须可解释、可复盘、可重复。
 * LLM 可以在后续用于摘要和分类解释，但最终分配动作应由明确规则控制。</p>
 */
@Service
@RequiredArgsConstructor
public class TicketRoutingService {

    private static final String STATUS_OPEN = "OPEN";
    private static final String STATUS_ASSIGNED = "ASSIGNED";
    private static final String STATUS_ACTIVE = "ACTIVE";
    private static final String ROUTING_STATUS_ROUTED = "ROUTED";
    private static final String ROUTING_STATUS_SKIPPED = "SKIPPED";
    private static final String ROUTING_STATUS_FAILED = "FAILED";
    private static final String ASSIGNMENT_TYPE_AUTO_ROUTED = "AUTO_ROUTED";
    private static final String EVENT_TYPE_ASSIGNED = "ASSIGNED";
    private static final String EVENT_TYPE_ROUTING_SKIPPED = "ROUTING_SKIPPED";
    private static final String OPERATOR_TYPE_SYSTEM = "SYSTEM";
    private static final String SLA_STATUS_RUNNING = "RUNNING";
    private static final String SLA_FIRST_RESPONSE = "FIRST_RESPONSE";
    private static final String SLA_RESOLUTION = "RESOLUTION";
    private static final String PRIORITY_NORMAL = "NORMAL";
    private static final String PRIORITY_HIGH = "HIGH";
    private static final String PRIORITY_URGENT = "URGENT";
    private static final String RISK_HIGH = "HIGH";
    private static final String RISK_CRITICAL = "CRITICAL";
    private static final String QUEUE_GENERAL = "GENERAL";
    private static final String QUEUE_ORDER_AFTERSALE = "ORDER_AFTERSALE";
    private static final String QUEUE_RISK_ESCALATION = "RISK_ESCALATION";
    private static final String QUEUE_APPOINTMENT = "APPOINTMENT";
    private static final String QUEUE_FINANCE_CLAIM = "FINANCE_CLAIM";
    private static final String QUEUE_TECH_INCIDENT = "TECH_INCIDENT";
    private static final int DEFAULT_BATCH_LIMIT = 20;
    private static final int MAX_BATCH_LIMIT = 100;
    private static final int DEFAULT_FIRST_RESPONSE_MINUTES = 30;
    private static final int URGENT_FIRST_RESPONSE_MINUTES = 10;
    private static final Set<String> OPEN_LIKE_STATUSES =
            Set.of("OPEN", "ASSIGNED", "PENDING_CUSTOMER", "PENDING_INTERNAL");

    private final CsTenantMapper tenantMapper;
    private final CsTicketMapper ticketMapper;
    private final CsSupportQueueMapper supportQueueMapper;
    private final CsUserMapper userMapper;
    private final CsTicketRoutingRuleMapper routingRuleMapper;
    private final CsTicketRoutingLogMapper routingLogMapper;
    private final CsTicketAssignmentMapper assignmentMapper;
    private final CsTicketEventMapper eventMapper;
    private final CsTicketSlaMapper slaMapper;
    private final ObjectMapper objectMapper;

    /**
     * 自动分流单个工单。
     *
     * <p>调用时机：Apifox 调用 {@code POST /api/v1/cs/tickets/route}，
     * 或后续 agent/chat 在创建最小工单后自动触发。
     * request.tenantId 是多租户边界；request.ticketId 是目标工单；forceReroute 控制是否允许重复分配已 ASSIGNED 工单。
     * 返回值包含命中规则、目标队列、目标客服、SLA 和 trace。
     * 关键副作用：更新 {@code cs_ticket}，插入 assignment、event、sla、routing_log。</p>
     */
    @Transactional
    public TicketRouteResponse routeTicket(TicketRouteRequest request) {
        // 第 1 步：校验租户存在。
        // 工单分流会同时读写多张表，先确认 tenantId 合法，避免后续任何跨租户误操作。
        requireTenantExists(request.tenantId());

        // 第 2 步：校验工单属于当前租户。
        // ticketId 是数据库主键，不具备租户语义，所以必须用 tenantId 二次确认。
        CsTicketEntity ticket = requireTicketInTenant(request.tenantId(), request.ticketId());

        // 第 3 步：判断是否允许重复分流。
        // 默认不重复分配已 ASSIGNED 工单，避免用户连续点击按钮导致分配历史和 SLA 重复写入。
        boolean forceReroute = Boolean.TRUE.equals(request.forceReroute());
        if (!forceReroute && STATUS_ASSIGNED.equals(ticket.getTicketStatus())) {
            return skipAlreadyAssigned(ticket, request.operatorId());
        }

        // 第 4 步：构造 traceId 和 trace 容器。
        // traceId 会写入事件、分配、SLA、路由日志，方便一次分流动作跨表追踪。
        String traceId = "ticket-route-" + UUID.randomUUID();
        Map<String, Object> trace = new LinkedHashMap<>();
        trace.put("traceId", traceId);
        trace.put("tenantId", request.tenantId());
        trace.put("ticketId", request.ticketId());
        trace.put("forceReroute", forceReroute);
        trace.put("ticketType", ticket.getTicketType());
        trace.put("riskLevel", ticket.getRiskLevel());
        trace.put("sentiment", ticket.getSentiment());

        // 第 5 步：加载当前租户启用的分流规则。
        // 规则按 priority 升序读取，确保高风险规则这类优先级更高的规则先匹配。
        List<CsTicketRoutingRuleEntity> rules = listActiveRules(request.tenantId());
        trace.put("activeRuleCount", rules.size());

        // 第 6 步：根据工单上下文选择队列编码。
        // 当前实现是确定性生产规则：风险优先，其次按 ticketType 归类；后续可把更多条件下沉到规则 JSON。
        String targetQueueCode = decideTargetQueueCode(ticket);
        trace.put("targetQueueCode", targetQueueCode);

        // 第 7 步：在规则表中寻找目标队列对应的规则。
        // 种子数据中的 ruleCode 为 ROUTE-{queueCode}；如果未来规则更复杂，只需要替换 matchRule 方法。
        CsTicketRoutingRuleEntity matchedRule = matchRule(rules, targetQueueCode);
        trace.put("matchedRuleId", matchedRule == null ? null : matchedRule.getId());
        trace.put("matchedRuleCode", matchedRule == null ? null : matchedRule.getRuleCode());

        // 第 8 步：解析目标队列。
        // 优先使用命中规则的 targetQueueId；如果规则缺失，则按 queueCode 找启用队列作为兜底。
        CsSupportQueueEntity queue = resolveTargetQueue(request.tenantId(), matchedRule, targetQueueCode);
        trace.put("queueId", queue.getId());
        trace.put("queueName", queue.getQueueName());

        // 第 9 步：选择目标客服。
        // 这里采用最小负载策略：统计每个候选客服当前未关闭工单数量，选择负载最低者。
        CsUserEntity agent = selectLeastLoadedAgent(request.tenantId(), queue, ticket);
        trace.put("agentId", agent == null ? null : agent.getId());
        trace.put("agentName", agent == null ? null : agent.getDisplayName());

        // 第 10 步：计算路由后的优先级和风险等级。
        // 高风险必须提升到 URGENT/HIGH；普通规则可使用规则表 targetPriority/targetRiskLevel。
        String routedPriority = decidePriority(ticket, matchedRule);
        String routedRiskLevel = decideRiskLevel(ticket, matchedRule);
        trace.put("routedPriority", routedPriority);
        trace.put("routedRiskLevel", routedRiskLevel);

        // 第 11 步：计算 SLA。
        // 首响 SLA 比解决 SLA 更短；高优先级工单需要更快首响。
        LocalDateTime now = LocalDateTime.now();
        LocalDateTime firstResponseDueAt = now.plusMinutes(firstResponseMinutes(routedPriority));
        LocalDateTime resolutionDueAt = now.plusMinutes(resolveSlaMinutes(queue, routedPriority));
        trace.put("firstResponseDueAt", firstResponseDueAt.toString());
        trace.put("resolutionDueAt", resolutionDueAt.toString());

        // 第 12 步：更新工单主表快照。
        // 主表只保存当前状态，历史由 assignment/event/log 表保存。
        String fromStatus = ticket.getTicketStatus();
        Long fromQueueId = ticket.getAssignedQueueId();
        Long fromAgentId = ticket.getAssignedAgentId();
        ticket.setTicketStatus(STATUS_ASSIGNED);
        ticket.setAssignedQueueId(queue.getId());
        ticket.setAssignedAgentId(agent == null ? null : agent.getId());
        ticket.setPriority(routedPriority);
        ticket.setRiskLevel(routedRiskLevel);
        ticket.setSlaDueAt(resolutionDueAt);
        ticket.setFirstResponseDueAt(firstResponseDueAt);
        ticket.setEscalated(isHighRisk(routedRiskLevel));
        ticket.setEscalatedAt(isHighRisk(routedRiskLevel) ? now : ticket.getEscalatedAt());
        ticket.setMetadata(toJson(buildTicketMetadata(ticket, matchedRule, queue, agent, traceId)));
        ticket.setUpdatedAt(now);
        ticketMapper.updateById(ticket);

        // 第 13 步：写分配历史。
        // 即使主表已经更新 assigned_queue_id，也必须记录这次从哪里到哪里的分配动作。
        insertAssignment(ticket, fromQueueId, queue.getId(), fromAgentId, agent, request.operatorId(), traceId, now);

        // 第 14 步：写 SLA 记录。
        // 如果该工单之前已有 RUNNING SLA，当前阶段不做删除，保留历史；新分流写入新 SLA 快照。
        insertSlaRecords(ticket, firstResponseDueAt, resolutionDueAt, traceId, now);

        // 第 15 步：写工单事件。
        // 事件摘要给人看，eventPayload 保存本次路由的关键 JSON 快照。
        insertEvent(
                ticket,
                EVENT_TYPE_ASSIGNED,
                fromStatus,
                STATUS_ASSIGNED,
                request.operatorId(),
                "工单已自动分流到 " + queue.getQueueName(),
                trace,
                traceId,
                now
        );

        // 第 16 步：写路由日志。
        // routing_log 记录的是“规则引擎输入/输出”，用于解释为什么命中这条规则。
        insertRoutingLog(ticket, matchedRule, queue, agent, ROUTING_STATUS_ROUTED, trace, traceId, now);

        // 第 17 步：返回接口响应。
        // 调用方可以直接通过这个响应看到阶段 5 的核心概念：规则、队列、客服、SLA、trace。
        return new TicketRouteResponse(
                ticket.getId(),
                ticket.getTicketNo(),
                ROUTING_STATUS_ROUTED,
                fromStatus,
                STATUS_ASSIGNED,
                matchedRule == null ? null : matchedRule.getId(),
                matchedRule == null ? null : matchedRule.getRuleCode(),
                queue.getId(),
                queue.getQueueCode(),
                queue.getQueueName(),
                agent == null ? null : agent.getId(),
                agent == null ? null : agent.getDisplayName(),
                routedPriority,
                routedRiskLevel,
                firstResponseDueAt,
                resolutionDueAt,
                "按 " + targetQueueCode + " 规则自动分流",
                trace
        );
    }

    /**
     * 批量分流 OPEN 工单。
     *
     * <p>调用时机：Apifox 或后续定时任务调用 {@code POST /api/v1/cs/tickets/route-open}。
     * request.status 不传时默认 OPEN；limit 控制最多处理数量。
     * 返回值统计 scanned/routed/skipped/failed，并保留每条工单结果。
     * 关键副作用：对每条可处理工单逐个调用 routeTicket。</p>
     */
    @Transactional
    public TicketBatchRouteResponse routeOpenTickets(TicketBatchRouteRequest request) {
        // 第 1 步：校验租户。
        requireTenantExists(request.tenantId());

        // 第 2 步：规范化扫描状态和 limit。
        // 默认只扫描 OPEN，防止误把已分配工单重复路由。
        String status = StringUtils.hasText(request.status()) ? request.status().toUpperCase(Locale.ROOT) : STATUS_OPEN;
        int limit = normalizeBatchLimit(request.limit());

        // 第 3 步：查询待分流工单。
        // 这里用分页限制数量，不直接 selectList 全量扫描，避免生产环境一次处理过多数据。
        Page<CsTicketEntity> page = ticketMapper.selectPage(
                Page.of(1, limit),
                new LambdaQueryWrapper<CsTicketEntity>()
                        .eq(CsTicketEntity::getTenantId, request.tenantId())
                        .eq(CsTicketEntity::getTicketStatus, status)
                        .orderByAsc(CsTicketEntity::getId)
        );

        // 第 4 步：逐条分流并收集结果。
        // 单条失败不应该让整个批次全部回滚；因此这里捕获异常并返回 FAILED 结果。
        List<TicketRouteResponse> results = new ArrayList<>();
        int routedCount = 0;
        int skippedCount = 0;
        int failedCount = 0;
        for (CsTicketEntity ticket : page.getRecords()) {
            try {
                TicketRouteResponse response = routeTicket(new TicketRouteRequest(
                        request.tenantId(),
                        ticket.getId(),
                        false,
                        request.operatorId()
                ));
                results.add(response);
                if (ROUTING_STATUS_ROUTED.equals(response.routingStatus())) {
                    routedCount++;
                } else if (ROUTING_STATUS_SKIPPED.equals(response.routingStatus())) {
                    skippedCount++;
                } else {
                    failedCount++;
                }
            } catch (RuntimeException exception) {
                failedCount++;
                results.add(buildFailedResponse(ticket, exception));
            }
        }

        // 第 5 步：返回批量统计。
        return new TicketBatchRouteResponse(
                request.tenantId(),
                page.getRecords().size(),
                routedCount,
                skippedCount,
                failedCount,
                results
        );
    }

    /**
     * 查询工单详情。
     *
     * <p>调用时机：Apifox 调用 {@code GET /api/v1/cs/tickets/{ticketId}?tenantId=1}。
     * 返回值包含工单主表、分配历史、事件流和 SLA。
     * 副作用：无，只读查询。</p>
     */
    @Transactional(readOnly = true)
    public TicketDetailResponse getTicketDetail(Long tenantId, Long ticketId) {
        // 第 1 步：校验租户和工单归属。
        requireTenantExists(tenantId);
        CsTicketEntity ticket = requireTicketInTenant(tenantId, ticketId);

        // 第 2 步：读取分配历史。
        List<TicketAssignmentResponse> assignments = assignmentMapper.selectList(new LambdaQueryWrapper<CsTicketAssignmentEntity>()
                        .eq(CsTicketAssignmentEntity::getTenantId, tenantId)
                        .eq(CsTicketAssignmentEntity::getTicketId, ticketId)
                        .orderByDesc(CsTicketAssignmentEntity::getAssignedAt)
                        .orderByDesc(CsTicketAssignmentEntity::getId))
                .stream()
                .map(this::toAssignmentResponse)
                .toList();

        // 第 3 步：读取事件流。
        List<TicketEventResponse> events = eventMapper.selectList(new LambdaQueryWrapper<CsTicketEventEntity>()
                        .eq(CsTicketEventEntity::getTenantId, tenantId)
                        .eq(CsTicketEventEntity::getTicketId, ticketId)
                        .orderByDesc(CsTicketEventEntity::getCreatedAt)
                        .orderByDesc(CsTicketEventEntity::getId))
                .stream()
                .map(this::toEventResponse)
                .toList();

        // 第 4 步：读取 SLA 记录。
        List<TicketSlaResponse> slas = slaMapper.selectList(new LambdaQueryWrapper<CsTicketSlaEntity>()
                        .eq(CsTicketSlaEntity::getTenantId, tenantId)
                        .eq(CsTicketSlaEntity::getTicketId, ticketId)
                        .orderByDesc(CsTicketSlaEntity::getCreatedAt)
                        .orderByDesc(CsTicketSlaEntity::getId))
                .stream()
                .map(this::toSlaResponse)
                .toList();

        // 第 5 步：返回聚合详情。
        return new TicketDetailResponse(toTicketResponse(ticket), assignments, events, slas);
    }

    private TicketRouteResponse skipAlreadyAssigned(CsTicketEntity ticket, Long operatorId) {
        LocalDateTime now = LocalDateTime.now();
        String traceId = "ticket-route-skip-" + UUID.randomUUID();
        Map<String, Object> trace = new LinkedHashMap<>();
        trace.put("traceId", traceId);
        trace.put("reason", "ticket already assigned");
        trace.put("assignedQueueId", ticket.getAssignedQueueId());
        trace.put("assignedAgentId", ticket.getAssignedAgentId());
        insertEvent(
                ticket,
                EVENT_TYPE_ROUTING_SKIPPED,
                ticket.getTicketStatus(),
                ticket.getTicketStatus(),
                operatorId,
                "工单已分配，未强制重分流，本次跳过",
                trace,
                traceId,
                now
        );
        return new TicketRouteResponse(
                ticket.getId(),
                ticket.getTicketNo(),
                ROUTING_STATUS_SKIPPED,
                ticket.getTicketStatus(),
                ticket.getTicketStatus(),
                null,
                null,
                ticket.getAssignedQueueId(),
                null,
                null,
                ticket.getAssignedAgentId(),
                null,
                ticket.getPriority(),
                ticket.getRiskLevel(),
                ticket.getFirstResponseDueAt(),
                ticket.getSlaDueAt(),
                "工单已分配；如需重新分配请传 forceReroute=true",
                trace
        );
    }

    private String decideTargetQueueCode(CsTicketEntity ticket) {
        if (isHighRisk(ticket.getRiskLevel()) || Boolean.TRUE.equals(ticket.getEscalated())) {
            return QUEUE_RISK_ESCALATION;
        }
        String type = normalize(ticket.getTicketType());
        if (type.contains("LOGISTICS") || type.contains("REFUND") || type.contains("INVOICE")
                || type.contains("COUPON") || type.contains("ORDER") || type.contains("AFTERSALE")) {
            return QUEUE_ORDER_AFTERSALE;
        }
        if (type.contains("APPOINTMENT") || type.contains("BOOKING")) {
            return QUEUE_APPOINTMENT;
        }
        if (type.contains("CLAIM") || type.contains("INSURANCE") || type.contains("FINANCE")) {
            return QUEUE_FINANCE_CLAIM;
        }
        if (type.contains("TECH") || type.contains("SAAS") || type.contains("INCIDENT")) {
            return QUEUE_TECH_INCIDENT;
        }
        return QUEUE_GENERAL;
    }

    private CsTicketRoutingRuleEntity matchRule(List<CsTicketRoutingRuleEntity> rules, String targetQueueCode) {
        String expectedRuleCode = "ROUTE-" + targetQueueCode;
        return rules.stream()
                .filter(rule -> expectedRuleCode.equalsIgnoreCase(rule.getRuleCode()))
                .findFirst()
                .orElse(null);
    }

    private CsSupportQueueEntity resolveTargetQueue(Long tenantId,
                                                    CsTicketRoutingRuleEntity matchedRule,
                                                    String targetQueueCode) {
        if (matchedRule != null && matchedRule.getTargetQueueId() != null) {
            CsSupportQueueEntity queue = supportQueueMapper.selectById(matchedRule.getTargetQueueId());
            if (queue != null && tenantId.equals(queue.getTenantId()) && STATUS_ACTIVE.equals(queue.getQueueStatus())) {
                return queue;
            }
        }
        CsSupportQueueEntity queue = supportQueueMapper.selectOne(new LambdaQueryWrapper<CsSupportQueueEntity>()
                .eq(CsSupportQueueEntity::getTenantId, tenantId)
                .eq(CsSupportQueueEntity::getQueueCode, targetQueueCode)
                .eq(CsSupportQueueEntity::getQueueStatus, STATUS_ACTIVE)
                .last("LIMIT 1"));
        if (queue != null) {
            return queue;
        }
        CsSupportQueueEntity fallback = supportQueueMapper.selectOne(new LambdaQueryWrapper<CsSupportQueueEntity>()
                .eq(CsSupportQueueEntity::getTenantId, tenantId)
                .eq(CsSupportQueueEntity::getQueueCode, QUEUE_GENERAL)
                .eq(CsSupportQueueEntity::getQueueStatus, STATUS_ACTIVE)
                .last("LIMIT 1"));
        if (fallback == null) {
            throw new IllegalStateException("当前租户没有可用客服队列 tenantId=" + tenantId);
        }
        return fallback;
    }

    private CsUserEntity selectLeastLoadedAgent(Long tenantId, CsSupportQueueEntity queue, CsTicketEntity ticket) {
        List<CsUserEntity> users = userMapper.selectList(new LambdaQueryWrapper<CsUserEntity>()
                .eq(CsUserEntity::getTenantId, tenantId)
                .eq(CsUserEntity::getUserStatus, STATUS_ACTIVE)
                .in(CsUserEntity::getUserType, "AGENT", "MANAGER", "SUPERVISOR")
                .orderByAsc(CsUserEntity::getId));
        if (users.isEmpty()) {
            return null;
        }
        boolean highRisk = QUEUE_RISK_ESCALATION.equals(queue.getQueueCode()) || isHighRisk(ticket.getRiskLevel());
        return users.stream()
                .filter(user -> !highRisk || "MANAGER".equals(user.getUserType()) || "SUPERVISOR".equals(user.getUserType()))
                .min(Comparator.comparingLong((CsUserEntity user) -> countOpenTickets(tenantId, user.getId()))
                        .thenComparing(CsUserEntity::getId))
                .orElse(users.get(0));
    }

    private long countOpenTickets(Long tenantId, Long agentId) {
        return ticketMapper.selectCount(new LambdaQueryWrapper<CsTicketEntity>()
                .eq(CsTicketEntity::getTenantId, tenantId)
                .eq(CsTicketEntity::getAssignedAgentId, agentId)
                .in(CsTicketEntity::getTicketStatus, OPEN_LIKE_STATUSES));
    }

    private String decidePriority(CsTicketEntity ticket, CsTicketRoutingRuleEntity matchedRule) {
        if (isHighRisk(ticket.getRiskLevel()) || Boolean.TRUE.equals(ticket.getEscalated())) {
            return PRIORITY_URGENT;
        }
        if (matchedRule != null && StringUtils.hasText(matchedRule.getTargetPriority())) {
            return matchedRule.getTargetPriority();
        }
        if (StringUtils.hasText(ticket.getPriority())) {
            return ticket.getPriority();
        }
        return PRIORITY_NORMAL;
    }

    private String decideRiskLevel(CsTicketEntity ticket, CsTicketRoutingRuleEntity matchedRule) {
        if (isHighRisk(ticket.getRiskLevel())) {
            return ticket.getRiskLevel();
        }
        if (matchedRule != null && StringUtils.hasText(matchedRule.getTargetRiskLevel())) {
            return matchedRule.getTargetRiskLevel();
        }
        return StringUtils.hasText(ticket.getRiskLevel()) ? ticket.getRiskLevel() : "NONE";
    }

    private int firstResponseMinutes(String priority) {
        return PRIORITY_URGENT.equals(priority) || PRIORITY_HIGH.equals(priority)
                ? URGENT_FIRST_RESPONSE_MINUTES
                : DEFAULT_FIRST_RESPONSE_MINUTES;
    }

    private int resolveSlaMinutes(CsSupportQueueEntity queue, String priority) {
        int queueSla = queue.getSlaMinutes() == null ? 1440 : queue.getSlaMinutes();
        if (PRIORITY_URGENT.equals(priority)) {
            return Math.min(queueSla, 120);
        }
        if (PRIORITY_HIGH.equals(priority)) {
            return Math.min(queueSla, 240);
        }
        return queueSla;
    }

    private void insertAssignment(CsTicketEntity ticket,
                                  Long fromQueueId,
                                  Long toQueueId,
                                  Long fromAgentId,
                                  CsUserEntity agent,
                                  Long operatorId,
                                  String traceId,
                                  LocalDateTime now) {
        CsTicketAssignmentEntity assignment = new CsTicketAssignmentEntity();
        assignment.setTenantId(ticket.getTenantId());
        assignment.setTicketId(ticket.getId());
        assignment.setFromQueueId(fromQueueId);
        assignment.setToQueueId(toQueueId);
        assignment.setFromAgentId(fromAgentId);
        assignment.setToAgentId(agent == null ? null : agent.getId());
        assignment.setAssignmentType(ASSIGNMENT_TYPE_AUTO_ROUTED);
        assignment.setAssignmentReason("阶段 5 自动分流：按风险、意图和队列规则分配");
        assignment.setAssignedBy(operatorId);
        assignment.setAssignedAt(now);
        assignment.setTraceId(traceId);
        assignmentMapper.insert(assignment);
    }

    private void insertSlaRecords(CsTicketEntity ticket,
                                  LocalDateTime firstResponseDueAt,
                                  LocalDateTime resolutionDueAt,
                                  String traceId,
                                  LocalDateTime now) {
        insertSla(ticket, SLA_FIRST_RESPONSE, firstResponseDueAt, traceId, now);
        insertSla(ticket, SLA_RESOLUTION, resolutionDueAt, traceId, now);
    }

    private void insertSla(CsTicketEntity ticket,
                           String slaType,
                           LocalDateTime dueAt,
                           String traceId,
                           LocalDateTime now) {
        CsTicketSlaEntity sla = new CsTicketSlaEntity();
        sla.setTenantId(ticket.getTenantId());
        sla.setTicketId(ticket.getId());
        sla.setSlaType(slaType);
        sla.setSlaStatus(SLA_STATUS_RUNNING);
        sla.setDueAt(dueAt);
        sla.setCreatedAt(now);
        sla.setUpdatedAt(now);
        sla.setTraceId(traceId);
        slaMapper.insert(sla);
    }

    private void insertEvent(CsTicketEntity ticket,
                             String eventType,
                             String fromStatus,
                             String toStatus,
                             Long operatorId,
                             String eventSummary,
                             Map<String, Object> eventPayload,
                             String traceId,
                             LocalDateTime now) {
        CsTicketEventEntity event = new CsTicketEventEntity();
        event.setTenantId(ticket.getTenantId());
        event.setTicketId(ticket.getId());
        event.setEventType(eventType);
        event.setFromStatus(fromStatus);
        event.setToStatus(toStatus);
        event.setOperatorType(OPERATOR_TYPE_SYSTEM);
        event.setOperatorId(operatorId);
        event.setEventSummary(eventSummary);
        event.setEventPayload(toJson(eventPayload));
        event.setCreatedAt(now);
        event.setTraceId(traceId);
        eventMapper.insert(event);
    }

    private void insertRoutingLog(CsTicketEntity ticket,
                                  CsTicketRoutingRuleEntity matchedRule,
                                  CsSupportQueueEntity queue,
                                  CsUserEntity agent,
                                  String routingStatus,
                                  Map<String, Object> trace,
                                  String traceId,
                                  LocalDateTime now) {
        CsTicketRoutingLogEntity log = new CsTicketRoutingLogEntity();
        log.setTenantId(ticket.getTenantId());
        log.setTicketId(ticket.getId());
        log.setConversationId(ticket.getConversationId());
        log.setMatchedRuleId(matchedRule == null ? null : matchedRule.getId());
        log.setInputJson(toJson(Map.of(
                "ticketType", ticket.getTicketType(),
                "riskLevel", ticket.getRiskLevel(),
                "sentiment", ticket.getSentiment(),
                "priority", ticket.getPriority()
        )));
        log.setRoutingResult(toJson(trace));
        log.setRoutedQueueId(queue.getId());
        log.setRoutedAgentId(agent == null ? null : agent.getId());
        log.setRoutingStatus(routingStatus);
        log.setCreatedAt(now);
        log.setTraceId(traceId);
        routingLogMapper.insert(log);
    }

    private List<CsTicketRoutingRuleEntity> listActiveRules(Long tenantId) {
        return routingRuleMapper.selectList(new LambdaQueryWrapper<CsTicketRoutingRuleEntity>()
                .eq(CsTicketRoutingRuleEntity::getTenantId, tenantId)
                .eq(CsTicketRoutingRuleEntity::getRuleStatus, STATUS_ACTIVE)
                .orderByAsc(CsTicketRoutingRuleEntity::getPriority)
                .orderByAsc(CsTicketRoutingRuleEntity::getId));
    }

    private Map<String, Object> buildTicketMetadata(CsTicketEntity ticket,
                                                    CsTicketRoutingRuleEntity matchedRule,
                                                    CsSupportQueueEntity queue,
                                                    CsUserEntity agent,
                                                    String traceId) {
        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("source", "stage-5-ticket-routing");
        metadata.put("traceId", traceId);
        metadata.put("ticketType", ticket.getTicketType());
        metadata.put("matchedRuleId", matchedRule == null ? null : matchedRule.getId());
        metadata.put("matchedRuleCode", matchedRule == null ? null : matchedRule.getRuleCode());
        metadata.put("queueCode", queue.getQueueCode());
        metadata.put("queueName", queue.getQueueName());
        metadata.put("agentId", agent == null ? null : agent.getId());
        metadata.put("agentName", agent == null ? null : agent.getDisplayName());
        return metadata;
    }

    private TicketRouteResponse buildFailedResponse(CsTicketEntity ticket, RuntimeException exception) {
        Map<String, Object> trace = new LinkedHashMap<>();
        trace.put("error", exception.getMessage());
        trace.put("ticketId", ticket.getId());
        return new TicketRouteResponse(
                ticket.getId(),
                ticket.getTicketNo(),
                ROUTING_STATUS_FAILED,
                ticket.getTicketStatus(),
                ticket.getTicketStatus(),
                null,
                null,
                ticket.getAssignedQueueId(),
                null,
                null,
                ticket.getAssignedAgentId(),
                null,
                ticket.getPriority(),
                ticket.getRiskLevel(),
                ticket.getFirstResponseDueAt(),
                ticket.getSlaDueAt(),
                exception.getMessage(),
                trace
        );
    }

    private CsTenantEntity requireTenantExists(Long tenantId) {
        CsTenantEntity tenant = tenantMapper.selectById(tenantId);
        if (tenant == null) {
            throw new IllegalArgumentException("租户不存在 tenantId=" + tenantId);
        }
        return tenant;
    }

    private CsTicketEntity requireTicketInTenant(Long tenantId, Long ticketId) {
        CsTicketEntity ticket = ticketMapper.selectById(ticketId);
        if (ticket == null || !tenantId.equals(ticket.getTenantId())) {
            throw new IllegalArgumentException("工单不存在或不属于当前租户 ticketId=" + ticketId);
        }
        return ticket;
    }

    private int normalizeBatchLimit(Integer limit) {
        if (limit == null || limit <= 0) {
            return DEFAULT_BATCH_LIMIT;
        }
        return Math.min(limit, MAX_BATCH_LIMIT);
    }

    private boolean isHighRisk(String riskLevel) {
        return RISK_HIGH.equals(riskLevel) || RISK_CRITICAL.equals(riskLevel);
    }

    private String normalize(String value) {
        return value == null ? "" : value.toUpperCase(Locale.ROOT);
    }

    private String toJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("JSON 序列化失败", exception);
        }
    }

    private CsTicketResponse toTicketResponse(CsTicketEntity entity) {
        return new CsTicketResponse(
                entity.getId(),
                entity.getTenantId(),
                entity.getTicketNo(),
                entity.getCustomerId(),
                entity.getConversationId(),
                entity.getTicketType(),
                entity.getTicketStatus(),
                entity.getPriority(),
                entity.getRiskLevel(),
                entity.getSentiment(),
                entity.getAssignedQueueId(),
                entity.getAssignedAgentId(),
                entity.getTitle(),
                entity.getEscalated(),
                entity.getCreatedAt()
        );
    }

    private TicketAssignmentResponse toAssignmentResponse(CsTicketAssignmentEntity entity) {
        return new TicketAssignmentResponse(
                entity.getId(),
                entity.getFromQueueId(),
                entity.getToQueueId(),
                entity.getFromAgentId(),
                entity.getToAgentId(),
                entity.getAssignmentType(),
                entity.getAssignmentReason(),
                entity.getAssignedAt()
        );
    }

    private TicketEventResponse toEventResponse(CsTicketEventEntity entity) {
        return new TicketEventResponse(
                entity.getId(),
                entity.getEventType(),
                entity.getFromStatus(),
                entity.getToStatus(),
                entity.getOperatorType(),
                entity.getOperatorId(),
                entity.getEventSummary(),
                entity.getEventPayload(),
                entity.getCreatedAt()
        );
    }

    private TicketSlaResponse toSlaResponse(CsTicketSlaEntity entity) {
        return new TicketSlaResponse(
                entity.getId(),
                entity.getSlaType(),
                entity.getSlaStatus(),
                entity.getDueAt(),
                entity.getMetAt(),
                entity.getBreachedAt(),
                entity.getBreachMinutes()
        );
    }
}
