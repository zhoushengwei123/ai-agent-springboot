package com.example.aiagent.customer.agent;

import com.example.aiagent.customer.agent.dto.CustomerAgentActionChatResponse;
import com.example.aiagent.customer.agent.dto.CustomerAgentChatRequest;
import com.example.aiagent.customer.agent.dto.CustomerAgentChatResponse;
import com.example.aiagent.customer.agent.dto.CustomerAgentToolCallingResponse;
import com.example.aiagent.customer.agent.graph.CustomerServiceAgentGraphService;
import com.example.aiagent.customer.agent.graph.dto.AgentGraphRequest;
import com.example.aiagent.customer.agent.graph.dto.AgentGraphResponse;
import com.example.aiagent.customer.agent.graph.dto.AgentGraphResumeRequest;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 阶段 4.5 统一客服 Agent Chat HTTP 入口。
 *
 * <p>这个 Controller 对外只暴露一个接口：{@code POST /api/v1/cs/agent/chat}。
 * 它负责接收 HTTP JSON、触发参数校验、调用 {@link CustomerAgentChatService}，
 * 不负责写意图识别规则、不负责查询订单、不负责拼接 RAG Prompt，也不直接操作 Mapper。
 * 这些业务动作都集中在 Service，保证 HTTP 层保持薄而清晰。</p>
 *
 * <p>为什么阶段 4.5 先做这个入口：
 * 阶段 2、3、4 已经分别完成意图识别、RAG、售后业务接口，但用户不应该分别调用三个接口。
 * 统一 Agent Chat 让外部只发送一条自然语言消息，内部自动完成路由、查询、回答和必要的人工接管。</p>
 */
@RestController
@RequiredArgsConstructor
@RequestMapping(value = "/api/v1/cs/agent", produces = MediaType.APPLICATION_JSON_VALUE + ";charset=UTF-8")
public class CustomerAgentChatController {

    private final CustomerAgentChatService agentChatService;
    private final CustomerAgentToolCallingService toolCallingService;
    private final CustomerAgentActionChatService actionChatService;
    private final CustomerServiceAgentGraphService agentGraphService;

    /**
     * 统一客服 Agent Chat。
     *
     * <p>接口：http://localhost:18081/api/v1/cs/agent/chat</p>
     *
     * <p>body：</p>
     *
     * <pre>{@code
     * {
     *   "tenantId": 1,
     *   "customerId": 1,
     *   "channelType": "WEB",
     *   "messageText": "物流三天没更新了，再不处理我就投诉到 12315",
     *   "knowledgeSpaceId": 12,
     *   "topK": 5,
     *   "minSimilarity": 0.1
     * }
     * }</pre>
     *
     * <p>这个接口会完成：意图识别、风险判断、会话消息落库、RAG 或电商售后查询、必要时创建最小工单。</p>
     */
    @PostMapping(value = "/chat", consumes = MediaType.APPLICATION_JSON_VALUE)
    public CustomerAgentChatResponse chat(@Valid @RequestBody CustomerAgentChatRequest request) {
        // 第 1 步：接收并校验 HTTP body。
        // request 是 Spring 从 JSON body 反序列化出来的 DTO；
        // @Valid 已经确保 tenantId、customerId、messageText 不为空，其它字段是可选上下文。
        CustomerAgentChatRequest command = request;

        // 第 2 步：调用统一 Agent 编排服务。
        // Service 内部会按顺序完成：租户/客户校验、会话创建或复用、意图识别、路由、业务查询、消息/工单落库。
        CustomerAgentChatResponse response = agentChatService.chat(command);

        // 第 3 步：返回统一响应。
        // response.answer 是最终回答；intent 是阶段 2 识别结果；toolResults 是阶段 4/RAG 调用明细；
        // ticketId/ticketNo 表示是否创建了人工接管工单；trace 用于调试 Agent 路由。
        return response;
    }

