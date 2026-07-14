package com.example.aiagent.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;

/**
 * agent_run 表 Entity（第六阶段步骤 2 新增）。
 *
 * 作用：
 *   一次完整的 Agent 执行。支持"暂停"和"恢复"。
 *   动作型工具被拦截时，把当前 messages 快照存进 messages_snapshot，
 *   用户确认后从快照恢复继续跑循环。
 *
 * 状态机（5 个状态）：
 *   RUNNING              Agent 正在跑循环
 *   BLOCKED_ON_CONFIRM   等待用户确认某个动作型工具
 *   DONE                 正常完成（Final Answer）
 *   TRUNCATED            达到 maxIterations 被截断
 *   FAILED               不可恢复异常
 *
 * 字段映射：
 *   id                BIGSERIAL，自增主键
 *   conversationId    关联 chat_session.id
 *   status            当前状态
 *   messagesSnapshot  messages 数组的 JSON 字符串（恢复用）
 *   stepsSnapshot     steps 数组的 JSON 字符串（恢复时接着累积）
 *   iterationOffset   恢复时从第几轮开始循环
 *   finalAnswer       最终回答
 *   errorMessage      失败原因
 *   createdAt/UpdatedAt 时间戳
 */
@TableName("agent_run")
public class AgentRunEntity {

    @TableId(type = IdType.AUTO)
    private Long id;

    private String conversationId;

    private String status;

    private String messagesSnapshot;

    private String stepsSnapshot;

    private Integer iterationOffset;

    private String finalAnswer;

    private String errorMessage;

    private LocalDateTime createdAt;

    private LocalDateTime updatedAt;

    // ==================== getter / setter ====================

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }

    public String getConversationId() { return conversationId; }
    public void setConversationId(String conversationId) { this.conversationId = conversationId; }

    public String getStatus() { return status; }
    public void setStatus(String status) { this.status = status; }

    public String getMessagesSnapshot() { return messagesSnapshot; }
    public void setMessagesSnapshot(String messagesSnapshot) { this.messagesSnapshot = messagesSnapshot; }

    public String getStepsSnapshot() { return stepsSnapshot; }
    public void setStepsSnapshot(String stepsSnapshot) { this.stepsSnapshot = stepsSnapshot; }

    public Integer getIterationOffset() { return iterationOffset; }
    public void setIterationOffset(Integer iterationOffset) { this.iterationOffset = iterationOffset; }

    public String getFinalAnswer() { return finalAnswer; }
    public void setFinalAnswer(String finalAnswer) { this.finalAnswer = finalAnswer; }

    public String getErrorMessage() { return errorMessage; }
    public void setErrorMessage(String errorMessage) { this.errorMessage = errorMessage; }

    public LocalDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(LocalDateTime createdAt) { this.createdAt = createdAt; }

    public LocalDateTime getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(LocalDateTime updatedAt) { this.updatedAt = updatedAt; }
}
