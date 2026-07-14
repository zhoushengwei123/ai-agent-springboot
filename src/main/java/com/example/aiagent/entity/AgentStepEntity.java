package com.example.aiagent.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.time.LocalDateTime;

/**
 * agent_step 表 Entity（第 5 阶段：Spring AI 版 ReAct Trace）。
 *
 * <p>职责：
 * 记录一次 agent_run 里的单步推理轨迹。agent_run 更像“一次任务的总账”，
 * agent_step 则是“每一步 Action/Observation 的明细账”。线上排查 Agent 问题时，
 * 只看最终回答通常不够，必须能按 runId 回放模型什么时候调了哪个工具、参数是什么、
 * 工具返回了什么、是否失败、耗时多少。</p>
 *
 * <p>作用边界：
 * 本类只做数据库字段映射，不承载业务逻辑。插入、查询、序列化由 AgentStepService 负责；
 * ReAct 循环如何产生步骤由 SpringAiReActExecutor 负责。</p>
 *
 * <p>为什么不复用 dto.AgentStep 直接落表：
 * dto.AgentStep 是接口返回对象，字段类型里有 JsonNode；数据库表需要稳定的字符串列。
 * Entity 单独建模可以避免“接口字段调整”影响数据库结构。</p>
 */
@TableName("agent_step")
public class AgentStepEntity {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 关联 agent_run.id，用它把一次 Agent 执行下的所有步骤串起来。 */
    private Long agentRunId;

    /** 步骤序号，从 1 开始；同一个 run 内唯一。 */
    private Integer stepIndex;

    /** 模型本轮 assistant message 的 content，作为教学版 Thought 展示。 */
    private String thought;

    /** 动作类型：TOOL / FINAL / ERROR / ACTION_TOOL_BLOCKED / TRUNCATED。 */
    private String actionType;

    /** 工具名；非工具步骤为空。 */
    private String toolName;

    /** 模型生成的工具参数 JSON 字符串；非工具步骤为空。 */
    private String argumentsJson;

    /** 工具结果、错误信息或最终回答。 */
    private String observation;

    /** 本步骤耗时，单位毫秒。 */
    private Long durationMs;

    /** true 表示本步骤按预期完成；工具失败、截断等为 false。 */
    private Boolean success;

    /** Spring AI / Micrometer 侧可观测链路 ID。学习阶段先写 run 级 traceId，后续可接真实 span。 */
    private String traceId;

    private LocalDateTime createdAt;

    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
    }

    public Long getAgentRunId() {
        return agentRunId;
    }

    public void setAgentRunId(Long agentRunId) {
        this.agentRunId = agentRunId;
    }

    public Integer getStepIndex() {
        return stepIndex;
    }

    public void setStepIndex(Integer stepIndex) {
        this.stepIndex = stepIndex;
    }

    public String getThought() {
        return thought;
    }

    public void setThought(String thought) {
        this.thought = thought;
    }

    public String getActionType() {
        return actionType;
    }

    public void setActionType(String actionType) {
        this.actionType = actionType;
    }

    public String getToolName() {
        return toolName;
    }

    public void setToolName(String toolName) {
        this.toolName = toolName;
    }

    public String getArgumentsJson() {
        return argumentsJson;
    }

    public void setArgumentsJson(String argumentsJson) {
        this.argumentsJson = argumentsJson;
    }

    public String getObservation() {
        return observation;
    }

    public void setObservation(String observation) {
        this.observation = observation;
    }

    public Long getDurationMs() {
        return durationMs;
    }

    public void setDurationMs(Long durationMs) {
        this.durationMs = durationMs;
    }

    public Boolean getSuccess() {
        return success;
    }

    public void setSuccess(Boolean success) {
        this.success = success;
    }

    public String getTraceId() {
        return traceId;
    }

    public void setTraceId(String traceId) {
        this.traceId = traceId;
    }

    public LocalDateTime getCreatedAt() {
        return createdAt;
    }

    public void setCreatedAt(LocalDateTime createdAt) {
        this.createdAt = createdAt;
    }
}
