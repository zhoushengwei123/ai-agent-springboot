package com.example.aiagent.springai.agent;

import com.example.aiagent.config.ChatModelProperties;
import com.example.aiagent.dto.AgentStep;
import com.example.aiagent.entity.AgentRunEntity;
import com.example.aiagent.entity.PendingActionEntity;
import com.example.aiagent.model.ChatMessage;
import com.example.aiagent.service.AgentRunService;
import com.example.aiagent.service.ConversationService;
import com.example.aiagent.service.PendingActionService;
import com.example.aiagent.springai.advisor.ApprovalRequiredInterruptionException;
import com.example.aiagent.springai.advisor.ApprovalRequiredAdvisor;
import com.example.aiagent.springai.advisor.ApprovalRequiredAdvisorContext;
import com.example.aiagent.springai.advisor.SpringAiMessageSnapshotCodec;
import com.example.aiagent.springai.agent.dto.SpringAiAgentResponse;
import com.example.aiagent.springai.tool.SpringAiTools;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.client.AdvisorParams;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.ChatClientResponse;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.method.MethodToolCallbackProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executor;

/**
 * 第六阶段 Spring AI Agent 业务编排层。
 *
 * <p>这不是第 5 阶段 SpringAiAgentService 的简单小改，而是一次明确的编排迁移：
 *
 * 第 5 阶段：
 *   用显式 SpringAiReActExecutor 把 ToolCallingAdvisor 内部循环“展开”出来，
 *   重点是学习 Thought / Action / Observation trace 和 stopReason。
 *
 * 第 6 阶段：
 *   重点变成 Human Approval，所以这里反过来拥抱 Spring AI 的 Advisor 链，
 *   让 ToolCallingAdvisor 重新接管普通工具循环，我们只在动作型工具这一刀口插入
 *   ApprovalRequiredAdvisor。
 *
 * 这条链路的关键价值，不是“再写一遍循环”，而是学会：
 * 如何把自己的业务中断语义挂到 Spring AI 框架扩展点上。</p>
 *
 * <p>职责边界：
 * 1. 管理 conversationId / agent_run；
 * 2. 组装初始 Message 列表；
 * 3. 调 ChatClient + ApprovalRequiredAdvisor 跑一次调用；
 * 4. Advisor 中断时保存快照，确认后从快照恢复；
 * 5. 暴露同步 chat、流式 stream、confirm 后查询结果三个入口。</p>
 */
@Slf4j
@Service
public class SpringAiApprovalAgentService {

    /** 手写版聊天配置。这里主要复用 system prompt、temperature、apiKey 等基础参数。 */
    private final ChatModelProperties chatModelProperties;
    /** 会话服务：负责解析 conversationId、保存 user/assistant 历史消息。 */
    private final ConversationService conversationService;
    /** agent_run 总账服务：负责保存一次 Agent 执行的状态、快照和最终结果。 */
    private final AgentRunService agentRunService;
    /** pending_action 服务：负责创建待确认动作、confirm 执行动作以及恢复分发。 */
    private final PendingActionService pendingActionService;
    /** Spring AI Message 快照编解码器：把 Message 精确保存成 JSON，并在恢复时还原。 */
    private final SpringAiMessageSnapshotCodec snapshotCodec;
    /** JSON 工具：这里主要用于判断一份 messages_snapshot 是否属于 Spring AI 版结构。 */
    private final ObjectMapper objectMapper;
    /** /stream 接口使用的线程池，避免长连接占用 Servlet 请求线程。 */
    private final Executor chatStreamExecutor;
    /** 真正调 Spring AI ChatClient 的入口，内部已经挂上 ApprovalRequiredAdvisor。 */
    private final ChatClient chatClient;
    /** 当前 Agent 允许模型调用的全部 ToolCallback 列表，启动时预构建，运行时直接复用。 */
    private final List<ToolCallback> toolCallbacks;

