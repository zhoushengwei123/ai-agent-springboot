package com.example.aiagent.service.rerank;

import com.example.aiagent.dto.RerankCandidate;

import java.util.List;

/**
 * Rerank 精排策略接口（第五阶段步骤 6 核心）。
 *
 * <h3>为什么用策略接口（策略模式）</h3>
 * 企业里"重排"有多种实现方式，各有取舍：
 * <ul>
 *   <li>TEI + BGE-reranker（Cross-Encoder）：精度最高，但需要 GPU 基建</li>
 *   <li>LLM-as-judge：零基建、可解释，但慢且贵</li>
 *   <li>（未来可扩展）Cohere Rerank API、Jina Rerank、本地小模型 reranker 等</li>
 * </ul>
 * 用策略接口把它们抽象成统一契约 {@code rerank(query, candidates)}，
 * 调用方（{@link RerankService} 门面）不关心具体实现，按配置选择即可。
 * 新增一种 Rerank 方式只需实现这个接口，不改任何调用方代码——开闭原则。
 *
 * <h3>方法语义</h3>
 * 输入：用户问题 + 召回阶段拿到的候选列表（已按某种分数排好序）。
 * 输出：每个候选都被打上新的 rerankScore（0~1），但顺序不强制改变——
 *       排序由门面 {@link RerankService} 统一做（避免每个实现都写一遍排序逻辑）。
 *
 * <h3>为什么接口不返回排序后的列表</h3>
 * 关注点分离：Provider 只负责"打分"（这是它的专长），
 * 排序、阈值过滤、topK 截取这些通用逻辑收敛在门面里，所有 Provider 共享。
 */
public interface RerankProvider {

    /**
     * 对候选列表逐一打相关性分数。
     *
     * <h3>实现约定（所有 Provider 都要遵守）</h3>
     * <ol>
     *   <li><b>不修改</b> {@code rerankScore} 之外的字段——originalScore/rankBefore 等是召回阶段的事实，不能被精排篡改</li>
     *   <li>分数范围 {@code [0.0, 1.0]}，越大越相关</li>
     *   <li>不抛异常——内部异常要 catch 并记录，把该候选的 rerankScore 置为一个低分（如 originalScore 兜底），保证整批不因单条失败而中断</li>
     *   <li>不改变 candidates 列表的顺序和长度</li>
     * </ol>
     *
     * @param query      用户问题
     * @param candidates 召回阶段的候选列表（Provider 读取每个 candidate 的 content 来打分）
     * @return 打好 rerankScore 的候选列表（同 list，原地更新 rerankScore 字段）
     */
    List<RerankCandidate> rerank(String query, List<RerankCandidate> candidates);

    /**
     * Provider 名称，用于 trace 展示（如 "tei" / "llm-judge"）。
     */
    String name();
}
