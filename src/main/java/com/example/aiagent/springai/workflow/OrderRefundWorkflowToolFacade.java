package com.example.aiagent.springai.workflow;

import com.example.aiagent.springai.tool.SpringAiTools;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.Map;

/**
 * 第七阶段 Workflow 的工具 / RAG 门面。
 *
 * <p>为什么不让每个节点直接自己去调 `SpringAiTools`：
 * 1. 节点应该关注“主流程走向”，而不是 JSON 解析细节；
 * 2. 单测里更容易 mock 一个门面，而不是 mock 一堆底层工具方法；
 * 3. 这里统一屏蔽 JSON 解析和检索参数细节，保持图节点只关心流程语义。</p>
 */
@Component
@RequiredArgsConstructor
public class OrderRefundWorkflowToolFacade {

    private final SpringAiTools springAiTools;
    private final ObjectMapper objectMapper;

    public Map<String, Object> queryOrder(String orderNo) {
        return readJson(springAiTools.queryOrderStatus(orderNo));
    }

    public Map<String, Object> queryUser(Long userId) {
        return readJson(springAiTools.queryUserById(userId));
    }

    public Map<String, Object> queryRefundPolicyKnowledge() {
        // 这里不用过短的“退款规则”单关键词，而是用更接近真实业务检索语句的表达，
        // 让召回和精排都能同时拿到“7 天无理由退款 / 退款条件 / 是否能退款”这些关键语义。
        return readJson(springAiTools.queryKnowledge("订单退款规则 7天无理由退款 退款条件 是否能退款", 3));
    }

    public Map<String, Object> queryNotificationTemplateKnowledge() {
        return readJson(springAiTools.queryKnowledge("退款通过通知模板 ORDER_REFUND_APPROVED 客户通知 站内信模板", 3));
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> readJson(String json) {
        try {
            return objectMapper.readValue(json, new TypeReference<Map<String, Object>>() {
            });
        } catch (Exception exception) {
            throw new IllegalStateException("Workflow 工具结果不是合法 JSON：" + json, exception);
        }
    }
}
