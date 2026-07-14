package com.example.aiagent.springai.agent;

import com.example.aiagent.dto.AgentRequest;
import com.example.aiagent.entity.AgentStepEntity;
import com.example.aiagent.service.AgentStepService;
import com.example.aiagent.springai.agent.dto.SpringAiAgentResponse;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.List;

/**
 * Spring AI 版 Agent 接口层（第六阶段 Human Approval 版）。
 *
 * <p>接口：
 * - POST /api/v2/agent/chat：同步运行 Spring AI Advisor 版 Agent
 * - POST /api/v2/agent/stream：流式运行，动作型工具触发时优雅中断
 * - POST /api/v2/agent/confirm/{pendingActionId}：确认后恢复执行
 * - GET  /api/v2/agent/runs/{runId}/steps：按 runId 回放 agent_step 明细</p>
 *
 * <p>为什么放在 springai.agent 包：
 * 本项目坚持双轨并存。旧 controller.AgentController 是手写版恢复链路；
 * 本类是 Spring AI Advisor 版，路径使用 /api/v2，避免学习阶段互相覆盖。</p>
 */
@RestController
@RequestMapping("/api/v2/agent")
@RequiredArgsConstructor
public class SpringAiAgentController {

    /**
     * 第六阶段 Spring AI Agent 业务编排服务。
     *
     * <p>Controller 层不直接关心：
     * - 如何创建 / 复用会话
     * - 如何保存 agent_run 快照
     * - 动作型工具为什么会被拦截
     * - confirm 后如何恢复
     *
     * 这些都属于业务编排逻辑，统一放到 Service。这样 Controller 的职责就很单纯：
     * 接收 HTTP 参数 -> 调业务方法 -> 返回 HTTP 响应。</p>
     */
    private final SpringAiApprovalAgentService springAiApprovalAgentService;

    /**
     * agent_step 明细查询服务。
     *
     * <p>虽然 `/chat` 和 `/confirm` 主链路当前主要依赖 `agent_run.steps_snapshot`，
     * 但这里仍保留“按 runId 回放步骤”的查询入口，方便后续数据库 DDL 完整时直接观察明细账。</p>
     */
    private final AgentStepService agentStepService;

    /**
     * Spring AI 版 Agent 聊天接口。
     *
     * <p>这就是 `/api/v2/agent/chat` 的 HTTP 入口。
     * 它本身不做复杂业务，只负责把请求体里的两个核心字段拆出来交给 Service：</p>
     *
     * <pre>
     * request.conversationId() -> 当前会话 ID（首次可为空）
     * request.message()        -> 用户本次输入的自然语言任务
     * </pre>
     *
     * @param request HTTP 请求体。
     *                - `conversationId`：多轮对话会话 ID。为空时后端会创建新会话。
     *                - `message`：用户本次输入，例如“请给 user:1 发通知”。
     * @return Spring AI Agent 的响应体。
     *         关键字段包括：
     *         - `runId`：本次执行总账 ID
     *         - `stopReason`：为什么停下来
     *         - `pendingActionId`：如果需要人工确认，这里会返回待确认动作 ID
     */
    @PostMapping(value = "/chat", produces = MediaType.APPLICATION_JSON_VALUE + ";charset=UTF-8")
    public SpringAiAgentResponse chat(@Valid @RequestBody AgentRequest request) {
        // 第 1 步：把 HTTP 层 DTO 中真正有业务意义的两个字段传给 Service。
        // 这里不直接把整个 request 对象继续往下传，是为了让 Service 不和 HTTP 层耦合。
        return springAiApprovalAgentService.chat(request.conversationId(), request.message());
    }

    /**
     * Spring AI 版 Agent 流式接口。
     *
     * <p>返回格式仍是 SSE。
     * 当链路命中动作型工具且需要人工确认时，服务端不会粗暴断开连接，
     * 而是先推送一个 `approval-required` 事件，再以 `[DONE]` 正常收尾。</p>
     */
    @PostMapping(value = "/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE + ";charset=UTF-8")
    public SseEmitter stream(@Valid @RequestBody AgentRequest request) {
        return springAiApprovalAgentService.stream(request.conversationId(), request.message());
    }

    /**
     * 第六阶段新增：确认 pending_action 后恢复 Spring AI Agent。
     *
     * <p>这个方法对应 `/api/v2/agent/confirm/{pendingActionId}`。
     * 调用时机是：
     * 1. 用户先调用 `/chat`
     * 2. 响应里拿到 `pendingActionId`
     * 3. 用户确认后，再调用本接口继续执行</p>
     *
     * @param pendingActionId 路径参数，表示“要确认哪一条待确认动作”。
     *                        例如 `12` 表示确认 `pending_action.id=12` 这条记录。
     * @return 恢复后的最新 Agent 结果。
     *         如果恢复后又遇到新的动作型工具，这里会再次返回新的 `pendingActionId`。
     */
    @PostMapping(value = "/confirm/{pendingActionId}",
            produces = MediaType.APPLICATION_JSON_VALUE + ";charset=UTF-8")
    public SpringAiAgentResponse confirm(@PathVariable Long pendingActionId) {
        // 第 1 步：把 URL 里的 pendingActionId 交给 Service。
        // 真正的“执行工具 + 恢复快照 + 组装最终响应”都在 Service 层完成。
        return springAiApprovalAgentService.confirm(pendingActionId);
    }

    /**
     * 回放某次 Spring AI Agent 执行的步骤明细。
     *
     * @param runId agent_run.id
     * @return agent_step 表中的明细记录
     */
    @GetMapping(value = "/runs/{runId}/steps", produces = MediaType.APPLICATION_JSON_VALUE + ";charset=UTF-8")
    public List<AgentStepEntity> listSteps(@PathVariable Long runId) {
        return agentStepService.listByRunId(runId);
    }
}
