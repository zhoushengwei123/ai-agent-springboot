package com.example.aiagent.customer.agent.graph.checkpoint;

import com.example.aiagent.entity.AgentRunEntity;
import com.example.aiagent.mapper.AgentRunMapper;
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
 * 阶段 5.7 客服 AgentGraph 的 checkpoint 持久化层。
 *
 * <p>这个类是 LangGraph4j checkpoint 与项目 {@code agent_run} 表之间的「适配层」。
 * 不直接用 LangGraph4j 官方的 PostgresSaver，是为了让 5.7 的可恢复执行继续沉淀到
 * 项目统一的「运行总账」{@code agent_run}，和前 6 个阶段保持同一套模型。</p>
 *
 * <p>字段分工（与 workflow 包一致）：
 * <ul>
 *   <li>{@code agent_run.messages_snapshot} —— 保存 LangGraph4j checkpoint 列表（图恢复用）</li>
 *   <li>{@code agent_run.final_answer} —— 保存最终回答（图完成后写入）</li>
 *   <li>{@code agent_run.error_message} —— 失败原因</li>
 * </ul>
 * 5.7 不使用 {@code steps_snapshot}（workflow 专属）；节点轨迹放在图状态的 {@code trace} 字段里，
 * 已经被 checkpoint 序列化包含，不需要单独存。</p>
 *
 * <p>协作对象：
 * {@link AgentRunMapper} 读写 agent_run；
 * {@link ObjectMapper} 序列化/反序列化 checkpoint 列表。</p>
 */
@Component
@RequiredArgsConstructor
public class CustomerAgentGraphCheckpointStore {

    private final AgentRunMapper agentRunMapper;
    private final ObjectMapper objectMapper;

    /**
     * 从 {@code agent_run.messages_snapshot} 读取整条 AgentGraph 的 checkpoint 链。
     *
     * <p>调用时机：LangGraph4j 恢复执行前。
     * 返回的是完整 checkpoint 列表（不是单个），LangGraph4j 内部会自己挑最新点恢复。</p>
     *
     * @param runId 本次 agent_run 主键。
     * @return 可直接喂回 LangGraph4j 的 checkpoint 列表；无记录时返回空链表。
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
            throw new IllegalStateException("反序列化 AgentGraph checkpoint 失败，runId=" + runId, exception);
        }
    }

    /**
     * 把 LangGraph4j 当前维护的 checkpoint 列表保存回 {@code agent_run.messages_snapshot}。
     *
     * <p>调用时机：图每次新增或更新 checkpoint 时。
     * 必须保存完整列表，因为可恢复执行需要完整状态快照，不只是「停在哪个节点」。</p>
     *
     * @param runId 本次 agent_run 主键。
     * @param checkpoints LangGraph4j 当前维护的 checkpoint 链。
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
            throw new IllegalStateException("保存 AgentGraph checkpoint 失败，runId=" + runId, exception);
        }
    }

    /**
     * 按 runId 获取 {@code agent_run} 实体。
     *
     * <p>集中做一次「没有这条 run 就报错」，避免每个公开方法重复判空。</p>
     *
     * @param runId agent_run 主键。
     * @return agent_run 实体。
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
