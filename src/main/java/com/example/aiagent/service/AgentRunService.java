package com.example.aiagent.service;

import com.example.aiagent.dto.AgentStep;
import com.example.aiagent.entity.AgentRunEntity;
import com.example.aiagent.mapper.AgentRunMapper;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

/**
 * Agent 状态持久化服务（第六阶段步骤 2 新增）。
 *
 * 职责边界：
 *   只负责 agent_run 表的 CRUD 和 messages/steps 的序列化反序列化。
 *   不负责跑循环（那是 AgentExecutor），也不负责业务编排（那是 ReActAgentService）。
 *
 * 协作：
 *   被 ReActAgentService 调用：每轮循环结束、拦截动作型工具、完成时，都通过本服务持久化。
 *   被 ReActAgentService.resume() 调用：恢复时读取快照。
 *
 * 状态机流转：
 *   createRun() → RUNNING
 *   markBlockedOnConfirm() → BLOCKED_ON_CONFIRM（拦截动作型工具）
 *   markRunning() → RUNNING（恢复开始）
 *   markFinished(status) → DONE / TRUNCATED / FAILED
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AgentRunService {

    /** agent_run 状态常量，避免散落字符串。 */
    public static final String STATUS_RUNNING = "RUNNING";
    public static final String STATUS_BLOCKED = "BLOCKED_ON_CONFIRM";
    public static final String STATUS_DONE = "DONE";
    public static final String STATUS_TRUNCATED = "TRUNCATED";
    public static final String STATUS_FAILED = "FAILED";

    private final AgentRunMapper agentRunMapper;
    private final ObjectMapper objectMapper;

    /**
     * 创建一个新的 agent_run（status=RUNNING）。
     *
     * @param conversationId 关联的会话 ID
     * @return 已保存的实体（id 已回填）
     */
    @Transactional
    public AgentRunEntity createRun(String conversationId) {
        AgentRunEntity entity = new AgentRunEntity();
        entity.setConversationId(conversationId);
        entity.setStatus(STATUS_RUNNING);
        entity.setIterationOffset(0);
        LocalDateTime now = LocalDateTime.now();
        entity.setCreatedAt(now);
        entity.setUpdatedAt(now);
        agentRunMapper.insert(entity);
        log.info("创建 agent_run id={}, conversationId={}", entity.getId(), conversationId);
        return entity;
    }

    /**
     * 保存 messages 和 steps 快照（每轮循环结束、或拦截动作型工具时调用）。
     *
     * @param runId           agent_run id
     * @param messages        当前累积的 messages
     * @param steps           当前累积的 steps
     * @param iterationOffset 下次恢复时从第几轮开始
     */
    @Transactional
    public void saveSnapshot(Long runId,
                             List<Map<String, Object>> messages,
                             List<AgentStep> steps,
                             int iterationOffset) {
        AgentRunEntity entity = agentRunMapper.selectById(runId);
        if (entity == null) {
            throw new IllegalStateException("agent_run 不存在，id=" + runId);
        }
        try {
            entity.setMessagesSnapshot(objectMapper.writeValueAsString(messages));
            entity.setStepsSnapshot(objectMapper.writeValueAsString(steps));
            entity.setIterationOffset(iterationOffset);
            entity.setUpdatedAt(LocalDateTime.now());
            agentRunMapper.updateById(entity);
        } catch (Exception e) {
            throw new IllegalStateException("保存 agent_run 快照失败", e);
        }
    }

    /** 标记为 BLOCKED_ON_CONFIRM（拦截动作型工具时调用）。 */
    @Transactional
    public void markBlockedOnConfirm(Long runId) {
        updateStatus(runId, STATUS_BLOCKED);
    }

    /** 标记为 RUNNING（恢复开始时调用）。 */
    @Transactional
    public void markRunning(Long runId) {
        updateStatus(runId, STATUS_RUNNING);
    }

    /**
     * 标记为终态（DONE / TRUNCATED / FAILED）。
     *
     * @param runId       agent_run id
     * @param status      终态状态（DONE / TRUNCATED / FAILED）
     * @param finalAnswer 最终回答（DONE/TRUNCATED 时填）
     * @param errorMessage 失败原因（FAILED 时填）
     */
    @Transactional
    public void markFinished(Long runId, String status, String finalAnswer, String errorMessage) {
        AgentRunEntity entity = agentRunMapper.selectById(runId);
        if (entity == null) {
            throw new IllegalStateException("agent_run 不存在，id=" + runId);
        }
        entity.setStatus(status);
        if (finalAnswer != null) {
            entity.setFinalAnswer(finalAnswer);
        }
        if (errorMessage != null) {
            entity.setErrorMessage(errorMessage);
        }
        entity.setUpdatedAt(LocalDateTime.now());
        agentRunMapper.updateById(entity);
        log.info("agent_run 结束 id={}, status={}", runId, status);
    }

    /** 读取 agent_run（恢复时用）。 */
    @Transactional(readOnly = true)
    public AgentRunEntity getById(Long runId) {
        AgentRunEntity entity = agentRunMapper.selectById(runId);
        if (entity == null) {
            throw new IllegalStateException("agent_run 不存在，id=" + runId);
        }
        return entity;
    }

    /** 从快照反序列化 messages。 */
    public List<Map<String, Object>> deserializeMessages(String snapshot) {
        try {
            return objectMapper.readValue(snapshot, new TypeReference<List<Map<String, Object>>>() {});
        } catch (Exception e) {
            throw new IllegalStateException("反序列化 messages 快照失败", e);
        }
    }

    /** 从快照反序列化 steps。 */
    public List<AgentStep> deserializeSteps(String snapshot) {
        try {
            return objectMapper.readValue(snapshot, new TypeReference<List<AgentStep>>() {});
        } catch (Exception e) {
            throw new IllegalStateException("反序列化 steps 快照失败", e);
        }
    }

    /** 内部：只更新 status 字段。 */
    private void updateStatus(Long runId, String status) {
        AgentRunEntity entity = agentRunMapper.selectById(runId);
        if (entity == null) {
            throw new IllegalStateException("agent_run 不存在，id=" + runId);
        }
        entity.setStatus(status);
        entity.setUpdatedAt(LocalDateTime.now());
        agentRunMapper.updateById(entity);
    }
}
