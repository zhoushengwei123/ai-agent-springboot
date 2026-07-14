package com.example.aiagent.agent;

import com.example.aiagent.config.AgentProperties;
import com.example.aiagent.config.ChatModelProperties;
import com.example.aiagent.dto.AgentStep;
import com.example.aiagent.entity.PendingActionEntity;
import com.example.aiagent.token.TokenBudgetManager;
import com.example.aiagent.token.TokenBudgetSnapshot;
import com.example.aiagent.tool.AiTool;
import com.example.aiagent.tool.ToolRegistry;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.client.RestClient;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * ReAct Agent 循环执行器（第六阶段步骤 1 核心）。
 *
 * 职责：
 *   执行 ReAct 循环本身——while 循环、调用模型、执行工具、收集 trace。
 *
 * 作用边界（重要）：
 *   AgentExecutor 只管"循环本身"，不管业务（不写会话、不写审计、不管权限）。
 *   业务层由 ReActAgentService 负责。
 *   这种"算法和编排分离"是企业代码的标准做法：
 *     - 引擎可单测（不依赖数据库、不依赖 Spring 容器）
 *     - 业务可替换（同一套引擎能套在不同业务上）
 *
 * 协作：
 *   - 读 ChatModelProperties：拿模型地址、apiKey、temperature
 *   - 读 AgentProperties：拿 maxIterations、allowActionToolInLoop
 *   - 调 ToolRegistry：执行具体工具
 *   - 调 PendingActionService（通过回调）：动作型工具拦截时由业务层处理
 *
 * ReAct 表达方式（已和用户确认）：
 *   原生 Function Calling。Thought = message.content，Action = tool_calls。
 *   不教模型特殊文本格式，复用已有 ToolRegistry 的 schema 体系。
 *
 * 结束信号（已和用户确认）：
 *   主路径：模型某一轮没返回 tool_calls → 视为 Final Answer，结束循环。
 *   备路径：模型调用 finish() 工具 → 也结束循环（提高鲁棒性）。
 *   兜底：达到 maxIterations → 强制收尾（带原因说明）。
 */
@Slf4j
@Component
public class AgentExecutor {

    /** finish 工具名，模型调用它表示"我决定结束"。 */
    public static final String FINISH_TOOL = "finish";

    /** OpenAI tool_calls 字段的反序列化类型。 */
    private static final TypeReference<List<Map<String, Object>>> TOOL_CALLS_TYPE = new TypeReference<>() {
    };

    private final ChatModelProperties chatModelProperties;
    private final ToolRegistry toolRegistry;
    private final AgentProperties agentProperties;
    private final ObjectMapper objectMapper;
    private final RestClient.Builder restClientBuilder;
    /**
     * 第 2 阶段新增：工具执行网关。
     *
     * AgentExecutor 不再直接调用 toolRegistry.execute(...)，而是通过 ToolGateway 执行。
     * ToolGateway 在执行前做治理检查（权限/风险），执行后归一化结果/异常，
     * 让 AgentExecutor 不再需要 try-catch 包着工具调用。
     */
    private final com.example.aiagent.agent.tool.ToolGateway toolGateway;
    /** Token Budget 门禁：在每一轮真正请求模型前检查输入，并累计本 Run 的实际/保守用量。 */
    private final TokenBudgetManager tokenBudgetManager;

    /**
     * 构造注入。
     *
     * 全部依赖都通过构造方法传入，符合企业项目"不 new 依赖、用 Spring 注入"的规矩。
     */
    public AgentExecutor(ChatModelProperties chatModelProperties,
                         ToolRegistry toolRegistry,
                         AgentProperties agentProperties,
                         ObjectMapper objectMapper,
                         RestClient.Builder restClientBuilder,
                         com.example.aiagent.agent.tool.ToolGateway toolGateway,
                         TokenBudgetManager tokenBudgetManager) {
        this.chatModelProperties = chatModelProperties;
        this.toolRegistry = toolRegistry;
        this.agentProperties = agentProperties;
        this.objectMapper = objectMapper;
        this.restClientBuilder = restClientBuilder;
        // 第 2 阶段新增：工具执行网关。
        // AgentExecutor 从此只管"循环编排"，工具治理（权限/校验/异常归一化）交给 ToolGateway。
        // 这与 Spring AI 2.0 把工具执行从 ChatModel 移到 ToolCallingAdvisor 的思想一致。
        this.toolGateway = toolGateway;
        this.tokenBudgetManager = tokenBudgetManager;
    }

