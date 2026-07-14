package com.example.aiagent.springai.advisor;

import com.example.aiagent.agent.tool.ToolGateway;
import com.example.aiagent.agent.tool.ToolRiskLevel;
import com.example.aiagent.entity.PendingActionEntity;
import com.example.aiagent.service.PendingActionService;
import com.example.aiagent.tool.AiTool;
import com.example.aiagent.tool.ToolRegistry;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.observation.ObservationRegistry;
import org.springframework.ai.chat.client.ChatClientRequest;
import org.springframework.ai.chat.client.ChatClientResponse;
import org.springframework.ai.chat.client.advisor.ToolCallingAdvisor;
import org.springframework.ai.chat.client.advisor.api.CallAdvisorChain;
import org.springframework.ai.chat.client.advisor.api.StreamAdvisorChain;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.model.tool.DefaultToolCallingManager;
import org.springframework.ai.model.tool.ToolCallingManager;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

/**
 * 第六阶段核心：Human Approval 自定义 Advisor。
 *
 * <p>职责：
 * 站在 Spring AI ToolCallingAdvisor 的“工具真正执行之前”这一刀口上，
 * 专门拦截动作型工具（如 sendNotification），把“马上执行”改成“先创建 pending_action，
 * 再把执行权交还给业务层，由用户确认后恢复”。</p>
 *
 * <p>为什么继承 ToolCallingAdvisor：
 * 第六阶段主纲的重点，不是“自己从零重写一个工具循环”，而是理解：
 * Spring AI 已经把工具调用循环框架化了，我们只需要在它暴露出来的扩展点上插入
 * 人工审批语义。
 *
 * ToolCallingAdvisor 的循环核心已经帮我们做好了：
 * 1. 把 tool schema 注入请求；
 * 2. 模型返回 tool_calls 后进入循环；
 * 3. 把工具结果重新喂回模型；
 * 4. 对流式调用做聚合和递归。
 *
 * 我们要做的，是只改“第 2 步和第 3 步之间”的那一小段：
 * - 如果是查询型工具：放行，继续走框架默认执行；
 * - 如果是动作型工具：阻断，创建 pending_action，并抛出中断异常。</p>
 *
 * <p>这正是 LangGraph interrupt() 思想在 Spring AI 里的落地：
 * - interrupt 点由 Advisor 负责发现；
 * - 中断状态由 pending_action + agent_run 负责保存；
 * - 恢复由业务层重新喂回 ToolResponseMessage 负责完成。</p>
 */
@Component
public class ApprovalRequiredAdvisor extends ToolCallingAdvisor {

    private final PendingActionService pendingActionService;
    private final ToolGateway toolGateway;
    private final ToolRegistry toolRegistry;
    private final ObjectMapper objectMapper;
    /**
     * 当前请求快照。
     *
     * <p>ToolCallingAdvisor 给 doAfterCall()/doAfterStream() 的扩展点只传 response，
     * 不直接传 request。为了在“工具执行前”既拿到模型返回的 assistant tool_calls，
     * 又拿到本轮原始 Prompt，我们在 doBeforeCall()/doBeforeStream() 里先把 request
     * 暂存下来，等 doAfterXxx() 再取。</p>
     *
     * <p>为什么这里接受 ThreadLocal：
     * 第六阶段关注点是 Approval 机制本身，不是做一个通用型 reactive request scope。
     * 同步链路完全安全；流式链路在 ToolCallingAdvisor 进入 doAfterStream() 前仍处在同一轮
     * 调用上下文里，足够覆盖本项目的学习场景。</p>
     */
    private final ThreadLocal<ChatClientRequest> currentRequest = new ThreadLocal<>();
    /**
     * 按 agentRunId 暂存最新一轮 request。
     *
     * <p>这是为流式链路准备的：
     * ToolCallingAdvisor 的 stream 递归过程中可能发生线程切换，单靠 ThreadLocal
     * 不能稳定拿到 doBeforeStream() 那一拍保存的 request。
     * 但 request.context() 里的 agentRunId 会透传到 response.context()，
     * 所以我们可以用 runId 当 key，把“这一轮对应的 Prompt 快照”存下来，
     * 到 doAfterStream() 再取回。</p>
     */
    private final ConcurrentMap<Long, ChatClientRequest> requestByRunId = new ConcurrentHashMap<>();

