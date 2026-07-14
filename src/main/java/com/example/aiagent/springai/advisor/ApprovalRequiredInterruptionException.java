package com.example.aiagent.springai.advisor;

/**
 * ApprovalRequiredAdvisor 专用运行时异常。
 *
 * <p>第六阶段需要把“需要人工确认”从 Advisor 链抛回到 Service 层。
 * 这里用一个非常薄的 RuntimeException 包住 {@link ApprovalRequiredException} 这份
 * 中断上下文，目的只有两个：
 * 1. 满足 Java / Reactor 对异常对象必须继承 Throwable 的要求；
 * 2. 避免把 pendingActionId、messagesSnapshot 这类关键信息塞进字符串消息里。</p>
 */
public class ApprovalRequiredInterruptionException extends RuntimeException {

    private final ApprovalRequiredException interruption;

    public ApprovalRequiredInterruptionException(ApprovalRequiredException interruption) {
        super(interruption.confirmMessage(), null, false, false);
        this.interruption = interruption;
    }

    public ApprovalRequiredException interruption() {
        return interruption;
    }
}