    /**
     * 执行一次完整 ReAct 循环。
     *
     * 这是 AgentExecutor 对外暴露的唯一入口。
     * 业务层（ReActAgentService）把 messages 和回调传进来，拿回完整结果。
     *
     * @param input  循环输入（见 AgentExecutionInput）
     * @param callbacks 循环过程中需要业务层介入时的回调（见 AgentCallbacks）
     * @return 完整执行结果（见 AgentExecutionResult）
     */
    public AgentExecutionResult execute(AgentExecutionInput input, AgentCallbacks callbacks) {
        // 复制一份 messages，避免污染调用方传进来的列表（防御性拷贝，企业代码基本动作）。
        List<Map<String, Object>> messages = new ArrayList<>(input.messages());

        // trace 收集器：每走一步追加一条 AgentStep。
        List<AgentStep> steps = new ArrayList<>();

        // ★ 第六阶段步骤 2 新增：支持恢复时的 iteration 起点。
        // 新建 run 时 iterationOffset=0，从第 1 轮开始。
        // 恢复 run 时 iterationOffset 来自 agent_run 快照，
        // 从 N+1 轮开始（避免重复扣 maxIterations 配额）。
        int startIteration = input.iterationOffset() != null ? input.iterationOffset() : 0;
        int maxIterationsTotal = startIteration + agentProperties.getMaxIterations();
        int accumulatedRunTokens = 0;

        // 第 1 步：进入主循环。每个 iteration = 一次 Thought → Action → Observation。
        //
        // 循环退出条件（三种，任一满足立即退出）：
        //   a) 模型这一轮没返回 tool_calls → 已经给出 Final Answer（最理想）
        //   b) 模型调用了 finish 工具 → 显式结束（提高鲁棒性）
        //   c) 达到 maxIterationsTotal → 强制截断（兜底）
        for (int iteration = startIteration + 1; iteration <= maxIterationsTotal; iteration++) {

            long stepStart = System.currentTimeMillis();

            // 第 2 步：请求模型，带上 tools schema（让模型能选择调工具）。
            //
            // 注意：每一轮都带 tools，因为 Agent 的本质就是"每一步都可以再调工具"。
            // 和 ToolCallingChatService 不同——那里第二次 callModel 是 withTools=false，
            // 强制收尾；这里没有强制收尾，让模型自己决定。
            ModelCall modelCall = callModel(messages, true);
            accumulatedRunTokens += modelCall.consumedTokens();

            // 第 2.1 步：轮数上限只能防“循环次数”失控；这里再防“单轮上下文巨大”导致的成本失控。
            // Provider 没有返回 usage 时，consumedTokens 会保守地按“输入估算 + 输出预留”累计。
            if (accumulatedRunTokens > tokenBudgetManager.maxAgentRunTokens()) {
                String budgetAnswer = "本次任务已达到累计 Token 预算（"
                        + tokenBudgetManager.maxAgentRunTokens()
                        + "），系统已停止继续推理。请缩小问题范围或拆分成多个子任务。";
                steps.add(new AgentStep(
                        iteration, "", "TRUNCATED", null, null, budgetAnswer,
                        System.currentTimeMillis() - stepStart, false
                ));
                return new AgentExecutionResult(
                        budgetAnswer, steps, false, true, null,
                        snapshotMessages(messages), "TOKEN_BUDGET_EXCEEDED"
                );
            }
            JsonNode response = modelCall.response();

            // 第 3 步：取出模型本轮 message（包含 content + 可能的 tool_calls）。
            JsonNode assistantMessage = response.path("choices").path(0).path("message");
            String thought = readThought(assistantMessage);
            JsonNode toolCalls = assistantMessage.path("tool_calls");

            // 第 4 步：判断这一轮有没有要执行的工具调用。
            boolean hasToolCalls = toolCalls.isArray() && !toolCalls.isEmpty();

            // 第 5 步：主路径——没有 tool_calls，说明模型给出了最终答案，循环结束。
            //
            // 这是最理想的退出路径：模型自己判断"信息够了，不用再调工具"。
            if (!hasToolCalls) {
                String finalAnswer = extractAssistantContent(response);
                steps.add(new AgentStep(
                        iteration, thought, "FINAL",
                        null, null, finalAnswer,
                        System.currentTimeMillis() - stepStart, true
                ));
                log.info("Agent 正常结束 iteration={}, thought={}", iteration, truncate(thought, 80));
                // finished=true, truncated=false
                return new AgentExecutionResult(
                        finalAnswer, steps, true, false, null,
                        snapshotMessages(messages), "FINAL_ANSWER"
                );
            }

            // 第 6 步：把模型本轮的 assistant tool_calls 消息追加回 messages。
            //
            // 这是 OpenAI 协议的要求：tool 消息必须紧跟在对应的 assistant tool_calls 后面。
            // 不追加的话，后面拼接的 tool 结果消息就找不到归属。
            messages.add(buildAssistantToolCallMessage(assistantMessage));

            // 第 7 步：逐个执行模型本轮请求的工具调用。
            //
            // 一轮里模型可能并发请求多个工具（OpenAI 协议允许 tool_calls 是数组）。
            // 本步骤先按顺序执行（学习阶段，简单可控）；步骤 2 再考虑并发。
            //
            // 在这一步里要处理四种情况：
            //   7.1 普通查询型工具 → 直接执行，结果作为 Observation
            //   7.2 动作型工具 → 交给业务层回调（创建 pending_action），立即结束循环
            //   7.3 finish 工具 → 模型显式结束，参数里就是最终答案
            //   7.4 工具异常 → 转成"错误 Observation"喂回去，让模型自己决定要不要重试
            for (JsonNode toolCall : toolCalls) {
                String toolCallId = readToolCallId(toolCall);
                String toolName = readToolName(toolCall);
                JsonNode arguments = readToolArguments(toolCall);

                // 第 7.3 步：finish 工具 —— 模型显式调用表示"我决定结束"。
                //
                // 为什么会有 finish：有些模型在"信息够了"时不会自然停止，
                // 而是会反复调工具。给它一个 finish 工具能引导它显式收尾。
                // finish 的参数格式：{"answer": "...最终答案..."}
                if (FINISH_TOOL.equals(toolName)) {
                    String finalAnswer = arguments.path("answer").asText(thought);
                    steps.add(new AgentStep(
                            iteration, thought, "FINAL",
                            FINISH_TOOL, arguments, finalAnswer,
                            System.currentTimeMillis() - stepStart, true
                    ));
                    log.info("Agent 通过 finish() 工具结束 iteration={}", iteration);
                    return new AgentExecutionResult(
                            finalAnswer, steps, true, false, null,
                            snapshotMessages(messages), "FINISH_TOOL"
                    );
                }

                // 第 7.2 步：动作型工具拦截检查。
                //
                // 第 2 阶段改造：不再直接调 toolRegistry.getTool()，
                // 改用 ToolGateway.riskLevelOf() 查风险等级。
                // 如果是动作型工具（ACTION）且配置不允许循环里执行 → 走业务回调，
                // 由业务层创建 pending_action，然后立即结束整个循环。
                com.example.aiagent.agent.tool.ToolRiskLevel riskLevel = toolGateway.riskLevelOf(toolName);
                if (riskLevel == com.example.aiagent.agent.tool.ToolRiskLevel.ACTION
                        && !agentProperties.isAllowActionToolInLoop()) {
                    // 动作型工具拦截需要拿工具对象生成确认提示，这里仍从 ToolRegistry 取（只读操作，合理）。
                    AiTool tool = toolRegistry.getTool(toolName);
                    log.info("Agent 拦截动作型工具 toolName={}, iteration={}", toolName, iteration);
                    PendingActionEntity pending = callbacks.onActionToolBlocked(
                            toolCallId, toolName, arguments, tool.buildConfirmMessage(arguments)
                    );
                    steps.add(new AgentStep(
                            iteration, thought, "ACTION_TOOL_BLOCKED",
                            toolName, arguments, "等待用户确认后执行",
                            System.currentTimeMillis() - stepStart, true
                    ));
                    // finished=false（任务没真正完成，等用户确认）
                    return new AgentExecutionResult(
                            pending.getConfirmMessage(), steps, false, false, pending.getId(),
                            snapshotMessages(messages), "BLOCKED_ON_CONFIRM"
                    );
                }

                // 第 7.1 + 7.4 步：执行工具（第 2 阶段改造：改用 ToolGateway）。
                //
                // 关键变化（对比 v1）：
                //   v1：直接 toolRegistry.execute()，自己 try-catch 把异常转成 ToolRunResult。
                //   v2：调 ToolGateway.execute()，治理 + 执行 + 异常归一化都在 ToolGateway 里完成。
                //       AgentExecutor 不再需要 try-catch，直接查 result.isSuccess()。
                //
                // 为什么这样改（核心面试故事）：
                //   把"工具治理"从 AgentExecutor（执行器）里解耦到 ToolGateway（网关）。
                //   这与 Spring AI 2.0 把工具执行从 ChatModel 移到 ToolCallingAdvisor 的思想一致。
                //   AgentExecutor 只管"循环编排"，工具怎么执行、失败了怎么处理，交给 ToolGateway。
                com.example.aiagent.agent.tool.ToolExecutionResult toolResult = toolGateway.execute(
                        new com.example.aiagent.agent.tool.ToolExecutionRequest(
                                toolCallId, toolName, arguments, input.conversationId(), null, null));

                // 记录这一步的 trace（无论成功失败都记，便于排查）。
                String observation = toolResult.isSuccess()
                        ? toolResult.result()
                        : toolResult.errorMessage();
                steps.add(new AgentStep(
                        iteration, thought,
                        toolResult.isSuccess() ? "TOOL" : "ERROR",
                        toolName, arguments,
                        observation,
                        System.currentTimeMillis() - stepStart,
                        toolResult.isSuccess()
                ));

                // 第 8 步：把 Observation 作为 tool 消息追加回 messages。
                //
                // 即使工具失败了，也要把错误信息喂回去——这是 Agent 自愈能力的关键。
                // 现在 observation 已经是 ToolGateway 归一化后的字符串（含"工具执行失败："前缀）。
                messages.add(buildToolResultMessage(toolCallId, toolName, observation));
            }
            // for toolCall 结束 → 本轮所有工具调用都处理完 → 进入下一轮 iteration
        }

        // 第 9 步：循环达到 maxIterations 仍未结束 → 强制截断。
        //
        // 这是兜底机制。出现这种情况通常意味着：
        //   - 模型规划能力不足，越想越乱
        //   - 任务本身超过 Agent 能力上限
        //   - 用户用 Prompt 故意诱导无限循环
        //
        // 即使截断，也要给用户一个"诚实"的回答，说明是为什么停的。
        // 不能假装完成了。
        log.warn("Agent 达到最大循环次数 maxIterations={}, 强制截断", agentProperties.getMaxIterations());
        String truncatedAnswer = "已达到最大推理步数（" + agentProperties.getMaxIterations()
                + "），任务未能完成。请缩小问题范围或拆分成多个子任务。";
        return new AgentExecutionResult(
                truncatedAnswer, steps, false, true, null,
                snapshotMessages(messages), "MAX_ITERATIONS"
        );
    }