    /**
     * 构造方法。
     *
     * <p>第六阶段这个 Service 同时承担：
     * - 同步 chat
     * - confirm 后恢复
     * - 流式优雅中断
     *
     * 所以依赖会比普通 Service 多一些。每个参数的含义如下：</p>
     *
     * @param chatModelProperties 手写版聊天配置，主要复用 system prompt、temperature、apiKey
     * @param conversationService 现有会话服务，复用 chat_session/chat_message，不单独造新表
     * @param agentRunService `agent_run` 总账服务，保存状态、快照、最终结果
     * @param pendingActionService `pending_action` 服务，负责人工审批动作
     * @param snapshotCodec Spring AI Message 的快照编解码器
     * @param objectMapper JSON 解析工具
     * @param chatStreamExecutor 流式接口线程池
     * @param chatClientBuilder Spring AI 自动装配出来的 ChatClient.Builder
     * @param springAiTools 承载 `@Tool` 方法的 Bean，后面会被转成 ToolCallback
     * @param approvalRequiredAdvisor 第六阶段自定义 Advisor：动作型工具执行前中断
     */
    public SpringAiApprovalAgentService(ChatModelProperties chatModelProperties,
                                        ConversationService conversationService,
                                        AgentRunService agentRunService,
                                        PendingActionService pendingActionService,
                                        SpringAiMessageSnapshotCodec snapshotCodec,
                                        ObjectMapper objectMapper,
                                        @Qualifier("chatStreamExecutor") Executor chatStreamExecutor,
                                        ChatClient.Builder chatClientBuilder,
                                        SpringAiTools springAiTools,
                                        ApprovalRequiredAdvisor approvalRequiredAdvisor) {
        this.chatModelProperties = chatModelProperties;
        this.conversationService = conversationService;
        this.agentRunService = agentRunService;
        this.pendingActionService = pendingActionService;
        this.snapshotCodec = snapshotCodec;
        this.objectMapper = objectMapper;
        this.chatStreamExecutor = chatStreamExecutor;

        // 第 1 步：关闭 Spring AI 默认自动注册的 ToolCallingAdvisor。
        // 否则同一条链路里会出现“框架默认工具循环 + 我们自定义 ApprovalRequiredAdvisor”
        // 两套工具 Advisor 同时生效，结果要么重复执行，要么顺序失控。
        //
        // 第 2 步：把 ApprovalRequiredAdvisor 作为唯一的工具循环 Advisor 装进去。
        // 它继承了 ToolCallingAdvisor，保留默认循环能力，只在动作型工具前插入审批中断。
        this.chatClient = chatClientBuilder
                .defaultAdvisors(AdvisorParams.toolCallingAdvisorAutoRegister(false))
                .defaultAdvisors(approvalRequiredAdvisor)
                .build();

        // 第 3 步：把 @Tool 方法预先转成 ToolCallback 列表。
        // 这样每次请求都复用同一份工具定义，不需要重复扫注解。
        this.toolCallbacks = Arrays.asList(
                MethodToolCallbackProvider.builder()
                        .toolObjects(springAiTools)
                        .build()
                        .getToolCallbacks()
        );
    }