    /**
     * Spring AI Tool Calling 版统一客服 Agent Chat。
     *
     * <p>接口：http://localhost:18081/api/v1/cs/agent/chat-tool-calling</p>
     *
     * <p>body：</p>
     *
     * <pre>{@code
     * {
     *   "tenantId": 1,
     *   "customerId": 1,
     *   "channelType": "WEB",
     *   "messageText": "帮我查一下订单 RO-000001 的物流到哪里了",
     *   "knowledgeSpaceId": 12,
     *   "topK": 5,
     *   "minSimilarity": 0.1
     * }
     * }</pre>
     *
     * <p>这个接口是阶段 5.5 的核心：它不再由 Java if/else 固定路由，
     * 而是把 RAG、订单、物流、退款资格、工单分流暴露为 Spring AI {@code @Tool}，
     * 由模型在受控边界内自主选择工具，ToolCallingAdvisor 自动执行工具并回填给模型生成最终回答。</p>
     */
    @PostMapping(value = "/chat-tool-calling", consumes = MediaType.APPLICATION_JSON_VALUE)
    public CustomerAgentToolCallingResponse chatWithToolCalling(@Valid @RequestBody CustomerAgentChatRequest request) {
        // 第 1 步：接收并校验 HTTP body。
        // tenantId/customerId/messageText 仍由 @Valid 校验；模型不能伪造这些安全上下文。
        CustomerAgentChatRequest command = request;

        // 第 2 步：调用阶段 5.5 Tool Calling Service。
        // Service 内部会设置工具上下文、调用 ChatClient.tools(customerAgentTools)，并写入用户/AI 消息。
        CustomerAgentToolCallingResponse response = toolCallingService.chat(command);

        // 第 3 步：返回模型自主工具编排后的最终回答。
        // response.toolResults 展示本轮模型实际触发了哪些工具。
        return response;
    }

    /**
     * 阶段 5.6 Human Approval 版统一客服 Agent Chat。
     *
     * <p>接口：http://localhost:18081/api/v1/cs/agent/chat-with-actions</p>
     *
     * <p>body：</p>
     *
     * <pre>{@code
     * {
     *   "tenantId": 1,
     *   "customerId": 1,
     *   "channelType": "WEB",
     *   "messageText": "我要退掉订单 RO-000010，质量问题",
     *   "orderNo": "RO-000010",
     *   "knowledgeSpaceId": 12,
     *   "topK": 5,
     *   "minSimilarity": 0.1
     * }
     * }</pre>
     *
     * <p>这个接口在 5.5 的纯只读 Tool Calling 基础上，额外挂载了「动作请求工具」
     * （proposeCreateAfterSales、proposeIssueCoupon、proposeCreateInvoice）。
     * 模型遇到退款/发券/开票等需求时，会自主生成待确认动作（cs_business_action + cs_pending_action），
     * 但<b>不会真的执行</b>；真正的执行要等用户确认或主管审批通过后由 {@code BusinessActionExecutor} 触发。
     * 这是阶段 5.6 Human Approval / pending_action 安全动作链路的核心入口。</p>
     *
     * <p>响应比 5.5 多出 {@code pendingActions} 字段：本轮生成的待确认动作列表，
     * 前端要据此展示「确认按钮」并调用 {@code /api/v1/cs/pending-actions/{id}/confirm}。</p>
     */
    @PostMapping(value = "/chat-with-actions", consumes = MediaType.APPLICATION_JSON_VALUE)
    public CustomerAgentActionChatResponse chatWithActions(@Valid @RequestBody CustomerAgentChatRequest request) {
        // 第 1 步：接收并校验 HTTP body。
        // 和 5.5 共用同一个请求 DTO，tenantId/customerId/messageText 仍由 @Valid 校验；
        // orderNo 是可选的订单号授权白名单种子，售后/开票动作工具只能在该白名单内操作。
        CustomerAgentChatRequest command = request;

        // 第 2 步：调用阶段 5.6 Action Chat Service。
        // Service 内部会同时挂载只读工具和动作请求工具，让模型自主决定查询还是提议动作。
        CustomerAgentActionChatResponse response = actionChatService.chat(command);

        // 第 3 步：返回模型自主编排后的最终回答 + 待确认动作列表。
        // response.pendingActions 是本轮生成的 pending_action 摘要；
        // response.toolResults 同时包含只读工具结果和动作提议，前端可统一渲染工具链。
        return response;
    }