    private List<Map<String, Object>> snapshotMessages(List<Map<String, Object>> messages) {
        return new ArrayList<>(messages);
    }

    /**
     * 调用 OpenAI 兼容 Chat Completions 接口。
     *
     * 和 ToolCallingChatService.callModel 几乎一样，关键差别：
     * 1. Agent 每一轮都带 tools（让模型随时能继续调工具）。
     * 2. ★ 步骤 2 新增：每次调用前先做滑动窗口压缩（防 token 爆炸）。
     *
     * @param messages 当前要发给模型的消息列表（已经累积了历史 Thought/Action/Observation）
     * @param withTools 是否在请求体里带 tools schema（Agent 里几乎总是 true）
     * @return 模型返回的完整 JSON
     */
    private ModelCall callModel(List<Map<String, Object>> messages, boolean withTools) {
        // ★ 步骤 2 新增：滑动窗口压缩。
        // 注意：对"压缩后的副本"操作，不污染调用方传入的 messages（业务层还要用原 messages 做快照保存）。
        List<Map<String, Object>> messagesToSend = compressMessages(messages);

        List<Map<String, Object>> schemas = List.of();
        if (withTools) {
            // 工具 schema 列表 = 已有工具 + finish 工具（引导显式收尾）。
            List<Map<String, Object>> collected = new ArrayList<>(toolRegistry.getOpenAiToolSchemas());
            collected.add(buildFinishToolSchema());
            schemas = List.copyOf(collected);
        }

        // 第 2.1 步：滑动窗口只按消息数裁剪，无法识别“某条工具结果特别大”。
        // 因此在真正发 HTTP 前，再用统一 Token Budget 按消息正文 + 工具 Schema 预检。
        TokenBudgetSnapshot budgetSnapshot = tokenBudgetManager.requireMapMessages(
                "handwritten-agent", messagesToSend, schemas.size());

        Map<String, Object> requestBody = new LinkedHashMap<>();
        requestBody.put("model", chatModelProperties.model());
        // Agent 用低 temperature，保证多步决策稳定（高 temperature 会让模型乱选工具）。
        requestBody.put("temperature", chatModelProperties.temperature());
        // max_tokens 是单次输出上限；它和输入 Token Budget 共同防止 GLM-5.2 长上下文/长输出成本失控。
        requestBody.put("max_tokens", chatModelProperties.maxOutputTokens());
        requestBody.put("stream", false);
        requestBody.put("messages", messagesToSend);  // ← 用压缩后的副本

        if (withTools) {
            requestBody.put("tools", schemas);
            requestBody.put("tool_choice", "auto");
        }

        RestClient restClient = restClientBuilder
                .baseUrl(chatModelProperties.baseUrl())
                .defaultHeader("Authorization", "Bearer " + chatModelProperties.apiKey())
                .defaultHeader("Content-Type", MediaType.APPLICATION_JSON_VALUE)
                .build();

        JsonNode response = restClient.post()
                .uri("/chat/completions")
                .body(requestBody)
                .retrieve()
                .body(JsonNode.class);

        if (response == null) {
            throw new IllegalStateException("大模型响应为空");
        }
        int consumedTokens = tokenBudgetManager.recordOpenAiCompatibleUsage(
                "handwritten-agent", response, budgetSnapshot);
        return new ModelCall(response, consumedTokens);
    }

