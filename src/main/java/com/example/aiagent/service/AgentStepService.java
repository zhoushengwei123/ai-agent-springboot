package com.example.aiagent.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.example.aiagent.dto.AgentStep;
import com.example.aiagent.entity.AgentStepEntity;
import com.example.aiagent.mapper.AgentStepMapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;

/**
 * Agent 单步 trace 持久化服务（第 5 阶段）。
 *
 * <p>职责边界：
 * 本服务只负责把内存里的 AgentStep 转成 agent_step 表记录，以及按 runId 查询回放。
 * 它不负责执行工具、不负责调用模型，也不负责判断 stopReason。</p>
 *
 * <p>为什么单独建 Service：
 * Controller/Executor 不应该直接依赖 Mapper。Mapper 是数据库细节，Service 才是业务语义。
 * 这样后续如果 agent_step 改成批量写入、异步写入或写到日志系统，上层调用点不用变。</p>
 */
@Service
@RequiredArgsConstructor
public class AgentStepService {

    private final AgentStepMapper agentStepMapper;
    private final ObjectMapper objectMapper;

    /**
     * 保存单条 Agent 步骤。
     *
     * @param agentRunId 关联的 agent_run.id
     * @param traceId    本次 run 的 traceId；学习阶段用 UUID，后续可接 Micrometer trace/span
     * @param step       内存 trace DTO
     */
    @Transactional
    public void saveStep(Long agentRunId, String traceId, AgentStep step) {
        AgentStepEntity entity = new AgentStepEntity();
        entity.setAgentRunId(agentRunId);
        entity.setStepIndex(step.stepIndex());
        entity.setThought(step.thought());
        entity.setActionType(step.actionType());
        entity.setToolName(step.toolName());
        entity.setArgumentsJson(toJson(step));
        entity.setObservation(step.observation());
        entity.setDurationMs(step.durationMs());
        entity.setSuccess(step.success());
        entity.setTraceId(traceId);
        entity.setCreatedAt(LocalDateTime.now());
        agentStepMapper.insert(entity);
    }

    /**
     * 按 runId 查询步骤明细，用于接口回放。
     *
     * @param agentRunId agent_run.id
     * @return 按 step_index 升序排列的数据库明细
     */
    @Transactional(readOnly = true)
    public List<AgentStepEntity> listByRunId(Long agentRunId) {
        return agentStepMapper.selectList(
                new LambdaQueryWrapper<AgentStepEntity>()
                        .eq(AgentStepEntity::getAgentRunId, agentRunId)
                        .orderByAsc(AgentStepEntity::getStepIndex)
                        .orderByAsc(AgentStepEntity::getId)
        );
    }

    /**
     * 把 JsonNode 参数转成字符串。
     *
     * <p>为什么失败时返回 null：
     * trace 不能反过来影响主流程。工具已经执行完，即使参数审计字段序列化失败，
     * 也不应该让用户请求整体失败。</p>
     */
    private String toJson(AgentStep step) {
        if (step.arguments() == null) {
            return null;
        }
        try {
            return objectMapper.writeValueAsString(step.arguments());
        } catch (Exception ignored) {
            return null;
        }
    }
}