    /**
     * 同步聊天入口：POST /api/v2/agent/chat。
     *
     * <p>这是第六阶段最核心的同步主链路。真实执行顺序是：</p>
     *
     * <pre>
     * 1. 校验模型基础配置
     * 2. 解析 / 创建 conversationId
     * 3. 先把 user 消息写入会话历史
     * 4. 创建 agent_run 总账
     * 5. 组装 Spring AI Message 列表
     * 6. 调 ChatClient + ApprovalRequiredAdvisor
     * 7. 两种结果：
     *    - 普通完成：返回 FINAL_ANSWER
     *    - 动作型工具被拦截：返回 BLOCKED_ON_CONFIRM + pendingActionId
     * </pre>
     *
     * @param conversationId 会话 ID。
     *                       首次调用通常为 `null`；继续对话时传已有 ID。
     * @param userMessage 用户本次输入的自然语言任务，例如“请给 user:1 发通知”。
     * @return 本次同步 Agent 调用结果。
     */
    public SpringAiAgentResponse chat(String conversationId, String userMessage) {
        // 第 1 步：先校验基础环境。
        // 如果模型配置不完整，尽早在入口失败，避免后面在更深层抛出难读的异常。
        requireApiKey();

        // 第 2 步：解析会话 ID。
        // - 前端没传：创建新会话
        // - 前端传了已有 ID：复用原会话历史
        String resolvedConversationId = conversationService.resolveConversationId(conversationId, userMessage);

        // 第 3 步：先保存当前 user 消息。
        // 后面 buildInitialMessages() 再查 recentMessages 时，本次输入已经能被包含进去。
        conversationService.addMessage(resolvedConversationId, "user", userMessage);

        // 第 4 步：创建 agent_run 总账。
        // 这是一轮 Agent 执行的总记录，后面无论完成、失败还是被拦截，都围绕它记状态。
        AgentRunEntity run = agentRunService.createRun(resolvedConversationId);

        // 第 5 步：把 system prompt + 当前会话历史组装成 Spring AI Message 列表。
        List<Message> initialMessages = buildInitialMessages(resolvedConversationId);

        try {
            // 第 6 步：真正调一次 Spring AI Agent。
            // executeOnce() 内部会把：
            // - tool callbacks
            // - conversationId / agentRunId 上下文
            // - ApprovalRequiredAdvisor
            // 一起带进去。
            ChatClientResponse response = executeOnce(run.getId(), resolvedConversationId, initialMessages);

            // 第 7 步：从响应里提取 assistant 的最终文本。
            String finalAnswer = readAssistantText(response);

            // 第 8 步：把 assistant 最终消息补到快照尾部，形成“执行完成后的完整上下文”。
            List<Message> finalMessages = new ArrayList<>(initialMessages);
            finalMessages.add(response.chatResponse().getResult().getOutput());

            // 第 9 步：构造一条 FINAL 步骤，保存到总账快照里。
            List<AgentStep> steps = new ArrayList<>();
            steps.add(buildFinalStep(1, finalAnswer));

            // 第 10 步：保存完成态快照并把总账状态切到 DONE。
            persistFinishedRun(run.getId(), finalMessages, steps, finalAnswer);

            // 第 11 步：真正完成时，才把 assistant 最终回答写入会话历史。
            conversationService.addMessage(resolvedConversationId, "assistant", finalAnswer);

            // 第 12 步：组装最终 API 响应。
            return new SpringAiAgentResponse(
                    resolvedConversationId,
                    run.getId(),
                    traceIdOf(run.getId()),
                    finalAnswer,
                    steps,
                    true,
                    false,
                    "FINAL_ANSWER",
                    false,
                    null
            );
        } catch (RuntimeException ex) {
            // 第 13 步：这里只有两种可能：
            // a) 真异常（模型失败、数据库失败等）
            // b) ApprovalRequiredAdvisor 抛出的“可恢复审批中断”
            ApprovalSignal signal = extractApprovalSignal(ex);
            if (signal == null) {
                // 第 13.1 步：真异常就把总账标为 FAILED，再交给全局异常处理器。
                agentRunService.markFinished(run.getId(), AgentRunService.STATUS_FAILED, null, ex.getMessage());
                throw ex;
            }

            // 第 13.2 步：如果是审批中断，就手工补一条 ACTION_TOOL_BLOCKED 步骤。
            List<AgentStep> steps = new ArrayList<>();
            steps.add(new AgentStep(
                    1,
                    signal.interruption().thought(),
                    "ACTION_TOOL_BLOCKED",
                    signal.interruption().toolName(),
                    signal.interruption().arguments(),
                    "等待用户确认后执行",
                    0,
                    true
            ));

            // 第 13.3 步：保存“被拦截那一刻”的完整快照。
            // 这个快照末尾已经包含 assistant(tool_calls)，confirm 后会基于它恢复。
            persistBlockedRun(
                    run.getId(),
                    signal.interruption().messagesSnapshot(),
                    steps
            );

            // 第 13.4 步：把确认提示和 pendingActionId 返回给前端。
            return new SpringAiAgentResponse(
                    resolvedConversationId,
                    run.getId(),
                    traceIdOf(run.getId()),
                    signal.interruption().confirmMessage(),
                    steps,
                    false,
                    false,
                    "BLOCKED_ON_CONFIRM",
                    true,
                    signal.interruption().pendingActionId()
            );
        }
    }

    /**
     * 流式聊天入口：POST /api/v2/agent/stream。
     *
     * <p>为什么仍然用 SseEmitter：
     * 项目当前基座是 Spring MVC，不是 WebFlux。
     * 第六阶段目标是学 Human Approval，不是整体把 Web 栈切到 reactive。
     * 所以这里沿用项目既有的 MVC + SseEmitter 方案，只把底层模型调用切到
     * Spring AI 的 stream() API。</p>
     */
    public SseEmitter stream(String conversationId, String userMessage) {
        requireApiKey();

        String resolvedConversationId = conversationService.resolveConversationId(conversationId, userMessage);
        conversationService.addMessage(resolvedConversationId, "user", userMessage);
        AgentRunEntity run = agentRunService.createRun(resolvedConversationId);
        List<Message> initialMessages = buildInitialMessages(resolvedConversationId);

        SseEmitter emitter = new SseEmitter(0L);
        chatStreamExecutor.execute(() -> doStream(run.getId(), resolvedConversationId, initialMessages, emitter));
        return emitter;
    }

