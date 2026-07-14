package com.example.aiagent.springai.agent;

import com.fasterxml.jackson.databind.JsonNode;

/**
 * Spring AI 版 Agent 的动作型工具拦截回调。
 *
 * <p>为什么用回调：
 * Executor 只应该知道“动作型工具不能直接执行”，但不应该知道 pending_action 表、
 * 会话 ID、HTTP 确认接口这些业务细节。把创建待确认动作交给 Service 层，
 * 可以保持“循环算法”和“业务编排”分离。</p>
 */
@FunctionalInterface
public interface SpringAiActionToolHandler {

    /**
     * 动作型工具被模型选中但不允许直接执行时调用。
     *
     * @param toolCallId     模型返回的 tool call id
     * @param toolName       工具名
     * @param arguments      工具参数
     * @param confirmMessage 给用户看的确认提示
     * @return pending_action.id
     */
    Long onActionToolBlocked(String toolCallId, String toolName, JsonNode arguments, String confirmMessage);
}
