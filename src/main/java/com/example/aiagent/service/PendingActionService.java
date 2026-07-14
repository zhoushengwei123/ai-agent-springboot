package com.example.aiagent.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.example.aiagent.entity.AgentRunEntity;
import com.example.aiagent.entity.PendingActionEntity;
import com.example.aiagent.mapper.PendingActionMapper;
import com.example.aiagent.springai.agent.SpringAiApprovalAgentService;
import com.example.aiagent.springai.workflow.OrderRefundWorkflowService;
import com.example.aiagent.tool.ToolRegistry;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;

/**
 * 待确认动作服务。
 *
 * ============ 这个类在整条链路里的位置 ============
 *
 *   用户发消息
 *     → ChatController 接收
 *     → ToolCallingChatService.chatWithTools() 处理
 *     → 模型返回 tool_call（动作型工具）
 *     → ToolCallingChatService 不直接执行，而是调用本类的 createPending()
 *     → 返回确认提示给用户
 *     → 用户确认时，PendingActionController 调用本类的 confirm()
 *     → 本类真正执行工具
 *
 * ============ 为什么这一层不放在 Controller 里 ============
 *
 * Controller 层只负责接收 HTTP 请求、调用 Service、返回响应。
 * 业务逻辑（查数据库、校验状态、执行工具、写审计日志）都在 Service 里。
 * 这样 Controller 代码干净，Service 可复用，也方便以后写单元测试。
 *
 * ============ 依赖说明 ============
 *
 * PendingActionMapper  — 操作 pending_action 表的 MyBatis-Plus Mapper
 * ToolRegistry         — 工具注册中心，根据 toolName 找到工具对象并执行
 * ToolCallLogService   — 工具调用审计日志，confirm 执行工具后要写审计记录
 * ObjectMapper         — Jackson，把 argumentsJson 字符串解析回 JsonNode
 */
@Slf4j
@Service
public class PendingActionService {

    /**
     * 状态常量。
     *
     * 为什么不直接写字符串 "PENDING"：
     * 1. 避免拼写错误——编译器能检查常量名，但检查不了字符串。
     * 2. 方便全局搜索——想找所有 "PENDING" 的使用，搜索 STATUS_PENDING 即可。
     * 3. 和数据库 status 字段一一对应。
     */
    private static final String STATUS_PENDING = "PENDING";
    private static final String STATUS_CONFIRMED = "CONFIRMED";
    private static final String STATUS_CANCELLED = "CANCELLED";
    private static final String STATUS_EXECUTED = "EXECUTED";
    private static final String STATUS_FAILED = "FAILED";

    private final PendingActionMapper pendingActionMapper;
    private final ToolRegistry toolRegistry;
    private final ToolCallLogService toolCallLogService;
    private final ObjectMapper objectMapper;
    private final AgentRunService agentRunService;

    /**
     * ★ 第六阶段步骤 2 新增：ReActAgentService 引用（@Lazy 破循环依赖）。
     *
     * 循环依赖链：
     *   PendingActionService → ReActAgentService（resume 用）
     *   ReActAgentService → PendingActionService（createPendingForRun 用）
     *
     * Spring 默认不允许循环依赖（启动报 BeanCurrentlyInCreationException）。
     * 解决：在一边用 @Lazy，让 Spring 注入一个代理，首次使用时才真正初始化。
     *
     * 为什么选这边用 @Lazy：
     *   ReActAgentService 的 createPendingForRun 是同步必用的（拦截就调），
     *   而 PendingActionService 的 resume 是异步按需的（confirm 才调）。
     *   在"按需"这边用 @Lazy 影响最小。
     *
     * 注意：因为 @Lazy 不能配合 @RequiredArgsConstructor，
     *       所以本类去掉了 Lombok 构造注解，改手写构造方法。
     */
    private final ReActAgentService reactAgentService;
    /**
     * 第六阶段新增：Spring AI Advisor 版恢复服务（同样用 @Lazy 断开循环依赖）。
     *
     * 循环依赖链：
     *   PendingActionService           → SpringAiApprovalAgentService（confirm 后 resume）
     *   SpringAiApprovalAgentService   → PendingActionService（创建 pending_action / confirm）
     *
     * 这里沿用手写版同样的解法：在“按需恢复”这一侧使用 @Lazy。
     */
    private final SpringAiApprovalAgentService springAiApprovalAgentService;
    /**
     * 第七阶段新增：LangGraph4j Workflow 版恢复服务。
     *
     * 循环依赖链：
     *   PendingActionService        → OrderRefundWorkflowService（confirm 后恢复 workflow）
     *   OrderRefundWorkflowService  → PendingActionService（创建 pending_action / confirm）
     *
     * 这里仍然沿用第六阶段已经验证过的套路：在“确认后的恢复侧”使用 @Lazy。
     */
    private final OrderRefundWorkflowService orderRefundWorkflowService;

