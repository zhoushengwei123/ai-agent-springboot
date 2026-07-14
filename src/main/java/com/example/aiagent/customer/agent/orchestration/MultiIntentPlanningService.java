package com.example.aiagent.customer.agent.orchestration;

import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * `/chat-graph` 多意图规划门面：编排 LLM Planner、确定性规则兜底和超时降级。
 *
 * <p>本服务只生成“候选计划”。完整性修复由 {@link CustomerTaskCompletenessGate} 负责，
 * Agent/Tool 路由由 {@link CustomerTaskDispatcher} 负责。这样可以单独观察 Planner 是否超时、
 * Gate 是否补回遗漏、Dispatcher 是否正确授权，而不是把三类问题混在一个大方法里。</p>
 */
@Slf4j
@Service
public class MultiIntentPlanningService {

    private final CustomerMultiIntentProperties properties;
    private final LlmCustomerTaskPlanner llmPlanner;
    private final RuleBasedCustomerTaskPlanner rulePlanner;
    private final ExecutorService plannerExecutor;

    public MultiIntentPlanningService(CustomerMultiIntentProperties properties,
                                      LlmCustomerTaskPlanner llmPlanner,
                                      RuleBasedCustomerTaskPlanner rulePlanner) {
        this.properties = properties;
        this.llmPlanner = llmPlanner;
        this.rulePlanner = rulePlanner;
        ThreadFactory factory = runnable -> {
            Thread thread = new Thread(runnable, "customer-multi-intent-planner");
            thread.setDaemon(true);
            return thread;
        };
        this.plannerExecutor = Executors.newFixedThreadPool(2, factory);
    }

    /**
     * 生成候选任务计划，任何模型故障都降级为规则计划而不让核心接口 500。
     *
     * @param originalQuery 用户原文。
     * @param rewrittenQuery Query Rewrite 结果。
     * @param overallIntent 前置整体意图。
     * @param memorySummary 会话摘要。
     * @param allowedOrderNos 后端订单白名单。
     * @return LLM 候选计划或 RULE_FALLBACK 计划。
     */
    public CustomerTaskPlan createDraft(String originalQuery,
                                        String rewrittenQuery,
                                        String overallIntent,
                                        String memorySummary,
                                        List<String> allowedOrderNos) {
        CustomerTaskPlan ruleFallback = rulePlanner.plan(originalQuery, rewrittenQuery, overallIntent,
                allowedOrderNos, properties.getMaxTasks());

        // 第 1 步：配置关闭时直接返回确定性任务总账，便于故障降级和 A/B 回归。
        if (!properties.isEnabled() || !properties.isLlmEnabled()) {
            return withSource(ruleFallback, "RULE_ONLY");
        }

        // 第 2 步：在独立有界线程池调用 Planner，避免慢模型占满 HTTP/Graph 工作线程。
        Future<CustomerTaskPlan> future = plannerExecutor.submit(() -> llmPlanner.plan(
                originalQuery, rewrittenQuery, overallIntent, memorySummary, allowedOrderNos));
        try {
            return future.get(properties.getPlannerTimeout().toMillis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException exception) {
            future.cancel(true);
            log.warn("MultiIntentPlanner 超时，已降级规则计划 timeoutMs={}", properties.getPlannerTimeout().toMillis());
            return addFinding(withSource(ruleFallback, "RULE_FALLBACK"), "Planner 超时，使用规则计划");
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            log.warn("MultiIntentPlanner 等待被中断，已降级规则计划");
            return addFinding(withSource(ruleFallback, "RULE_FALLBACK"), "Planner 调用被中断，使用规则计划");
        } catch (ExecutionException exception) {
            log.warn("MultiIntentPlanner 失败，已降级规则计划：{}", exception.getCause() == null
                    ? exception.getMessage() : exception.getCause().getMessage());
            return addFinding(withSource(ruleFallback, "RULE_FALLBACK"), "Planner 失败，使用规则计划");
        }
    }

    /** Gate 需要一份独立规则参考，不应复用或修改 LLM 计划。 */
    public CustomerTaskPlan createRuleReference(String originalQuery,
                                                String rewrittenQuery,
                                                String overallIntent,
                                                List<String> allowedOrderNos) {
        return rulePlanner.plan(originalQuery, rewrittenQuery, overallIntent,
                allowedOrderNos, properties.getMaxTasks());
    }

    private CustomerTaskPlan withSource(CustomerTaskPlan plan, String source) {
        return new CustomerTaskPlan(plan.planVersion(), plan.originalQuery(), plan.multiIntent(), source,
                plan.plannerConfidence(), plan.coverageComplete(), plan.coverageFindings(), plan.subTasks());
    }

    private CustomerTaskPlan addFinding(CustomerTaskPlan plan, String finding) {
        java.util.ArrayList<String> findings = new java.util.ArrayList<>(plan.coverageFindings());
        findings.add(finding);
        return new CustomerTaskPlan(plan.planVersion(), plan.originalQuery(), plan.multiIntent(), plan.source(),
                plan.plannerConfidence(), plan.coverageComplete(), List.copyOf(findings), plan.subTasks());
    }

    /** 应用关闭时释放 Planner 线程，避免热重载后遗留线程池。 */
    @PreDestroy
    public void shutdown() {
        plannerExecutor.shutdownNow();
    }
}
