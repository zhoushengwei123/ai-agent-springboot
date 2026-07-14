package com.example.aiagent.agent;

import com.example.aiagent.entity.PendingActionEntity;
import com.fasterxml.jackson.databind.JsonNode;

/**
 * Agent 执行器回调接口。
 *
 * 作用：
 *   AgentExecutor 是"纯算法"，不依赖数据库、不依赖 PendingActionService。
 *   但循环过程中遇到动作型工具时，需要业务层介入（创建 pending_action）。
 *   这个接口就是"业务层介入的入口"。
 *
 * 设计取舍（为什么用回调而不是直接注入 PendingActionService）：
 *   1. 解耦：AgentExecutor 不直接依赖业务 Service，可单测。
 *   2. 可替换：未来想做"循环里直接执行动作型工具"，只换一个 AgentCallbacks 实现即可。
 *
 * 函数式接口（只有一个抽象方法），可用 lambda 传入。
 */
@FunctionalInterface
public interface AgentCallbacks {

    /**
     * 当循环里检测到动作型工具，且配置不允许循环内执行时，调用此方法。
     *
     * 业务层典型实现：调用 PendingActionService.createPending 创建待确认记录。
     *
     * @param toolCallId     模型返回的 tool_call.id（pending_action 要存它，确认后用它对应回模型）
     * @param toolName       动作型工具名（如 sendNotification）
     * @param arguments      模型生成的工具参数（JSON）
     * @param confirmMessage 人类可读的确认提示文字
     * @return 已创建的 PendingActionEntity
     */
    PendingActionEntity onActionToolBlocked(String toolCallId,
                                            String toolName,
                                            JsonNode arguments,
                                            String confirmMessage);
}
