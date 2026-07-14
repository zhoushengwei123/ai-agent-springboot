package com.example.aiagent.customer.intent;

import java.util.Map;

/**
 * Python 意图分类模型的原始预测结果。
 *
 * <p>这个 record 对齐 FastAPI {@code /api/v1/intent/predict} 响应。
 * 它还不是最终业务决策，因为风险等级、路由目标、是否升级人工等字段必须由
 * {@link IntentDecisionPolicy} 在 Java 侧统一派生，避免模型直接决定高风险动作。</p>
 *
 * @param primaryIntent 模型预测的主意图
 * @param confidence 主意图概率
 * @param scores 每个 intent 的概率分数
 * @param modelVersion 模型版本
 * @param datasetVersion 训练数据版本
 * @param latencyMs Python 服务内部推理耗时
 */
public record IntentPredictionResult(
        String primaryIntent,
        double confidence,
        Map<String, Double> scores,
        String modelVersion,
        String datasetVersion,
        long latencyMs
) {
}