    public ApprovalRequiredAdvisor(PendingActionService pendingActionService,
                                   ToolGateway toolGateway,
                                   ToolRegistry toolRegistry,
                                   ObjectMapper objectMapper) {
        super(defaultToolCallingManager(),
                DEFAULT_TOOL_EXECUTION_ELIGIBILITY_CHECKER,
                DEFAULT_ORDER,
                true);
        this.pendingActionService = pendingActionService;
        this.toolGateway = toolGateway;
        this.toolRegistry = toolRegistry;
        this.objectMapper = objectMapper;
    }

    @Override
    protected ChatClientRequest doBeforeCall(ChatClientRequest request, CallAdvisorChain chain) {
        currentRequest.set(request);
        cacheRequest(request);
        return request;
    }

    /**
     * 同步调用拦截点。
     *
     * <p>执行时机非常关键：
     * ToolCallingAdvisor.adviseCall() 的顺序是：
     * 1. chain.nextCall(...) 真正调模型；
     * 2. doAfterCall(...)      给子类一个“模型已经返回，但工具还没执行”的扩展点；
     * 3. eligibilityChecker    判断是否继续执行工具；
     * 4. executeToolCalls()    真正执行工具。
     *
     * 所以我们在 doAfterCall() 里拦截，刚好能做到“看见 tool_calls，但还来得及踩刹车”。</p>
     */
    @Override
    protected ChatClientResponse doAfterCall(ChatClientResponse response, CallAdvisorChain chain) {
        interruptIfActionToolSelected(resolveRequest(response), response);
        return response;
    }

    @Override
    protected ChatClientRequest doBeforeStream(ChatClientRequest request, StreamAdvisorChain chain) {
        currentRequest.set(request);
        cacheRequest(request);
        return request;
    }

    /**
     * 流式调用拦截点。
     *
     * <p>流式模式下，ToolCallingAdvisor 会先把一整轮流输出聚合成 ChatClientResponse，
     * 然后再进入 doAfterStream()。这意味着我们虽然拿不到 token 级别的增量细节，
     * 但仍然能在“工具执行前”识别出动作型工具，并且向上抛出一个明确的中断信号。
     *
     * 业务层据此可以：
     * 1. 结束当前 SSE 流；
     * 2. 发一个 approval-required 事件；
     * 3. 保证客户端拿到的是“优雅中断”，不是一条莫名其妙的 500。</p>
     */
    @Override
    protected ChatClientResponse doAfterStream(ChatClientResponse response, StreamAdvisorChain chain) {
        interruptIfActionToolSelected(resolveRequest(response), response);
        return response;
    }

    @Override
    protected ChatClientResponse doFinalizeLoop(ChatClientResponse response, CallAdvisorChain chain) {
        removeCachedRequest(response);
        currentRequest.remove();
        return response;
    }

    @Override
    protected reactor.core.publisher.Flux<ChatClientResponse> doFinalizeLoopStream(
            reactor.core.publisher.Flux<ChatClientResponse> flux,
            StreamAdvisorChain chain) {
        return flux.doFinally(signalType -> currentRequest.remove());
    }

    @Override
    public String getName() {
        return "ApprovalRequiredAdvisor";
    }