    /**
     * 手写构造方法（取代 @RequiredArgsConstructor）。
     * 只有 reactAgentService 加 @Lazy，其他正常注入。
     */
    public PendingActionService(PendingActionMapper pendingActionMapper,
                                ToolRegistry toolRegistry,
                                ToolCallLogService toolCallLogService,
                                ObjectMapper objectMapper,
                                AgentRunService agentRunService,
                                @Lazy ReActAgentService reactAgentService,
                                @Lazy SpringAiApprovalAgentService springAiApprovalAgentService,
                                @Lazy OrderRefundWorkflowService orderRefundWorkflowService) {
        this.pendingActionMapper = pendingActionMapper;
        this.toolRegistry = toolRegistry;
        this.toolCallLogService = toolCallLogService;
        this.objectMapper = objectMapper;
        this.agentRunService = agentRunService;
        this.reactAgentService = reactAgentService;
        this.springAiApprovalAgentService = springAiApprovalAgentService;
        this.orderRefundWorkflowService = orderRefundWorkflowService;
    }

    /**
     * 创建待确认动作。
     *
     * ============ 谁调用这个方法 ============
     * ToolCallingChatService.chatWithTools() 里，
     * 当检测到模型返回的 tool_call 是动作型工具时调用。
     *
     * ============ 这个方法做了什么 ============
     * 1. 创建 PendingActionEntity，设置工具名、参数、确认提示
     * 2. 初始状态设为 PENDING
     * 3. 插入数据库
     * 4. 返回带自增 ID 的实体，后续用来传给前端
     *
     * ============ 为什么不在这里执行工具 ============
     * 因为动作型工具必须等用户确认。
     * 用户可能看了一眼参数后说"我不想发了"。
     * 如果先执行再确认，就没意义了。
     *
     * @param conversationId 当前会话 ID，关联到 chat_session 表
     * @param toolCallId     模型返回的 tool_calls[0].id，例如 "call_abc123"
     * @param toolName       工具名称，例如 "sendNotification"
     * @param argumentsJson  模型生成的工具参数 JSON 字符串
     * @param confirmMessage 工具的 buildConfirmMessage() 生成的确认提示文字
     * @return 保存后的实体（MyBatis-Plus 会自动回填自增 ID）
     */
    @Transactional
    public PendingActionEntity createPending(String conversationId,
                                             String toolCallId,
                                             String toolName,
                                             String argumentsJson,
                                             String confirmMessage) {
        // 构建 Entity 对象，设置所有必要字段。
        // 注意：status 默认就是 PENDING，这里显式设置更清晰。
        PendingActionEntity entity = new PendingActionEntity();
        entity.setConversationId(conversationId);
        entity.setToolCallId(toolCallId);
        entity.setToolName(toolName);
        entity.setArgumentsJson(argumentsJson);
        entity.setStatus(STATUS_PENDING);
        entity.setConfirmMessage(confirmMessage);
        entity.setCreatedAt(LocalDateTime.now());

        // MyBatis-Plus 的 insert 方法：
        // 1. 把 Entity 的字段映射到 SQL INSERT 语句。
        // 2. 因为 id 是 AUTO_INCREMENT，数据库会自动生成。
        // 3. insert 执行后，entity.getId() 就能拿到数据库生成的 ID。
        pendingActionMapper.insert(entity);

        log.info("创建待确认动作 id={}, toolName={}, conversationId={}",
                entity.getId(), toolName, conversationId);

        return entity;
    }

