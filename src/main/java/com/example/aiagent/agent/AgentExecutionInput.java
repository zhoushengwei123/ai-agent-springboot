package com.example.aiagent.agent;

import java.util.List;
import java.util.Map;

/**
 * Agent 执行器输入包。
 *
 * 把业务层要传给 AgentExecutor 的所有东西打包成一个对象，
 * 避免 AgentExecutor.execute 方法参数列表过长。
 *
 * 字段说明：
 * @param messages             已经组装好的初始 messages（system + 历史 + 本次 user）
 * @param systemPromptForTrace 给业务层调试用的 system prompt 文本（不参与执行，只用于日志）
 * @param conversationId       会话 ID（不参与执行，仅供回调使用）
 * @param userMessage          本次用户输入（不参与执行，仅供回调使用）
 * @param iterationOffset      ★ 第六阶段步骤 2 新增：恢复时跳过多少轮（避免重复扣 maxIterations 配额）
 *                             新建 run 时传 0；resume 时从 agent_run.iteration_offset 恢复
 */
public record AgentExecutionInput(
        List<Map<String, Object>> messages,
        String systemPromptForTrace,
        String conversationId,
        String userMessage,
        Integer iterationOffset
) {

    /**
     * 兼容步骤 1 的简化构造（iterationOffset 默认为 0）。
     * 步骤 1 代码不需要改，仍用这个构造。
     */
    public AgentExecutionInput(List<Map<String, Object>> messages,
                               String systemPromptForTrace,
                               String conversationId,
                               String userMessage) {
        this(messages, systemPromptForTrace, conversationId, userMessage, 0);
    }
}