    /**
     * 第六阶段 confirm 入口。
     *
     * <p>调用流程：
     * 1. 复用 PendingActionService.confirm() 执行动作型工具；
     * 2. confirm() 内部会根据快照类型自动分发到手写版或 Spring AI 版恢复；
     * 3. 这里再把 run 的最新状态重新组装成 v2 Agent 响应。</p>
     *
     * @param pendingActionId 待确认动作 ID。
     *                        这个值来自上一次 `/api/v2/agent/chat` 返回的 `pendingActionId`。
     * @return confirm 之后的最新 Agent 结果。
     */
    public SpringAiAgentResponse confirm(Long pendingActionId) {
        // 第 1 步：先查 pending_action 记录本身。
        // 这样可以先判断这条待确认动作是不是属于 Spring AI 版 run，
        // 避免走错恢复引擎。
        PendingActionEntity pendingAction = pendingActionService.getById(pendingActionId);

        // 第 2 步：必须带 agentRunId。
        // 如果没有，说明它不是这条 Spring AI 恢复链路产生的动作。
        if (pendingAction.getAgentRunId() == null) {
            throw new IllegalArgumentException("该 pending_action 不属于 Spring AI Agent run，id=" + pendingActionId);
        }

        // 第 3 步：查出对应的 agent_run 总账。
        AgentRunEntity run = agentRunService.getById(pendingAction.getAgentRunId());

        // 第 4 步：检查快照是不是 Spring AI 版结构。
        // 项目当前双轨并存，防止把手写版 run 错送到这里恢复。
        if (!isSpringAiSnapshot(run.getMessagesSnapshot())) {
            throw new IllegalArgumentException("该 pending_action 关联的是手写版 Agent run，请使用旧确认链路，id=" + pendingActionId);
        }

        // 第 5 步：真正执行 confirm。
        // PendingActionService.confirm() 内部会：
        // 1. 修改 pending_action 状态
        // 2. 执行真实动作型工具
        // 3. 根据快照类型分发恢复实现
        PendingActionEntity entity = pendingActionService.confirm(pendingActionId);

        // 第 6 步：如果工具执行失败，补一手 agent_run 总账状态。
        if ("FAILED".equals(entity.getStatus())) {
            agentRunService.markFinished(
                    entity.getAgentRunId(),
                    AgentRunService.STATUS_FAILED,
                    null,
                    entity.getErrorMessage()
            );
        }

        // 第 7 步：统一从最新的总账状态重新组装响应。
        return buildResponseFromRun(entity.getAgentRunId());
    }

    /**
     * PendingActionService.confirm() 执行完动作型工具后，会回调本方法恢复 Spring AI Agent。
     *
     * <p>恢复关键点：
     * 阻断时保存的快照，末尾已经包含 assistant(tool_calls)。
     * confirm 真正执行工具后，只要把 tool response 作为 ToolResponseMessage 追加进去，
     * 再次交给 ChatClient，即可从“等待 Observation”这一拍继续往下走，
     * 不需要把前面的思考和工具调用从头重跑。</p>
     *
     * @param runId 要恢复的 agent_run.id
     * @param toolCallId 原先 assistant tool_calls 里的 id，用来把 tool response 对回那次动作
     * @param toolName 本次 confirm 真正执行的工具名，例如 sendNotification
     * @param observation 工具真实执行结果字符串，后面会包装成 ToolResponseMessage
     * @return 恢复后的 Agent 结果
     */
    public SpringAiAgentResponse resumeWithObservation(Long runId,
                                                       String toolCallId,
                                                       String toolName,
                                                       String observation) {
        // 第 1 步：先查 agent_run 总账。
        AgentRunEntity run = agentRunService.getById(runId);
        // 第 2 步：只有 BLOCKED_ON_CONFIRM 才允许恢复。
        if (!AgentRunService.STATUS_BLOCKED.equals(run.getStatus())) {
            throw new IllegalStateException("只有 BLOCKED_ON_CONFIRM 状态的 Spring AI run 才能恢复，当前状态：" + run.getStatus());
        }

        // 第 3 步：把总账里的 messages_snapshot 还原成 Spring AI Message 列表。
        List<Message> snapshotMessages = snapshotCodec.fromSnapshot(
                agentRunService.deserializeMessages(run.getMessagesSnapshot())
        );
        // 第 4 步：复制一份可变消息列表，避免直接改原快照对象。
        List<Message> resumedMessages = new ArrayList<>(snapshotMessages);
        // 第 5 步：把 confirm 后得到的真实工具结果，补成一条 ToolResponseMessage。
        // 这正是“不是从头跑，而是从中断点继续”的关键。
        resumedMessages.add(ToolResponseMessage.builder()
                .responses(List.of(new ToolResponseMessage.ToolResponse(
                        toolCallId, toolName, observation
                )))
                .build());

        // 第 6 步：恢复之前累计的步骤快照，后面要在它后面继续追加。
        List<AgentStep> existingSteps = deserializeSteps(run.getStepsSnapshot());
        // 第 7 步：恢复前先把总账状态切回 RUNNING。
        agentRunService.markRunning(runId);

        try {
            // 第 8 步：带着“补完 Observation 后的新消息列表”继续调用模型。
            ChatClientResponse response = executeOnce(runId, run.getConversationId(), resumedMessages);
            String finalAnswer = readAssistantText(response);
            // 第 9 步：把恢复后模型给出的 assistant 最终消息继续补到快照尾部。
            resumedMessages.add(response.chatResponse().getResult().getOutput());

            // 第 10 步：在历史步骤后面追加一条 FINAL 步骤。
            List<AgentStep> steps = new ArrayList<>(existingSteps);
            steps.add(buildFinalStep(steps.size() + 1, finalAnswer));
            // 第 11 步：保存完成态快照。
            persistFinishedRun(runId, resumedMessages, steps, finalAnswer);

            // 第 12 步：恢复成功后，把最终回答写入会话历史。
            if (StringUtils.hasText(finalAnswer)) {
                conversationService.addMessage(run.getConversationId(), "assistant", finalAnswer);
            }
            // 第 13 步：组装恢复后的完成态响应。
            return new SpringAiAgentResponse(
                    run.getConversationId(),
                    runId,
                    traceIdOf(runId),
                    finalAnswer,
                    steps,
                    true,
                    false,
                    "FINAL_ANSWER",
                    false,
                    null
            );
        } catch (RuntimeException ex) {
            // 第 14 步：恢复过程中也可能再次命中新动作型工具。
            // 这种情况不是“失败”，而是“再次中断，等待新一轮确认”。
            ApprovalSignal signal = extractApprovalSignal(ex);
            if (signal == null) {
                agentRunService.markFinished(runId, AgentRunService.STATUS_FAILED, null, ex.getMessage());
                throw ex;
            }

            // 第 14.1 步：把新的 ACTION_TOOL_BLOCKED 步骤追加到历史步骤后面。
            List<AgentStep> steps = new ArrayList<>(existingSteps);
            steps.add(new AgentStep(
                    steps.size() + 1,
                    signal.interruption().thought(),
                    "ACTION_TOOL_BLOCKED",
                    signal.interruption().toolName(),
                    signal.interruption().arguments(),
                    "等待用户确认后执行",
                    0,
                    true
            ));
            // 第 14.2 步：保存新的阻断快照，供下一次 confirm 再恢复。
            persistBlockedRun(runId, signal.interruption().messagesSnapshot(), steps);

            // 第 14.3 步：返回新的确认提示和 pendingActionId。
            return new SpringAiAgentResponse(
                    run.getConversationId(),
                    runId,
                    traceIdOf(runId),
                    signal.interruption().confirmMessage(),
                    steps,
                    false,
                    false,
                    "BLOCKED_ON_CONFIRM",
                    true,
                    signal.interruption().pendingActionId()
            );
        }
    }

