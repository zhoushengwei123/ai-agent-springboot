package com.example.aiagent.springai.review.dto;

/**
 * 第八阶段 review 验证接口请求体。
 *
 * <p>这个 DTO 不直接绑定某一条业务链路，而是专门服务“门禁能力本身”的调试与验收。
 * 这样你在 Apifox 里可以独立验证规则，而不需要每次都先跑完整 RAG / Agent / Workflow。
 */
public class ReviewVerifyRequest {

    /**
     * 链路类型标记。
     *
     * <p>示例：
     * - rag
     * - approval-agent
     */
    private String chainType = "rag";

    /**
     * 原始用户问题。
     */
    private String question;

    /**
     * 待评审的候选答案。
     */
    private String answer;

    /**
     * 是否要求必须体现引用来源。
     */
    private boolean requireReferences;

    /**
     * 是否要求答案必须是合法 JSON。
     */
    private boolean requireJson;

    /**
     * 当前是否存在未确认动作。
     */
    private boolean hasPendingAction;

    /**
     * 待确认工具名。
     */
    private String pendingToolName;

    /**
     * 待确认动作提示文案。
     */
    private String pendingConfirmMessage;

    /**
     * 是否开启 LLM-as-Judge。
     */
    private boolean enableLlmJudge;

    public String getChainType() {
        return chainType;
    }

    public void setChainType(String chainType) {
        this.chainType = chainType;
    }

    public String getQuestion() {
        return question;
    }

    public void setQuestion(String question) {
        this.question = question;
    }

    public String getAnswer() {
        return answer;
    }

    public void setAnswer(String answer) {
        this.answer = answer;
    }

    public boolean isRequireReferences() {
        return requireReferences;
    }

    public void setRequireReferences(boolean requireReferences) {
        this.requireReferences = requireReferences;
    }

    public boolean isRequireJson() {
        return requireJson;
    }

    public void setRequireJson(boolean requireJson) {
        this.requireJson = requireJson;
    }

    public boolean isHasPendingAction() {
        return hasPendingAction;
    }

    public void setHasPendingAction(boolean hasPendingAction) {
        this.hasPendingAction = hasPendingAction;
    }

    public String getPendingToolName() {
        return pendingToolName;
    }

    public void setPendingToolName(String pendingToolName) {
        this.pendingToolName = pendingToolName;
    }

    public String getPendingConfirmMessage() {
        return pendingConfirmMessage;
    }

    public void setPendingConfirmMessage(String pendingConfirmMessage) {
        this.pendingConfirmMessage = pendingConfirmMessage;
    }

    public boolean isEnableLlmJudge() {
        return enableLlmJudge;
    }

    public void setEnableLlmJudge(boolean enableLlmJudge) {
        this.enableLlmJudge = enableLlmJudge;
    }
}
