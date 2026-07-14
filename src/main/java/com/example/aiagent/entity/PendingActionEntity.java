package com.example.aiagent.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.time.LocalDateTime;

/**
 * 待确认动作表 Entity。
 *
 * 这张表对应 pending_action 表，是"人工确认机制"的核心数据结构。
 *
 * ============ 为什么需要这张表 ============
 *
 * 在 AI Agent 系统里，模型可能会触发一些有副作用的操作：
 * - 发短信、发邮件
 * - 修改订单状态
 * - 删除数据
 * - 扣款、付款
 *
 * 如果后端直接执行这些操作，风险很大：模型可能理解错了用户的意图，
 * 或者用户只是随口一说，并不想真的执行。
 *
 * 所以动作型工具的执行流程是：
 *   模型提议 → 后端记录到这张表 → 返回确认提示给用户 → 用户确认后才真正执行
 *
 * ============ 状态流转 ============
 *
 *   PENDING    初始状态，等待用户确认
 *      |
 *      +---> CONFIRMED   用户已确认，准备执行
 *      |        |
 *      |        +---> EXECUTED   执行成功
 *      |        +---> FAILED     执行失败
 *      |
 *      +---> CANCELLED  用户取消，不会执行
 *
 * ============ 这张表和 tool_call_log 的区别 ============
 *
 *   tool_call_log：记录每次工具调用的技术过程（参数、结果、耗时、成功/失败）
 *   pending_action：记录动作型工具的业务决策过程（谁确认的、什么时候确认的）
 *
 *   查询型工具只产生 tool_call_log。
 *   动作型工具同时产生 pending_action + tool_call_log。
 *
 * ============ 字段映射 ============
 *
 *   id              → BIGINT AUTO_INCREMENT，唯一标识
 *   conversationId  → VARCHAR(64)，关联哪次会话
 *   toolCallId      → VARCHAR(100)，模型返回的 tool_call ID
 *   toolName        → VARCHAR(100)，要调用哪个工具
 *   argumentsJson   → LONGTEXT，工具参数的原始 JSON
 *   status          → VARCHAR(20)，当前状态
 *   confirmMessage  → LONGTEXT，返回给用户的确认提示内容
 *   resultJson      → LONGTEXT，执行成功后的工具结果
 *   errorMessage    → TEXT，执行失败时的错误信息
 *   confirmedAt     → DATETIME，用户确认的时间
 *   cancelledAt     → DATETIME，用户取消的时间
 *   executedAt      → DATETIME，后端真正执行的时间
 *   createdAt       → DATETIME，记录创建时间
 */
@TableName("pending_action")
public class PendingActionEntity {

    /**
     * 主键 ID，自增。
     *
     * 用户确认/取消时，前端传的就是这个 id。
     * 例如 POST /api/pending-actions/3/confirm，3 就是这个 id。
     */
    @TableId(type = IdType.AUTO)
    private Long id;

    /**
     * 关联的会话 ID。
     *
     * 一条 pending_action 一定属于某次对话。
     * 通过这个字段可以查到"这次会话中产生了哪些待确认动作"。
     * 外键关联 chat_session.id。
     */
    private String conversationId;

    /**
     * 模型返回的 tool_call ID。
     *
     * 模型在第一次响应中返回的 tool_calls[0].id。
     * 例如 "call_abc123"。
     * 用途：审计追踪，可以把 pending_action 和模型原始 tool_call 对应起来。
     */
    private String toolCallId;

    /**
     * 要调用的工具名称。
     *
     * 例如 "sendNotification"。
     * 用户确认后，后端根据这个名称从 ToolRegistry 找到工具对象并执行。
     */
    private String toolName;

    /**
     * 工具参数的原始 JSON 字符串。
     *
     * 这是模型生成的参数，原样保存。
     * 例如 '{"recipient":"张三","channel":"SMS","templateCode":"ORDER_SHIPPED","message":"您的订单已发货"}'
     *
     * 为什么保存原始 JSON 而不是解析后的对象：
     * 1. 审计需要——能看到模型当时到底传了什么参数。
     * 2. 执行时再解析——避免保存时解析出错导致记录丢失。
     */
    private String argumentsJson;

    /**
     * 当前状态。
     *
     * PENDING    - 刚创建，等待用户确认
     * CONFIRMED  - 用户已确认，准备执行（中间状态，一般很快变成 EXECUTED 或 FAILED）
     * EXECUTED   - 工具执行成功
     * FAILED     - 工具执行失败
     * CANCELLED  - 用户取消
     */
    private String status;

