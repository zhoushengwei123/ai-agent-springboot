package com.example.aiagent.customer.intent;

/**
 * 意图识别模型接入模式。
 *
 * <p>这个枚举控制 {@link ModelBackedIntentRouter} 如何编排“旧主链路”和“新训练模型”。
 * 之所以不用 boolean，是因为模型接入不是简单开关：生产上至少需要纯旧链路、纯模型链路和
 * shadow 旁路三种状态，才能安全灰度和回滚。</p>
 */
public enum IntentModelMode {

    /**
     * 继续使用原有 Hybrid 链路，完全不调用本地分类模型。
     */
    HYBRID,

    /**
     * 使用训练好的分类模型作为主决策；模型异常或低置信时回退 Hybrid。
     */
    MODEL,

    /**
     * 真实决策仍走 Hybrid，同时旁路调用模型并把差异写入 explanation，便于人工观察。
     */
    SHADOW
}