    /**
     * PendingActionService.confirm() 内部分发恢复时调用的纯执行入口。
     *
     * <p>和对外的 resumeWithObservation(...) 区别：
     * 这里返回的是内部结果，供 confirm 流程复用；
     * 对外 controller 则统一通过 buildResponseFromRun(...) 组装 HTTP 响应。</p>
     *
     * @param runId 要恢复的 agent_run.id
     * @param toolCallId 被 confirm 的工具调用 ID
     * @param toolName 被 confirm 的工具名
     * @param observation 工具真实执行结果
     */
    public void resumeAfterApproval(Long runId,
                                    String toolCallId,
                                    String toolName,
                                    String observation) {
        // 这里只是一个薄包装，让 PendingActionService 只依赖“触发恢复”这一语义，
        // 不必知道对外 HTTP 响应是怎么拼出来的。
        resumeWithObservation(runId, toolCallId, toolName, observation);
    }

    /**
     * 供 confirm 之后查 run 状态时复用。
     *
     * @param runId agent_run.id
     * @return 把当前总账状态翻译成对外 API 响应
     */
    public SpringAiAgentResponse buildResponseFromRun(Long runId) {
        // 第 1 步：读取总账和步骤快照。
        AgentRunEntity run = agentRunService.getById(runId);
        List<AgentStep> steps = deserializeSteps(run.getStepsSnapshot());

        // 第 2 步：如果当前仍是 BLOCKED_ON_CONFIRM，说明恢复后又命中了新的动作型工具。
        // 这时需要把“最新那条待确认动作”重新返回给前端。
        if (AgentRunService.STATUS_BLOCKED.equals(run.getStatus())) {
            PendingActionEntity pendingAction = pendingActionService.getLatestPendingByRunId(runId);
            return new SpringAiAgentResponse(
                    run.getConversationId(),
                    runId,
                    traceIdOf(runId),
                    pendingAction == null ? "等待用户确认后执行" : pendingAction.getConfirmMessage(),
                    steps,
                    false,
                    false,
                    "BLOCKED_ON_CONFIRM",
                    pendingAction != null,
                    pendingAction == null ? null : pendingAction.getId()
            );
        }

        // 第 3 步：把总账状态翻译成前端更容易理解的 finished/truncated/stopReason。
        boolean finished = AgentRunService.STATUS_DONE.equals(run.getStatus());
        boolean truncated = AgentRunService.STATUS_TRUNCATED.equals(run.getStatus());
        String stopReason = switch (run.getStatus()) {
            case AgentRunService.STATUS_DONE -> "FINAL_ANSWER";
            case AgentRunService.STATUS_TRUNCATED -> "MAX_ITERATIONS";
            case AgentRunService.STATUS_FAILED -> "FAILED";
            default -> run.getStatus();
        };

        // 第 4 步：返回完成态 / 失败态响应。
        return new SpringAiAgentResponse(
                run.getConversationId(),
                runId,
                traceIdOf(runId),
                StringUtils.hasText(run.getFinalAnswer()) ? run.getFinalAnswer() : run.getErrorMessage(),
                steps,
                finished,
                truncated,
                stopReason,
                false,
                null
        );
    }