    /**
     * ★ 第六阶段步骤 2 新增：带 agent_run_id 的创建方法（Agent 用）。
     *
     * 和 createPending 的区别：
     *   createPending         — 第三阶段 ToolCallingChatService 用，pending_action.agentRunId = null
     *   createPendingForRun   — 步骤 2 ReActAgentService 用，pending_action.agentRunId 关联到 agent_run
     *
     * 关键作用：
     *   confirm 执行工具后，用 entity.agentRunId 找到 agent_run，
     *   把工具结果作为 Observation 追加到 messages 快照，然后触发 resume 恢复循环。
     *
     * 同时把工具结果追加到 agent_run.messagesSnapshot 末尾（作为 role=tool 的 Observation），
     * 这样恢复时 messages 已经包含 Observation，模型可以直接基于它继续推理。
     *
     * @param conversationId 当前会话 ID
     * @param agentRunId     关联的 agent_run ID
     * @param toolCallId     模型返回的 tool_call.id
     * @param toolName       工具名
     * @param argumentsJson  模型生成的工具参数 JSON 字符串
     * @param confirmMessage 工具的 buildConfirmMessage() 生成的确认提示文字
     * @return 保存后的实体（id 已回填）
     */
    @Transactional
    public PendingActionEntity createPendingForRun(String conversationId,
                                                   Long agentRunId,
                                                   String toolCallId,
                                                   String toolName,
                                                   String argumentsJson,
                                                   String confirmMessage) {
        PendingActionEntity entity = new PendingActionEntity();
        entity.setConversationId(conversationId);
        entity.setAgentRunId(agentRunId);   // ★ 步骤 2 关键：关联到 agent_run
        entity.setToolCallId(toolCallId);
        entity.setToolName(toolName);
        entity.setArgumentsJson(argumentsJson);
        entity.setStatus(STATUS_PENDING);
        entity.setConfirmMessage(confirmMessage);
        entity.setCreatedAt(LocalDateTime.now());
        pendingActionMapper.insert(entity);

        log.info("创建待确认动作（Agent）id={}, toolName={}, conversationId={}, agentRunId={}",
                entity.getId(), toolName, conversationId, agentRunId);

        return entity;
    }

    /**
     * 用户确认执行。
     *
     * ============ 谁调用这个方法 ============
     * PendingActionController.confirm()，当用户调用 POST /api/pending-actions/{id}/confirm 时。
     *
     * ============ 这个方法做了什么 ============
     * 1. 根据 ID 查出 pending_action 记录
     * 2. 校验状态必须是 PENDING（已确认/已取消的不能再操作）
     * 3. 先把状态更新为 CONFIRMED，记录确认时间（即使后续执行失败，"用户确认过"这个事实也要保留）
     * 4. 从 argumentsJson 解析出工具参数
     * 5. 调用 ToolRegistry.execute() 真正执行工具
     * 6. 成功 → 状态改为 EXECUTED，记录结果
     *    失败 → 状态改为 FAILED，记录错误信息
     * 7. 不管成功失败，都写审计日志到 tool_call_log 表
     *
     * ============ 为什么先更新为 CONFIRMED 再执行 ============
     * 如果执行工具的过程中服务崩溃了，我们可以通过 status=CONFIRMED + executedAt=null
     * 发现"用户确认了但没执行完"的记录，后续可以人工排查或自动重试。
     * 如果直接从 PENDING 跳到 EXECUTED，崩溃后就无法区分"没确认"还是"确认了但没执行完"。
     *
     * @param id 待确认动作的 ID
     * @return 更新后的实体（含最终状态和执行结果）
     */
    @Transactional
    public PendingActionEntity confirm(Long id) {
        // 第 1 步：查出记录，不存在则抛异常。
        // getByIdOrThrow 是内部方法，封装了 selectById + null 检查。
        PendingActionEntity entity = getByIdOrThrow(id);

        // 第 2 步：校验状态。
        // 只有 PENDING 状态才能确认。
        // 如果已经是 CONFIRMED/EXECUTED/FAILED/CANCELLED，说明重复操作或非法操作。
        validateStatus(entity, STATUS_PENDING, "确认");

        // 第 3 步：标记为已确认。
        // 这一步先写数据库，确保"用户确认过"这个事实持久化。
        entity.setStatus(STATUS_CONFIRMED);
        entity.setConfirmedAt(LocalDateTime.now());
        pendingActionMapper.updateById(entity);

        log.info("待确认动作已确认 id={}, toolName={}", id, entity.getToolName());

        // 第 4 步：真正执行工具。
        long startTime = System.currentTimeMillis();
        try {
            // 4.1 把保存的 argumentsJson 字符串解析回 JsonNode。
            // 工具的 execute() 方法需要 JsonNode 格式的参数。
            JsonNode arguments = objectMapper.readTree(entity.getArgumentsJson());

            // 4.2 调用 ToolRegistry.execute() 执行工具。
            // 这里和 ToolCallingChatService 里查询型工具的执行路径完全一样。
            // 区别只是：查询型工具在对话过程中直接执行，动作型工具在用户确认后执行。
            String result = toolRegistry.execute(entity.getToolName(), arguments);

            // 第 5 步：执行成功。
            entity.setStatus(STATUS_EXECUTED);
            entity.setResultJson(result);
            entity.setExecutedAt(LocalDateTime.now());
            pendingActionMapper.updateById(entity);

            long costMs = System.currentTimeMillis() - startTime;

            // 写审计日志（成功）。
            // 这条日志会出现在 tool_call_log 表里，和查询型工具的审计记录格式完全一致。
            toolCallLogService.recordSuccess(
                    entity.getConversationId(),
                    entity.getToolCallId(),
                    entity.getToolName(),
                    entity.getArgumentsJson(),
                    result,
                    costMs
            );

            log.info("待确认动作执行成功 id={}, toolName={}, costMs={}",
                    id, entity.getToolName(), costMs);

            // ★ 第六阶段步骤 2 新增：执行成功后，如果关联了 agent_run，触发恢复。
            // 让 Agent 循环继续跑，把工具结果作为 Observation 让模型生成最终回答。
            //
            // 为什么用 try-catch 自捕获：
            //   resume 内部如果抛异常（比如模型连续失败），
            //   不能让 confirm 的事务回滚（工具已经执行了，状态必须保留）。
            //   所以 resume 的失败只记日志，不影响 confirm 已完成的事务。
            //
            // 为什么不用 @Async：
            //   学习阶段简化。@Async 会引入线程池配置，复杂度上升。
            //   生产建议用事件驱动 + @Async，把恢复彻底异步化。
            if (entity.getAgentRunId() != null) {
                try {
                    log.info("触发 Agent 恢复 agentRunId={}", entity.getAgentRunId());
                    resumeLinkedRun(entity, result);
                } catch (Exception resumeEx) {
                    log.error("Agent 恢复失败 agentRunId={}，工具结果已保留 pending_action.id={}",
                            entity.getAgentRunId(), id, resumeEx);
                }
            }

        } catch (Exception e) {
            // 第 6 步：执行失败。
            // 注意：失败不会抛异常给调用方。
            // 原因：用户已经确认了，执行失败是一个业务结果（status=FAILED），
            // 而不是一个系统异常。Controller 会把 FAILED 状态和错误信息返回给用户。
            long costMs = System.currentTimeMillis() - startTime;
            entity.setStatus(STATUS_FAILED);
            entity.setErrorMessage(e.getMessage());
            entity.setExecutedAt(LocalDateTime.now());
            pendingActionMapper.updateById(entity);

            // 写审计日志（失败）。
            toolCallLogService.recordFailed(
                    entity.getConversationId(),
                    entity.getToolCallId(),
                    entity.getToolName(),
                    entity.getArgumentsJson(),
                    e.getMessage(),
                    costMs
            );

            log.error("待确认动作执行失败 id={}, toolName={}", id, entity.getToolName(), e);
        }

        return entity;
    }

