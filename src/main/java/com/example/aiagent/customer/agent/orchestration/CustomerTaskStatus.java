package com.example.aiagent.customer.agent.orchestration;

/**
 * 客服子任务状态机。
 *
 * <p>{@link #isTerminal()} 是最终完整性门禁的核心：只要仍存在 PENDING、RUNNING 或
 * FAILED_RETRYABLE，整轮就不能声称“全部处理完成”。这样把“模型有没有漏办”转换为后端可以
 * 确定检查的状态问题，而不是依赖最终回答看起来是否流畅。</p>
 */
public enum CustomerTaskStatus {
    PENDING,
    RUNNING,
    SUCCESS,
    NEED_CLARIFICATION,
    PENDING_APPROVAL,
    FAILED_RETRYABLE,
    FAILED_FINAL,
    ESCALATED;

    /**
     * 判断任务是否已进入允许聚合输出的终态。
     *
     * @return true 表示无需当前图继续执行；false 表示必须继续、重试或由门禁拦截。
     */
    public boolean isTerminal() {
        return switch (this) {
            case SUCCESS, NEED_CLARIFICATION, PENDING_APPROVAL, FAILED_FINAL, ESCALATED -> true;
            case PENDING, RUNNING, FAILED_RETRYABLE -> false;
        };
    }
}