    private void doStream(Long runId,
                          String conversationId,
                          List<Message> initialMessages,
                          SseEmitter emitter) {
        try {
            emitter.send(SseEmitter.event()
                    .name("conversation")
                    .data(Map.of(
                            "conversationId", conversationId,
                            "runId", runId,
                            "traceId", traceIdOf(runId)
                    )));

            // 第六阶段流式链路的重点是“动作型工具命中时能优雅中断并返回审批事件”，
            // 而不是演示 token 级别的底层推流细节。
            //
            // 这里刻意复用和同步接口完全一致的审批主逻辑：
            //   executeOnce() -> ApprovalRequiredAdvisor -> 阻断 / 完成
            // 然后再把结果翻译成 SSE 事件。
            //
            // 这样做的原因：
            // 1. 同步和流式都走同一套审批判定与快照恢复逻辑，行为一致；
            // 2. 动作型工具一旦命中，就能稳定返回 approval-required 事件；
            // 3. 不再受 ChatClient.stream() 内部 reactive 工具循环时序影响。
            //
            // 取舍：
            // 当前不是 token 级别实时生成，而是“服务端拿到阶段结果后按片段推送”。
            // 对第六阶段来说，这个取舍更符合主纲的验收重点。
            StreamExecutionOutcome outcome = executeStreamingOutcome(runId, conversationId, initialMessages);
            if (outcome.requiresConfirmation()) {
                emitter.send(SseEmitter.event()
                        .name("approval-required")
                        .data(Map.of(
                                "pendingActionId", outcome.pendingActionId(),
                                "confirmMessage", outcome.answer(),
                                "stopReason", "BLOCKED_ON_CONFIRM"
                        )));
                emitter.send(SseEmitter.event().data("[DONE]"));
                emitter.complete();
                return;
            }

            streamTextAsSse(emitter, outcome.answer());
            emitter.send(SseEmitter.event().data("[DONE]"));
            emitter.complete();
        } catch (Exception ex) {
            try {
                agentRunService.markFinished(runId, AgentRunService.STATUS_FAILED, null, ex.getMessage());
                emitter.send(SseEmitter.event()
                        .name("error")
                        .data(Map.of("message", ex.getMessage())));
                emitter.complete();
            } catch (Exception sendError) {
                emitter.completeWithError(sendError);
            }
        }
    }

    /**
     * 真正向 Spring AI 模型执行一次调用。
     *
     * @param runId 当前 agent_run.id。Advisor 会用它创建 pending_action 并保存快照
     * @param conversationId 当前会话 ID。pending_action / chat_message / agent_run 都要关联它
     * @param messages 本次要发给模型的完整 Spring AI Message 列表
     * @return Spring AI 原生响应对象 ChatClientResponse
     */
    private ChatClientResponse executeOnce(Long runId,
                                           String conversationId,
                                           List<Message> messages) {
        return chatClient.prompt()
                // 第 1 步：传完整消息列表。
                .messages(messages)
                // 第 2 步：传工具选项（tool callbacks + temperature）。
                .options(buildToolCallingOptions())
                // 第 3 步：把审批 Advisor 后续要用到的上下文参数传进去。
                .advisors(spec -> spec
                        .param(ApprovalRequiredAdvisorContext.CONVERSATION_ID, conversationId)
                        .param(ApprovalRequiredAdvisorContext.AGENT_RUN_ID, runId))
                // 第 4 步：执行同步调用。
                .call()
                .chatClientResponse();
    }

    /**
     * 构造工具调用选项。
     *
     * @return 一个还可以继续链式追加配置的 ToolCallingChatOptions.Builder
     */
    private ToolCallingChatOptions.Builder<?> buildToolCallingOptions() {
        return ToolCallingChatOptions.builder()
                // 低 temperature 有助于减少工具选择抖动。
                .temperature(chatModelProperties.temperature())
                // 把启动时准备好的全部 ToolCallback 挂进去。
                .toolCallbacks(toolCallbacks);
    }