    /**
     * ★ 步骤 2 新增：滑动窗口压缩。
     *
     * 规则（OpenAI 协议铁律）：
     *   - system 消息（messages[0]）永远保留
     *   - 原始 user 消息（messages[1]，如果是 user role）永远保留
     *   - assistant tool_calls 和它对应的 tool 结果必须成对删除（破坏配对会报 400）
     *   - 只保留最近 K 组 [assistant(tool_calls) → tool × N]
     *
     * 为什么用简单的"对"而不是精确解析：
     *   OpenAI 协议里一次 assistant 可能带多个 tool_calls，
     *   对应多个连续的 tool 消息。精确配对解析很复杂。
     *   学习阶段用"保留前 2 条 + 后 K*2 条"的近似策略，
     *   覆盖 95% 场景（单工具调用占绝大多数）。
     *   企业级实现可以用专门的 MessageWindow 工具类做精确配对。
     *
     * 不压缩的情况：
     *   messages 长度 ≤ 2 + keepLastTurns*2 时，直接返回副本（不裁剪）
     *
     * @param messages 当前累积的完整 messages
     * @return 压缩后的副本（不是原列表的 view，是新 ArrayList）
     */
    private List<Map<String, Object>> compressMessages(List<Map<String, Object>> messages) {
        int keepLastTurns = agentProperties.getKeepLastTurns();
        // 系统消息 + 原始 user 占 2 条，每轮约 2 条（assistant tool_calls + tool 结果）
        int keepTail = keepLastTurns * 2;
        int threshold = 2 + keepTail;

        if (messages.size() <= threshold) {
            // 不需要压缩，返回副本（保持"不污染原列表"的契约）。
            return new ArrayList<>(messages);
        }

        List<Map<String, Object>> compressed = new ArrayList<>();
        // 保留前 2 条（system + 原始 user）。
        compressed.add(messages.get(0));
        if (messages.size() > 1) {
            compressed.add(messages.get(1));
        }
        // 保留最后 keepTail 条（最近 K 轮）。
        int startFrom = messages.size() - keepTail;
        for (int i = startFrom; i < messages.size(); i++) {
            compressed.add(messages.get(i));
        }

        log.debug("滑动窗口压缩 messages: {} → {}", messages.size(), compressed.size());
        return compressed;
    }

