package com.example.aiagent.dto;

import com.fasterxml.jackson.databind.JsonNode;

/**
 * ReAct 循环单步的可观测记录。
 *
 * 对应 ReAct 模式里的 Thought → Action → Observation 三段。
 * 每走完一轮循环产出一条 AgentStep，最后整个列表一起返回给前端。
 *
 * 为什么要这个对象：
 *   1. 调试：循环卡住时能逐步定位是哪一步走错了。
 *   2. 教学：agent.html 会把它渲染成"步骤卡片"，让 Agent 思维过程可见。
 *   3. 面试：能讲清楚"我的 Agent 每一步都留了 trace"，比黑盒 Agent 强一截。
 *
 * 不可变（record），保证 trace 写完后不会被意外修改。
 *
 * @param stepIndex   步骤序号，从 1 开始
 * @param thought     模型在调工具前的"自言自语"（来自 message.content）。可能为空字符串
 * @param actionType  动作类型：TOOL / FINAL / ERROR / ACTION_TOOL_BLOCKED / TRUNCATED
 * @param toolName    当 actionType=TOOL 时填工具名，否则为 null
 * @param arguments   当 actionType=TOOL 时填模型生成的参数 JSON，否则为 null
 * @param observation 工具执行结果 / 错误信息 / 最终回答。可能为 null（比如 FINAL 步骤 observation 就是最终回答本身）
 * @param durationMs  本步骤耗时（毫秒）
 * @param success     本步骤是否成功执行（工具异常、超时算 false）
 */
public record AgentStep(
        int stepIndex,
        String thought,
        String actionType,
        String toolName,
        JsonNode arguments,
        String observation,
        long durationMs,
        boolean success
) {
}