    private void interruptIfActionToolSelected(ChatClientRequest request, ChatClientResponse response) {
        if (request == null) {
            return;
        }
        ChatResponse chatResponse = response.chatResponse();
        if (chatResponse == null || !chatResponse.hasToolCalls()) {
            return;
        }

        AssistantMessage assistantMessage = chatResponse.getResult().getOutput();
        if (assistantMessage == null || !assistantMessage.hasToolCalls()) {
            return;
        }

        for (AssistantMessage.ToolCall toolCall : assistantMessage.getToolCalls()) {
            String toolName = toolCall.name();
            ToolRiskLevel riskLevel = toolGateway.riskLevelOf(toolName);
            if (riskLevel != ToolRiskLevel.ACTION) {
                continue;
            }

            String conversationId = readConversationId(request.context());
            Long agentRunId = readAgentRunId(request.context());
            JsonNode arguments = readArguments(toolCall.arguments());
            String confirmMessage = buildConfirmMessage(toolName, arguments);

            PendingActionEntity pendingAction = pendingActionService.createPendingForRun(
                    conversationId,
                    agentRunId,
                    toolCall.id(),
                    toolName,
                    toolCall.arguments(),
                    confirmMessage
            );

            // 第 1 步：把当前 prompt 里的 messages 复制出来。
            // 这里已经包含了 system + history + 本轮之前的 tool 结果。
            List<Message> snapshot = new ArrayList<>(request.prompt().getInstructions());

            // 第 2 步：再把“刚刚返回的 assistant tool_calls”追加进去。
            // 这是恢复的关键：confirm 后只要再补一条 ToolResponseMessage，
            // 模型就能从这条 assistant action 接着往下推理，而不是从头再规划一次。
            snapshot.add(assistantMessage);

            removeCachedRequest(response);
            currentRequest.remove();
            throw new ApprovalRequiredInterruptionException(new ApprovalRequiredException(
                    agentRunId,
                    pendingAction.getId(),
                    confirmMessage,
                    List.copyOf(snapshot),
                    assistantMessage.getText(),
                    toolName,
                    arguments
            ));
        }
    }

    private String readConversationId(Map<String, Object> context) {
        Object conversationId = context.get(ApprovalRequiredAdvisorContext.CONVERSATION_ID);
        if (!StringUtils.hasText(String.valueOf(conversationId))) {
            throw new IllegalStateException("ApprovalRequiredAdvisor 缺少 conversationId 上下文");
        }
        return String.valueOf(conversationId);
    }

    private Long readAgentRunId(Map<String, Object> context) {
        Object runId = context.get(ApprovalRequiredAdvisorContext.AGENT_RUN_ID);
        if (runId instanceof Number number) {
            return number.longValue();
        }
        if (runId instanceof String text && StringUtils.hasText(text)) {
            return Long.parseLong(text);
        }
        throw new IllegalStateException("ApprovalRequiredAdvisor 缺少 agentRunId 上下文");
    }

    private JsonNode readArguments(String argumentsJson) {
        if (!StringUtils.hasText(argumentsJson)) {
            return objectMapper.createObjectNode();
        }
        try {
            return objectMapper.readTree(argumentsJson);
        } catch (Exception ex) {
            throw new IllegalStateException("动作型工具参数不是合法 JSON：" + argumentsJson, ex);
        }
    }

    private String buildConfirmMessage(String toolName, JsonNode arguments) {
        AiTool tool = toolRegistry.getTool(toolName);
        if (tool == null) {
            return "即将执行动作型工具：" + toolName + "，请确认是否继续？";
        }
        return tool.buildConfirmMessage(arguments);
    }

    private static ToolCallingManager defaultToolCallingManager() {
        return DefaultToolCallingManager.builder()
                .observationRegistry(ObservationRegistry.NOOP)
                .build();
    }

    private void cacheRequest(ChatClientRequest request) {
        try {
            requestByRunId.put(readAgentRunId(request.context()), request);
        } catch (Exception ignored) {
            // context 不完整时，让主流程继续，后续仍可回退到 ThreadLocal。
        }
    }

    private ChatClientRequest resolveRequest(ChatClientResponse response) {
        try {
            Long runId = readAgentRunId(response.context());
            ChatClientRequest request = requestByRunId.get(runId);
            if (request != null) {
                return request;
            }
        } catch (Exception ignored) {
        }
        return currentRequest.get();
    }

    private void removeCachedRequest(ChatClientResponse response) {
        try {
            requestByRunId.remove(readAgentRunId(response.context()));
        } catch (Exception ignored) {
        }
    }
}