    /**
     * 构造 finish 工具 schema。
     *
     * 为什么不把 finish 注册到 ToolRegistry：
     *   ToolRegistry 的工具是"真实执行的 Java 工具"。
     *   finish 不是真工具，它只是一个"结束信号"。
     *   所以单独构造它的 schema，在 AgentExecutor 里识别处理。
     */
    private Map<String, Object> buildFinishToolSchema() {
        return Map.of(
                "type", "function",
                "function", Map.of(
                        "name", FINISH_TOOL,
                        "description", "当你已经收集到足够信息可以给用户最终回答时，调用此工具结束任务。",
                        "parameters", Map.of(
                                "type", "object",
                                "properties", Map.of(
                                        "answer", Map.of(
                                                "type", "string",
                                                "description", "给用户的最终自然语言回答"
                                        )
                                ),
                                "required", List.of("answer")
                        )
                )
        );
    }

    /**
     * 读取模型本轮的 Thought（message.content）。
     *
     * 在 ReAct 模式里，content 承载模型的"思考过程"。
     * 模型有时候 content 为 null（直接给 tool_calls），此时返回空字符串便于前端展示。
     */
    private String readThought(JsonNode assistantMessage) {
        JsonNode content = assistantMessage.path("content");
        return content.isTextual() ? content.asText() : "";
    }