    /**
     * 阶段 5.7 LangGraph4j AgentGraph 入口。
     *
     * <p>接口：http://localhost:18081/api/v1/cs/agent/chat-graph</p>
     *
     * <p>body：</p>
     *
     * <pre>{@code
     * {
     *   "tenantId": 1,
     *   "customerId": 1,
     *   "channelType": "WEB",
     *   "messageText": "我要退掉订单 RO-000001，商品有质量问题",
     *   "orderNo": "RO-000001",
     *   "knowledgeSpaceId": 12
     * }
     * }</pre>
     *
     * <p>这个接口把客服 Agent 从 5.5/5.6 的「单轮 ChatClient + 工具」升级为基于 LangGraph4j
     * StateGraph 的可中断/可恢复/可审计 AgentGraph。第 9.5 阶段加入结构化多意图任务总账、
     * 完整性门禁和确定性 Agent/Tool 白名单；响应新增 taskPlan/taskResults/taskSummary/outcome。
     * 返回值的 status 字段：
     * <ul>
     *   <li>{@code DONE} —— 图一次性走完，answer 是最终回答。</li>
     *   <li>{@code BLOCKED_ON_CONFIRM} —— 卡在 ApprovalGate，pendingActions 非空，
     *       需要调用 /api/v1/cs/pending-actions/{id}/confirm 确认；
     *       确认成功后 BusinessActionExecutor 会自动回调恢复图（也可手动调 /chat-graph/resume）。</li>
     *   <li>{@code FAILED} —— 图执行异常。</li>
     * </ul>
     * </p>
     */
    @PostMapping(value = "/chat-graph", consumes = MediaType.APPLICATION_JSON_VALUE)
    public AgentGraphResponse chatWithGraph(@Valid @RequestBody AgentGraphRequest request) {
        // 第 1 步：接收并校验 HTTP body（tenantId/customerId/messageText 由 @Valid 校验）。
        AgentGraphRequest command = request;
        // 第 2 步：启动 AgentGraph。Service 内部会创建 agent_run、编译并 invoke 图、检测 interrupt。
        AgentGraphResponse response = agentGraphService.start(command);
        // 第 3 步：返回图执行结果（DONE/BLOCKED_ON_CONFIRM/FAILED）。
        return response;
    }

    /**
     * 阶段 5.7 AgentGraph 手动恢复入口（备用）。
     *
     * <p>接口：http://localhost:18081/api/v1/cs/agent/chat-graph/resume</p>
     *
     * <p>body：</p>
     *
     * <pre>{@code
     * {
     *   "tenantId": 1,
     *   "pendingActionId": 121
     * }
     * }</pre>
     *
     * <p>正常情况下图的恢复由 BusinessActionExecutor 在动作执行成功后自动回调触发，
     * <b>不需要前端手动调这个接口</b>。这个接口用于：调试、补偿（自动回调失败时手动重试）、
     * 或前端主动查询恢复后的最终结果。</p>
     */
    @PostMapping(value = "/chat-graph/resume", consumes = MediaType.APPLICATION_JSON_VALUE)
    public AgentGraphResponse resumeGraph(@Valid @RequestBody AgentGraphResumeRequest request) {
        AgentGraphResumeRequest command = request;
        // 第 9.5 阶段安全修复：手动恢复必须把 tenantId 一并传入 Service，校验 pending/action/conversation
        // 三处租户归属；不能只凭一个可枚举的 pendingActionId 恢复其它租户工作流。
        AgentGraphResponse response = agentGraphService.resumeAfterApproval(command.tenantId(), command.pendingActionId());
        // resumeAfterApproval 在动作非 AgentGraph 发起时可能返回 null，这里兜底。
        if (response == null) {
            response = new AgentGraphResponse(
                    "该动作不是 AgentGraph 发起的，无需恢复图。", null, null,
                    AgentGraphResponse.STATUS_DONE, java.util.Map.of(),
                    java.util.List.of(), java.util.List.of(), java.util.Map.of(),
                    java.util.Map.of(), java.util.List.of(), java.util.Map.of(),
                    java.util.Map.of(), java.util.List.of(), java.util.Map.of(), "SUCCESS", null, null
            );
        }
        return response;
    }
}