    /**
     * 返回给用户的人工确认提示内容。
     *
     * 这个内容由工具的 buildConfirmMessage() 方法生成。
     * 例如："即将执行发送通知操作：\n  接收人：张三\n  渠道：SMS\n  内容：您的订单已发货\n请确认是否执行？"
     *
     * 这段文字会：
     * 1. 作为 ChatResponse.answer 返回给前端
     * 2. 作为 chat_message 保存到数据库
     * 3. 展示给用户，让用户决定确认还是取消
     */
    private String confirmMessage;

    /**
     * 执行成功后的工具结果 JSON 字符串。
     *
     * 只在 status=EXECUTED 时有值。
     * 例如 '{"sent":true,"notificationId":"mock_notify_xxx",...}'
     */
    private String resultJson;

    /**
     * 执行失败时的错误信息。
     *
     * 只在 status=FAILED 时有值。
     * 例如 "通知渠道不可用"
     */
    private String errorMessage;

    /**
     * 用户确认时间。
     *
     * 用户调用 POST /api/pending-actions/{id}/confirm 时记录。
     * 只在确认后才有值。
     *
     * 企业场景下这个字段很重要：
     * 出了问题需要追溯"谁在什么时间确认了这次操作"。
     * 当前学习阶段没有登录用户系统，后续可以加 confirmedBy 字段。
     */
    private LocalDateTime confirmedAt;

    /**
     * 用户取消时间。
     *
     * 用户调用 POST /api/pending-actions/{id}/cancel 时记录。
     * 只在取消后才有值。
     */
    private LocalDateTime cancelledAt;

    /**
     * 后端真正执行工具的时间。
     *
     * 确认后，后端执行工具的那一刻记录。
     * 不管执行成功还是失败，都会记录这个时间。
     */
    private LocalDateTime executedAt;

    /**
     * 关联的 agent_run id（第六阶段步骤 2 新增）。
     *
     * 步骤 1 时这个字段恒为 null（pending_action 只关联到 conversation）。
     * 步骤 2 开始：动作型工具在 Agent 循环里被拦截时创建的 pending_action，
     * 会带上当前 agent_run 的 id。
     *
     * confirm 执行完工具后，用这个 id 恢复 Agent 循环。
     */
    private Long agentRunId;

    /**
     * 记录创建时间。
     *
     * 即模型触发动作型工具、后端创建 pending_action 的时间。
     * 通过 confirmedAt - createdAt 可以算出"用户犹豫了多久才确认"。
     */
    private LocalDateTime createdAt;

    // ==================== getter / setter ====================
    // MyBatis-Plus 通过反射调用 getter/setter 来映射数据库字段。
    // 这里没有用 Lombok @Data，是为了让字段注释更清晰。

    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
    }

    public String getConversationId() {
        return conversationId;
    }

    public void setConversationId(String conversationId) {
        this.conversationId = conversationId;
    }

    public String getToolCallId() {
        return toolCallId;
    }

    public void setToolCallId(String toolCallId) {
        this.toolCallId = toolCallId;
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

    public String getStatus() {
        return status;
    }

    public void setStatus(String status) {
        this.status = status;
    }

    public String getConfirmMessage() {
        return confirmMessage;
    }

    public void setConfirmMessage(String confirmMessage) {
        this.confirmMessage = confirmMessage;
    }

    public String getResultJson() {
        return resultJson;
    }

    public void setResultJson(String resultJson) {
        this.resultJson = resultJson;
    }

    public String getErrorMessage() {
        return errorMessage;
    }

    public void setErrorMessage(String errorMessage) {
        this.errorMessage = errorMessage;
    }

    public LocalDateTime getConfirmedAt() {
        return confirmedAt;
    }

    public void setConfirmedAt(LocalDateTime confirmedAt) {
        this.confirmedAt = confirmedAt;
    }

    public LocalDateTime getCancelledAt() {
        return cancelledAt;
    }

    public void setCancelledAt(LocalDateTime cancelledAt) {
        this.cancelledAt = cancelledAt;
    }

    public LocalDateTime getExecutedAt() {
        return executedAt;
    }

    public void setExecutedAt(LocalDateTime executedAt) {
        this.executedAt = executedAt;
    }

    public LocalDateTime getCreatedAt() {
        return createdAt;
    }

    public void setCreatedAt(LocalDateTime createdAt) {
        this.createdAt = createdAt;
    }

    public Long getAgentRunId() {
        return agentRunId;
    }

    public void setAgentRunId(Long agentRunId) {
        this.agentRunId = agentRunId;
    }
}
