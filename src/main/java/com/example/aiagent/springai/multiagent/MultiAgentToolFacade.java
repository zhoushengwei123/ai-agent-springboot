package com.example.aiagent.springai.multiagent;

import com.example.aiagent.springai.tool.SpringAiTools;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.Map;

/**
 * 第九阶段多 Agent 的工具 / 知识库门面。
 *
 * <p>为什么还要再包一层门面，而不是让各 worker 直接调用 `SpringAiTools`：
 * 1. worker 节点应该只关心“我要查订单 / 查知识 / 查用户”，不关心 JSON 解析；
 * 2. 这样单测可以直接 mock 门面，避免把 `@Tool` 细节带进多 Agent 测试；
 * 3. 同一个底层能力在第 7 阶段 Workflow、第 9 阶段 Multi-Agent 中都可以复用，但各自的编排边界更清楚。
 */
@Component
@RequiredArgsConstructor
public class MultiAgentToolFacade {

    private final SpringAiTools springAiTools;
    private final ObjectMapper objectMapper;

    public Map<String, Object> queryOrder(String orderNo) {
        return readJson(springAiTools.queryOrderStatus(orderNo));
    }

    public Map<String, Object> queryUser(Long userId) {
        return readJson(springAiTools.queryUserById(userId));
    }

    public Map<String, Object> queryRefundKnowledge(String orderNo) {
        return readJson(springAiTools.queryKnowledge(
                "订单 " + orderNo + " 退款规则 7天无理由退款 退款条件 售后处理规则", 3));
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> readJson(String json) {
        try {
            return objectMapper.readValue(json, new TypeReference<Map<String, Object>>() {
            });
        } catch (Exception exception) {
            throw new IllegalStateException("多 Agent 工具结果不是合法 JSON：" + json, exception);
        }
    }
}
