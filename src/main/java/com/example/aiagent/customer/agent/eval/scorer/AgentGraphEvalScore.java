package com.example.aiagent.customer.agent.eval.scorer;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

/**
 * 单条 AgentGraph 样本的评分结果。
 *
 * <p>这个对象是 scorer 和 service 之间的内部协议：scorer 不负责落库，只返回节点分数、
 * 总分和失败发现；service 再把它序列化进 cs_agent_eval_item_result。</p>
 */
public record AgentGraphEvalScore(
        boolean passed,
        BigDecimal score,
        Map<String, Object> nodeScores,
        List<String> findings,
        Map<String, Object> actual
) {
}
