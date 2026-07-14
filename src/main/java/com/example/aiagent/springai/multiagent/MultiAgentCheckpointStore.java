package com.example.aiagent.springai.multiagent;

import com.example.aiagent.entity.AgentRunEntity;
import com.example.aiagent.mapper.AgentRunMapper;
import com.example.aiagent.springai.multiagent.dto.MultiAgentTraceStep;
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
 * 第九阶段多 Agent supervisor 图的 checkpoint 持久化适配层。
 *
 * <p>设计原则和第七阶段完全一致：
 * 不新增一套“multi_agent_run”表，而是继续把 LangGraph4j 的恢复链路落到 `agent_run`。
 * 这样你能清楚看到一件事：
 * “单 Agent / Workflow / Multi-Agent” 三种模式虽然编排层不同，但运行总账完全可以统一。
 */
@Component
@RequiredArgsConstructor
public class MultiAgentCheckpointStore {

    private final AgentRunMapper agentRunMapper;
    private final ObjectMapper objectMapper;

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
            throw new IllegalStateException("反序列化多 Agent checkpoint 失败，runId=" + runId, exception);
        }
    }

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
            throw new IllegalStateException("保存多 Agent checkpoint 失败，runId=" + runId, exception);
        }
    }

    @Transactional
    public void saveTrace(Long runId, List<MultiAgentTraceStep> trace) {
        AgentRunEntity entity = getRun(runId);
        try {
            entity.setStepsSnapshot(objectMapper.writeValueAsString(trace));
            entity.setUpdatedAt(LocalDateTime.now());
            agentRunMapper.updateById(entity);
        } catch (Exception exception) {
            throw new IllegalStateException("保存多 Agent trace 失败，runId=" + runId, exception);
        }
    }

    @Transactional(readOnly = true)
    public List<MultiAgentTraceStep> loadTrace(Long runId) {
        AgentRunEntity entity = getRun(runId);
        if (!StringUtils.hasText(entity.getStepsSnapshot())) {
            return List.of();
        }
        try {
            return objectMapper.readValue(entity.getStepsSnapshot(),
                    new TypeReference<List<MultiAgentTraceStep>>() {
                    });
        } catch (Exception exception) {
            throw new IllegalStateException("反序列化多 Agent trace 失败，runId=" + runId, exception);
        }
    }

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