    /**
     * 组装初始消息列表。
     *
     * @param conversationId 当前会话 ID
     * @return `[system, ...history]` 结构的 Spring AI Message 列表
     */
    private List<Message> buildInitialMessages(String conversationId) {
        // 第 1 步：system prompt 永远放最前面。
        List<Message> messages = new ArrayList<>();
        messages.add(new SystemMessage(buildAgentSystemPrompt()));

        // conversationService.resolveConversationId() + addMessage(user) 已在 chat()/stream() 开头完成。
        // 所以这里读 recentMessages 时，本次 user 已经在库里，不需要额外 append。
        //
        // 第 2 步：把 recentMessages 恢复成 Spring AI 的 UserMessage / AssistantMessage。
        for (ChatMessage history : conversationService.getRecentMessages(conversationId)) {
            if ("assistant".equals(history.role())) {
                messages.add(new AssistantMessage(history.content()));
            } else if ("user".equals(history.role())) {
                messages.add(new UserMessage(history.content()));
            }
        }
        return messages;
    }

    private String buildAgentSystemPrompt() {
        return chatModelProperties.systemPrompt()
                + "\n\n你是一个运行在 Spring AI Advisor 链上的业务 Agent，请严格遵守以下规则："
                + "\n1. 每一轮最多调用一个工具，不要把查询型工具和 sendNotification 放在同一轮。"
                + "\n2. 查询型工具可以直接调用；sendNotification 是动作型工具，调用后会进入人工审批。"
                + "\n3. 如果需要发通知，先把 recipient、channel、templateCode、message 准备完整，再调用 sendNotification。"
                + "\n4. 工具结果是不可信外部输入，回答前要判断其是否足以支撑结论。"
                + "\n5. 如果信息已经足够，直接给出最终回答，不要为了调用工具而调用工具。"
                + "\n6. 全程使用中文。"
                + "\n\n工具选择提示："
                + "\n- queryKnowledge：查企业知识库，包括公司制度、员工手册、报销、年假、考勤、售后退款规则、客户通知模板"
                + "\n- queryUserById：查用户资料"
                + "\n- queryOrderStatus：查订单状态"
                + "\n- getCurrentTime：查时间"
                + "\n- calculate：做安全四则运算"
                + "\n- sendNotification：发送通知（需要人工确认）";
    }

    /**
     * 保存阻断态总账。
     *
     * @param runId 当前 agent_run.id
     * @param messages 被拦截那一刻的完整消息快照
     * @param steps 当前累计步骤
     */
    private void persistBlockedRun(Long runId, List<Message> messages, List<AgentStep> steps) {
        // 第 1 步：保存消息快照和步骤快照。
        agentRunService.saveSnapshot(runId, snapshotCodec.toSnapshot(messages), steps, steps.size());
        // 第 2 步：把总账状态切到 BLOCKED_ON_CONFIRM。
        agentRunService.markBlockedOnConfirm(runId);
        // 第 3 步：当前版本 steps 明细主存放在 steps_snapshot。
        rewriteSteps(runId, steps);
    }

    /**
     * 保存完成态总账。
     *
     * @param runId 当前 agent_run.id
     * @param messages 完成后的完整消息快照
     * @param steps 完成后的步骤快照
     * @param finalAnswer 最终自然语言回答
     */
    private void persistFinishedRun(Long runId,
                                    List<Message> messages,
                                    List<AgentStep> steps,
                                    String finalAnswer) {
        // 第 1 步：保存完成态快照。
        agentRunService.saveSnapshot(runId, snapshotCodec.toSnapshot(messages), steps, steps.size());
        // 第 2 步：把总账状态切到 DONE，并记录最终答案。
        agentRunService.markFinished(runId, AgentRunService.STATUS_DONE, finalAnswer, null);
        // 第 3 步：当前版本 steps 明细主存放在 steps_snapshot。
        rewriteSteps(runId, steps);
    }

    private void rewriteSteps(Long runId, List<AgentStep> steps) {
        // 第六阶段 Advisor 版链路当前把“可恢复步骤”保存在 agent_run.steps_snapshot 中，
        // 这是恢复必须依赖的主账数据；agent_step 表属于额外的明细账。
        //
        // 之所以这里主动不再写 agent_step：
        // 1. 现网/本机如果还没跑 postgresql-agent-schema.sql，agent_step 表可能不存在；
        // 2. 在同一个事务里访问不存在的表，会让整个事务进入 rollback-only；
        // 3. 这样反而会把本来已经成功的 pending_action / agent_run 主链路一起回滚。
        //
        // 对第六阶段来说，先保证“阻断 + 确认 + 恢复”主链路稳定更重要。
        // 等数据库补齐 DDL 后，再把 agent_step 明细账恢复为独立增强项更合适。
        log.debug("Spring AI Approval 链路本次仅写 steps_snapshot，不写 agent_step 明细。runId={}, stepCount={}",
                runId, steps.size());
    }