    /**
     * 用户取消执行。
     *
     * ============ 这个方法做了什么 ============
     * 1. 查出 pending_action 记录
     * 2. 校验状态必须是 PENDING
     * 3. 更新状态为 CANCELLED，记录取消时间
     * 4. 不执行工具
     *
     * ============ 取消后能恢复吗 ============
     * 当前设计是"取消即终止"，不支持恢复。
     * 如果用户改变主意，需要重新发起对话让模型再触发一次工具调用。
     *
     * @param id 待确认动作的 ID
     * @return 更新后的实体
     */
    @Transactional
    public PendingActionEntity cancel(Long id) {
        PendingActionEntity entity = getByIdOrThrow(id);
        validateStatus(entity, STATUS_PENDING, "取消");

        entity.setStatus(STATUS_CANCELLED);
        entity.setCancelledAt(LocalDateTime.now());
        pendingActionMapper.updateById(entity);

        log.info("待确认动作已取消 id={}, toolName={}", id, entity.getToolName());

        return entity;
    }

    /**
     * 根据ID查询待确认动作。
     *
     * PendingActionController.getById() 调用这个方法。
     * 用户可以随时查看某个待确认动作的详情和当前状态。
     *
     * @param id 待确认动作 ID
     * @return 实体对象
     */
    @Transactional(readOnly = true)
    public PendingActionEntity getById(Long id) {
        return getByIdOrThrow(id);
    }

