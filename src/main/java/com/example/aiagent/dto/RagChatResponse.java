package com.example.aiagent.dto;

import java.util.List;

/**
 * RAG 聊天响应。
 *
 * 和普通 ChatResponse 不同，RAG 响应包含引用来源信息。
 * 企业实战中，引用来源是必须的——AI 的回答必须可追溯。
 */
public class RagChatResponse {

    private String answer;
    private String conversationId;
    private boolean hasReference;
    private List<Reference> references;
    /** 第八阶段：最终输出门禁是否通过。 */
    private boolean reviewPassed = true;
    /** 第八阶段：门禁发现摘要，便于 debug / evaluation 观察。 */
    private List<String> reviewSummary;
    /** 链路追踪数据（每一步的耗时、相似度明细、注入的 Prompt 等） */
    private RagTrace trace;

    /**
     * 没有找到相关资料时的快捷构造方法。
     */
    public static RagChatResponse noResult(String message, String conversationId) {
        RagChatResponse response = new RagChatResponse();
        response.setAnswer(message);
        response.setConversationId(conversationId);
        response.setHasReference(false);
        return response;
    }

    // ========== 内部类：引用来源 ==========

    public static class Reference {
        private Long chunkId;
        private String content;
        private String source;
        private double similarity;

        public Reference(Long chunkId, String content, String source, double similarity) {
            this.chunkId = chunkId;
            this.content = content;
            this.source = source;
            this.similarity = similarity;
        }

        public Long getChunkId() {
            return chunkId;
        }

        public void setChunkId(Long chunkId) {
            this.chunkId = chunkId;
        }

        public String getContent() {
            return content;
        }

        public void setContent(String content) {
            this.content = content;
        }

        public String getSource() {
            return source;
        }

        public void setSource(String source) {
            this.source = source;
        }

        public double getSimilarity() {
            return similarity;
        }

        public void setSimilarity(double similarity) {
            this.similarity = similarity;
        }
    }

    // ========== Getter / Setter ==========

    public String getAnswer() {
        return answer;
    }

    public void setAnswer(String answer) {
        this.answer = answer;
    }

    public String getConversationId() {
        return conversationId;
    }

    public void setConversationId(String conversationId) {
        this.conversationId = conversationId;
    }

    public boolean isHasReference() {
        return hasReference;
    }

    public void setHasReference(boolean hasReference) {
        this.hasReference = hasReference;
    }

    public List<Reference> getReferences() {
        return references;
    }

    public void setReferences(List<Reference> references) {
        this.references = references;
    }

    public RagTrace getTrace() {
        return trace;
    }

    public void setTrace(RagTrace trace) {
        this.trace = trace;
    }

    public boolean isReviewPassed() {
        return reviewPassed;
    }

    public void setReviewPassed(boolean reviewPassed) {
        this.reviewPassed = reviewPassed;
    }

    public List<String> getReviewSummary() {
        return reviewSummary;
    }

    public void setReviewSummary(List<String> reviewSummary) {
        this.reviewSummary = reviewSummary;
    }
}
