package com.example.aiagent.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Positive;

/**
 * RAG 聊话请求。
 *
 * 字段说明：
 *   conversationId - 可选，多轮对话的会话 ID
 *   question       - 必填，用户问题
 *   topK           - 可选，检索的 topK 数量，默认 3
 */
public class RagChatRequest {

    /**
     * 会话 ID（可选）。
     *
     * - 不传 / 传空 → 自动创建新会话
     * - 传了一个数据库里不存在的 ID → 也自动创建新会话（容错）
     * - 传一个有效的 ID → 复用已有会话历史，实现多轮对话
     */
    private String conversationId;

    /**
     * 用户问题（必填）。
     * 加了 @NotBlank 后，如果前端传空或 null，
     * Spring 会自动返回 400 错误，不会进入业务逻辑。
     */
    @NotBlank(message = "question 不能为空")
    private String question;

    /**
     * 检索的 topK 数量（可选，默认 3）。
     *
     * 含义：从知识库里检索最相似的 K 个 chunk。
     * K 越大，注入 Prompt 的资料越多，但也会让模型上下文变长。
     * 企业实战中一般用 3~5。
     */
    @Positive(message = "topK 必须是正整数")
    private int topK = 3;

    /**
     * 是否开启第八阶段的 LLM-as-Judge 二次评审。
     *
     * <p>默认 false：
     * - 规则门禁始终执行；
     * - LLM Judge 作为增强能力按需打开，方便对比成本和效果。
     */
    private boolean enableLlmJudgeReview = false;

    public String getConversationId() {
        return conversationId;
    }

    public void setConversationId(String conversationId) {
        this.conversationId = conversationId;
    }

    public String getQuestion() {
        return question;
    }

    public void setQuestion(String question) {
        this.question = question;
    }

    public int getTopK() {
        return topK;
    }

    public void setTopK(int topK) {
        this.topK = topK;
    }

    public boolean isEnableLlmJudgeReview() {
        return enableLlmJudgeReview;
    }

    public void setEnableLlmJudgeReview(boolean enableLlmJudgeReview) {
        this.enableLlmJudgeReview = enableLlmJudgeReview;
    }
}
