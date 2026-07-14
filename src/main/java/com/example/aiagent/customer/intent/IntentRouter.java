package com.example.aiagent.customer.intent;

/**
 * 意图路由器接口。
 *
 * <p>这个接口定义“输入用户文本，输出意图分析结果”的稳定契约。
 * 它不关心结果是否由规则、LLM、Embedding 或历史工单召回得到；这些策略由实现类决定。
 * 阶段 2 先提供 {@link RuleBasedIntentRouter}，阶段 12.5 再引入
 * {@link LlmIntentRouter} + {@link HybridIntentRouter} 做规则优先、LLM 补盲区的双路识别。</p>
 */
public interface IntentRouter {

    /**
     * 分析一段用户消息文本。
     *
     * <p>调用时机：消息入库后、工单分流前、或者 Apifox 直接调试文本分类时调用。
     * tenantId 表示租户边界，阶段 2 的规则暂时全租户共用，后续可按租户加载差异化规则。
     * messageText 表示用户原始消息文本。
     * 返回值包含意图、业务类型、情绪、风险、路由建议和命中关键词。
     * 副作用：无；接口只做分析，不写数据库，写回由 Service 完成。</p>
     */
    IntentAnalysisResponse analyze(Long tenantId, String messageText);
}
