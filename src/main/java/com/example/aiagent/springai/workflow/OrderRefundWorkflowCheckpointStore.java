package com.example.aiagent.springai.workflow;

import com.example.aiagent.entity.AgentRunEntity;
import com.example.aiagent.mapper.AgentRunMapper;
import com.example.aiagent.springai.workflow.dto.WorkflowStepTrace;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.bsc.langgraph4j.checkpoint.Checkpoint;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;

/**
 * 第七阶段 Workflow 的持久化适配层。
 *
 * <p>为什么不直接上 LangGraph4j 官方的 PostgresSaver：
 * 本项目前面 6 个阶段已经把“可恢复执行”的主账统一沉淀到 `agent_run`。
 * 第七阶段如果再单开一张全新的 workflow_run/checkpoint 表，学习成本会被表结构噪音稀释。
 * 所以这里刻意做一个“LangGraph4j Checkpoint ↔ agent_run”适配层，让你能看清：
 * Workflow 引擎和现有业务总账如何衔接。</p>
 *
 * <p>字段分工：</p>
 * <ul>
 *   <li>`agent_run.messages_snapshot`：保存 LangGraph4j checkpoint 列表</li>
 *   <li>`agent_run.steps_snapshot`：保存工作流节点状态快照</li>
 *   <li>`agent_run.final_answer`：保存最终给用户的总结</li>
 * </ul>
 */
@Component
@RequiredArgsConstructor
public class OrderRefundWorkflowCheckpointStore {

    private final AgentRunMapper agentRunMapper;
    private final ObjectMapper objectMapper;

    /**
     * 从 `agent_run.messages_snapshot` 读取整条 Workflow 的 checkpoint 链。
     *
     * 注意这里读出来的不是“最后一个点”，而是一组 `Checkpoint` 列表。
     * LangGraph4j 内部可能会维护多个 checkpoint 片段，所以要按它要求的结构完整恢复。
     *
     * @param runId 本次工作流运行主键
     * @return 可直接喂回 LangGraph4j 的 checkpoint 列表
     */
    @Transactional(readOnly = true)
    public LinkedList<Checkpoint> loadCheckpoints(Long runId) {
        AgentRunEntity entity = getRun(runId);
        if (!StringUtils.hasText(entity.getMessagesSnapshot())) {
            return new LinkedList<>();
        }
        try {
            List<Map<String, Object>> rawList = objectMapper.readValue(
                    entity.getMessagesSnapshot(),
                    new TypeReference<List<Map<String, Object>>>() {
                    }
            );
            LinkedList<Checkpoint> checkpoints = new LinkedList<>();
            for (Map<String, Object> raw : rawList) {
                checkpoints.add(Checkpoint.builder()
                        .id(stringValue(raw.get("id")))
                        .nodeId(stringValue(raw.get("nodeId")))
                        .nextNodeId(stringValue(raw.get("nextNodeId")))
                        .state(castState(raw.get("state")))
                        .build());
            }
            return checkpoints;
        } catch (Exception exception) {
            throw new IllegalStateException("反序列化 LangGraph4j checkpoint 失败，runId=" + runId, exception);
        }
    }

    /**
     * 把 LangGraph4j 当前维护的 checkpoint 列表保存回 `agent_run.messages_snapshot`。
     *
     * 为什么不是单独存一条“当前节点”：
     * 因为真正的可恢复执行不仅要知道停在哪，还要知道完整状态快照。
     * LangGraph4j 已经把这些信息封装进 `Checkpoint`，这里不要擅自简化。
     */
    @Transactional
    public void saveCheckpoints(Long runId, LinkedList<Checkpoint> checkpoints) {
        AgentRunEntity entity = getRun(runId);
        List<Map<String, Object>> rawList = new ArrayList<>();
        for (Checkpoint checkpoint : checkpoints) {
            Map<String, Object> raw = new LinkedHashMap<>();
            raw.put("id", checkpoint.getId());
            raw.put("nodeId", checkpoint.getNodeId());
            raw.put("nextNodeId", checkpoint.getNextNodeId());
            raw.put("state", checkpoint.getState());
            rawList.add(raw);
        }
        try {
            entity.setMessagesSnapshot(objectMapper.writeValueAsString(rawList));
            entity.setUpdatedAt(LocalDateTime.now());
            agentRunMapper.updateById(entity);
        } catch (Exception exception) {
            throw new IllegalStateException("保存 LangGraph4j checkpoint 失败，runId=" + runId, exception);
        }
    }

    /**
     * 保存给前端展示和接口返回用的步骤轨迹快照。
     *
     * checkpoint 负责“图如何恢复”；
     * steps_snapshot 负责“人如何看懂当前流程跑到了哪里”。
     * 两者不能混为一谈，所以这里单独存一份。
     */
    @Transactional
    public void saveSteps(Long runId, List<WorkflowStepTrace> steps) {
        AgentRunEntity entity = getRun(runId);
        try {
            entity.setStepsSnapshot(objectMapper.writeValueAsString(steps));
            entity.setUpdatedAt(LocalDateTime.now());
            agentRunMapper.updateById(entity);
        } catch (Exception exception) {
            throw new IllegalStateException("保存 Workflow 步骤快照失败，runId=" + runId, exception);
        }
    }

    /**
     * 读取步骤轨迹快照。
     *
     * 主要给三处使用：
     * - `buildResponseFromRun(...)` 组装接口响应
     * - 恢复执行前继续沿用之前的步骤状态
     * - 失败收口时把某个节点改成 FAILED
     */
    @Transactional(readOnly = true)
    public List<WorkflowStepTrace> loadSteps(Long runId) {
        AgentRunEntity entity = getRun(runId);
        if (!StringUtils.hasText(entity.getStepsSnapshot())) {
            return List.of();
        }
        try {
            return objectMapper.readValue(entity.getStepsSnapshot(), new TypeReference<List<WorkflowStepTrace>>() {
            });
        } catch (Exception exception) {
            throw new IllegalStateException("反序列化 Workflow 步骤快照失败，runId=" + runId, exception);
        }
    }

    /**
     * 按 runId 获取 `agent_run`。
     *
     * 这里集中做一次“没有这条 run 就报错”，避免每个公开方法重复判空。
     */
    private AgentRunEntity getRun(Long runId) {
        AgentRunEntity entity = agentRunMapper.selectById(runId);
        if (entity == null) {
            throw new IllegalStateException("agent_run 不存在，runId=" + runId);
        }
        return entity;
    }

    private String stringValue(Object value) {
        return value == null ? null : value.toString();
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> castState(Object state) {
        if (state instanceof Map<?, ?> map) {
            return (Map<String, Object>) map;
        }
        return Map.of();
    }
}