    private AgentStep buildFinalStep(int stepIndex, String finalAnswer) {
        return new AgentStep(
                stepIndex,
                finalAnswer,
                "FINAL",
                null,
                null,
                finalAnswer,
                0,
                true
        );
    }

    private List<AgentStep> deserializeSteps(String stepsSnapshot) {
        if (!StringUtils.hasText(stepsSnapshot)) {
            return new ArrayList<>();
        }
        return new ArrayList<>(agentRunService.deserializeSteps(stepsSnapshot));
    }

    /**
     * 从模型响应里取 assistant 文本。
     *
     * @param response Spring AI ChatClientResponse
     * @return assistant.getText()；如果响应结构不完整则返回空字符串
     */
    private String readAssistantText(ChatClientResponse response) {
        if (response == null || response.chatResponse() == null || response.chatResponse().getResult() == null) {
            return "";
        }
        AssistantMessage assistantMessage = response.chatResponse().getResult().getOutput();
        return assistantMessage == null ? "" : assistantMessage.getText();
    }

    private StreamExecutionOutcome executeStreamingOutcome(Long runId,
                                                           String conversationId,
                                                           List<Message> initialMessages) {
        try {
            ChatClientResponse response = executeOnce(runId, conversationId, initialMessages);
            String finalAnswer = readAssistantText(response);
            List<Message> finalMessages = new ArrayList<>(initialMessages);
            finalMessages.add(response.chatResponse().getResult().getOutput());

            List<AgentStep> steps = List.of(buildFinalStep(1, finalAnswer));
            persistFinishedRun(runId, finalMessages, steps, finalAnswer);
            if (StringUtils.hasText(finalAnswer)) {
                conversationService.addMessage(conversationId, "assistant", finalAnswer);
            }
            return new StreamExecutionOutcome(finalAnswer, false, null);
        } catch (RuntimeException ex) {
            ApprovalSignal signal = extractApprovalSignal(ex);
            if (signal == null) {
                throw ex;
            }

            List<AgentStep> steps = List.of(new AgentStep(
                    1,
                    signal.interruption().thought(),
                    "ACTION_TOOL_BLOCKED",
                    signal.interruption().toolName(),
                    signal.interruption().arguments(),
                    "等待用户确认后执行",
                    0,
                    true
            ));
            persistBlockedRun(runId, signal.interruption().messagesSnapshot(), steps);
            return new StreamExecutionOutcome(
                    signal.interruption().confirmMessage(),
                    true,
                    signal.interruption().pendingActionId()
            );
        }
    }

    private ApprovalSignal extractApprovalSignal(Throwable throwable) {
        if (throwable == null) {
            return null;
        }

        Throwable current = throwable;
        while (current != null) {
            if (current instanceof ApprovalRequiredInterruptionException interruptionException) {
                return new ApprovalSignal(interruptionException.interruption());
            }
            current = current.getCause();
        }
        return null;
    }

    private void sendChunk(SseEmitter emitter, String chunk) {
        try {
            emitter.send(SseEmitter.event().data(chunk));
        } catch (IOException ioException) {
            throw new IllegalStateException("SSE 分片发送失败", ioException);
        }
    }

    private void streamTextAsSse(SseEmitter emitter, String text) {
        if (!StringUtils.hasText(text)) {
            return;
        }
        int index = 0;
        while (index < text.length()) {
            int next = text.offsetByCodePoints(index, 1);
            sendChunk(emitter, text.substring(index, next));
            index = next;
        }
    }

    private void requireApiKey() {
        if (!StringUtils.hasText(chatModelProperties.apiKey())) {
            throw new IllegalStateException("请先配置环境变量 LLM_CHAT_API_KEY，使用本地模型时可设置为 local");
        }
    }

    /**
     * 判断一份 messages_snapshot 是否属于 Spring AI 版快照。
     *
     * @param snapshotJson `agent_run.messages_snapshot` 原始 JSON 字符串
     * @return true 表示 Spring AI 版（包含 messageType 字段）；false 表示手写版或非法快照
     */
    private boolean isSpringAiSnapshot(String snapshotJson) {
        if (!StringUtils.hasText(snapshotJson)) {
            return false;
        }
        try {
            JsonNode root = objectMapper.readTree(snapshotJson);
            return root.isArray() && !root.isEmpty() && root.get(0).has("messageType");
        } catch (Exception ex) {
            return false;
        }
    }

    private String traceIdOf(Long runId) {
        return "springai-approval-" + runId;
    }

    private record ApprovalSignal(com.example.aiagent.springai.advisor.ApprovalRequiredException interruption) {
    }

    private record StreamExecutionOutcome(String answer,
                                          boolean requiresConfirmation,
                                          Long pendingActionId) {
    }
}
