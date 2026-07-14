package com.example.aiagent.springai.review.dto;

import java.util.List;

/**
 * 第八阶段 review 验证接口响应体。
 *
 * <p>目的不是替代真实业务响应，而是把“门禁结论”明确地展示给你做调试和学习：
 * - 是否放行
 * - 为什么不放行
 * - 如果不放行，兜底答案会是什么
 */
public class ReviewVerifyResponse {

    private boolean approved;
    private String finalAnswer;
    private String fallbackAnswer;
    private List<String> findings;
    private String judgeSummary;

    public boolean isApproved() {
        return approved;
    }

    public void setApproved(boolean approved) {
        this.approved = approved;
    }

    public String getFinalAnswer() {
        return finalAnswer;
    }

    public void setFinalAnswer(String finalAnswer) {
        this.finalAnswer = finalAnswer;
    }

    public String getFallbackAnswer() {
        return fallbackAnswer;
    }

    public void setFallbackAnswer(String fallbackAnswer) {
        this.fallbackAnswer = fallbackAnswer;
    }

    public List<String> getFindings() {
        return findings;
    }

    public void setFindings(List<String> findings) {
        this.findings = findings;
    }

    public String getJudgeSummary() {
        return judgeSummary;
    }

    public void setJudgeSummary(String judgeSummary) {
        this.judgeSummary = judgeSummary;
    }
}