    /**
     * 把模型本轮的 assistant tool_calls 消息转成 Map，追加回 messages。
     *
     * 必须保留 tool_calls 原结构，OpenAI 协议要求后续的 tool 消息能匹配上。
     */
    private Map<String, Object> buildAssistantToolCallMessage(JsonNode assistantMessage) {
        Map<String, Object> message = new LinkedHashMap<>();
        message.put("role", "assistant");
        JsonNode content = assistantMessage.path("content");
        message.put("content", content.isTextual() ? content.asText() : null);
        message.put("tool_calls", objectMapper.convertValue(
                assistantMessage.path("tool_calls"), TOOL_CALLS_TYPE
        ));
        return message;
    }

    /**
     * 构造工具执行结果（Observation）消息。
     */
    private Map<String, Object> buildToolResultMessage(String toolCallId, String toolName, String toolResult) {
        Map<String, Object> message = new LinkedHashMap<>();
        message.put("role", "tool");
        message.put("tool_call_id", toolCallId);
        message.put("name", toolName);
        message.put("content", toolResult);
        return message;
    }

    /**
     * 读取 tool_call.id（少数本地模型不返回，用 UUID 兜底）。
     */
    private String readToolCallId(JsonNode toolCall) {
        JsonNode id = toolCall.path("id");
        if (id.isTextual() && StringUtils.hasText(id.asText())) {
            return id.asText();
        }
        return "call_" + UUID.randomUUID();
    }

    /**
     * 读取工具名（必须存在，否则属于不可恢复的协议错误）。
     */
    private String readToolName(JsonNode toolCall) {
        JsonNode name = toolCall.path("function").path("name");
        if (!name.isTextual() || !StringUtils.hasText(name.asText())) {
            throw new IllegalStateException("模型返回的 tool_call 缺少 function.name：" + toolCall);
        }
        return name.asText();
    }

    /**
     * 读取工具参数。兼容字符串和对象两种格式（OpenAI 协议松散，本地实现各异）。
     */
    private JsonNode readToolArguments(JsonNode toolCall) {
        JsonNode arguments = toolCall.path("function").path("arguments");
        if (arguments.isMissingNode() || arguments.isNull()) {
            return objectMapper.createObjectNode();
        }
        if (arguments.isObject()) {
            return arguments;
        }
        if (!arguments.isTextual() || !StringUtils.hasText(arguments.asText())) {
            return objectMapper.createObjectNode();
        }
        try {
            return objectMapper.readTree(arguments.asText());
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("模型返回的工具参数不是合法 JSON：" + arguments.asText(), exception);
        }
    }

    /**
     * 从模型普通响应里提取最终回答 content。
     */
    private String extractAssistantContent(JsonNode response) {
        JsonNode content = response.path("choices").path(0).path("message").path("content");
        if (!content.isTextual()) {
            throw new IllegalStateException("大模型响应缺少 choices[0].message.content：" + response);
        }
        return content.asText();
    }

    /**
     * 截断字符串到指定长度，用于日志（避免日志被超长 thought 刷屏）。
     */
    private String truncate(String text, int max) {
        if (text == null || text.length() <= max) {
            return text;
        }
        return text.substring(0, max) + "...";
    }

    /**
     * 工具执行结果（成功 / 失败二选一）。
     *
     * 私有内部记录，仅 AgentExecutor 内部使用。
     */
    private record ToolRunResult(String result, String error) {
    }

    /** 一轮模型请求的原始响应与本轮应计入 Run Budget 的 Token 数。 */
    private record ModelCall(JsonNode response, int consumedTokens) {
    }
}