    /**
     * 按 agent_run 查询最近一条仍处于 PENDING 的待确认动作。
     *
     * <p>用途：
     * Spring AI confirm 后，如果 Agent 又在下一轮命中了新的动作型工具，
     * Controller 需要把新的 pendingActionId 和 confirmMessage 返回给前端。
     * agent_run 本身不保存“当前挂起的是哪条 pending_action”，所以这里按 runId 反查。</p>
     */
    @Transactional(readOnly = true)
    public PendingActionEntity getLatestPendingByRunId(Long agentRunId) {
        return pendingActionMapper.selectOne(
                new LambdaQueryWrapper<PendingActionEntity>()
                        .eq(PendingActionEntity::getAgentRunId, agentRunId)
                        .eq(PendingActionEntity::getStatus, STATUS_PENDING)
                        .orderByDesc(PendingActionEntity::getCreatedAt)
                        .last("LIMIT 1")
        );
    }

    // ==================== 内部辅助方法 ====================

    /**
     * 根据ID查询，不存在则抛异常。
     *
     * 封装这个方法的原因：
     * confirm()、cancel()、getById() 都需要"先查出记录"这一步。
     * 如果记录不存在，应该统一抛 IllegalArgumentException，
     * 让 GlobalExceptionHandler 转成 400 响应。
     */
    private PendingActionEntity getByIdOrThrow(Long id) {
        PendingActionEntity entity = pendingActionMapper.selectById(id);
        if (entity == null) {
            throw new IllegalArgumentException("待确认动作不存在，id=" + id);
        }
        return entity;
    }

    /**
     * 校验状态是否符合预期。
     *
     * 例如 confirm() 需要 status=PENDING，
     * 如果 status 已经是 CONFIRMED，说明重复确认，抛 IllegalStateException。
     *
     * @param entity         待确认动作实体
     * @param expectedStatus 期望的状态
     * @param operation      操作名称（用于错误提示），例如"确认"或"取消"
     */
    private void validateStatus(PendingActionEntity entity, String expectedStatus, String operation) {
        if (!expectedStatus.equals(entity.getStatus())) {
            throw new IllegalStateException(
                    String.format("当前状态为 %s，只有 %s 状态才能%s",
                            entity.getStatus(), expectedStatus, operation));
        }
    }

    /**
     * 根据 agent_run 快照格式分发恢复实现。
     *
     * <p>为什么需要这层判断：
     * 现在项目里有三套可恢复执行链路：
     * 1. 手写版 ReActAgentService：messages_snapshot 是 role/content 风格；
     * 2. Spring AI Advisor 版：messages_snapshot 带 messageType/toolCalls/responses。
     * 3. 第七阶段 Workflow 版：messages_snapshot 是 LangGraph4j checkpoint 数组。
     *
     * pending_action 只关联 agent_run_id，不额外存“我是哪个引擎”的枚举。
     * 所以这里直接根据快照 JSON 的形状判断，保持数据库改动最小。</p>
     */
    private void resumeLinkedRun(PendingActionEntity entity, String observation) {
        AgentRunEntity run = agentRunService.getById(entity.getAgentRunId());
        if (isSpringAiSnapshot(run.getMessagesSnapshot())) {
            springAiApprovalAgentService.resumeAfterApproval(
                    entity.getAgentRunId(),
                    entity.getToolCallId(),
                    entity.getToolName(),
                    observation
            );
            return;
        }

        if (isWorkflowSnapshot(run.getMessagesSnapshot())) {
            orderRefundWorkflowService.resumeAfterApproval(
                    entity.getAgentRunId(),
                    entity.getToolCallId(),
                    entity.getToolName(),
                    observation
            );
            return;
        }

        reactAgentService.resumeWithObservation(
                entity.getAgentRunId(),
                entity.getToolCallId(),
                entity.getToolName(),
                observation
        );
    }

    private boolean isSpringAiSnapshot(String snapshotJson) {
        if (!StringUtils.hasText(snapshotJson)) {
            return false;
        }
        try {
            JsonNode root = objectMapper.readTree(snapshotJson);
            if (!root.isArray() || root.isEmpty()) {
                return false;
            }
            JsonNode first = root.get(0);
            return first.has("messageType");
        } catch (Exception ex) {
            log.warn("判断 agent_run 快照类型失败，按手写版回退。error={}", ex.getMessage());
            return false;
        }
    }

    private boolean isWorkflowSnapshot(String snapshotJson) {
        if (!StringUtils.hasText(snapshotJson)) {
            return false;
        }
        try {
            JsonNode root = objectMapper.readTree(snapshotJson);
            if (!root.isArray() || root.isEmpty()) {
                return false;
            }
            JsonNode first = root.get(0);
            return first.has("nodeId") && first.has("nextNodeId") && first.has("state");
        } catch (Exception ex) {
            log.warn("判断 Workflow 快照类型失败，按手写版回退。error={}", ex.getMessage());
            return false;
        }
    }
}
