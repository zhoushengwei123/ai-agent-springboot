package com.example.aiagent.customer.agent.orchestration;

import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 多意图计划的确定性完整性门禁。
 *
 * <p>Planner 返回合法 JSON 只说明“格式能解析”，不说明用户的每个诉求都被覆盖。本门禁把 LLM 计划
 * 与独立规则参考进行比对，补回明显遗漏，重新校验订单白名单，并把无法安全确认的部分转成
 * NEED_CLARIFICATION。它是“谁负责兜底遗漏”的唯一责任组件。</p>
 *
 * <p>生产边界：Gate 不调用业务工具、不修改数据库、不生成最终答案。它只允许计划继续，或把不确定性
 * 显式写入任务总账；这样即使模型出错，后续也不会静默宣称全部完成。</p>
 */
@Component
public class CustomerTaskCompletenessGate {

    private final CustomerMultiIntentProperties properties;

    public CustomerTaskCompletenessGate(CustomerMultiIntentProperties properties) {
        this.properties = properties;
    }

    /**
     * 校验、修复并规范化候选计划。
     *
     * @param draft LLM 或规则产生的候选计划。
     * @param ruleReference 由另一套确定性规则从原文生成的覆盖参考。
     * @param allowedOrderNos 当前后端可信订单白名单。
     * @return 任务 ID/顺序/业务键/状态均已规范化的完整计划。
     */
    public CustomerTaskPlan validateAndRecover(CustomerTaskPlan draft,
                                               CustomerTaskPlan ruleReference,
                                               List<String> allowedOrderNos) {
        // 第 1 步：先清洗候选任务。不能直接信任 checkpoint/模型反序列化后的字段。
        List<CustomerTaskSpec> sanitized = sanitizeDraft(draft, allowedOrderNos);
        List<String> findings = new ArrayList<>();
        if (draft != null && draft.coverageFindings() != null) {
            findings.addAll(draft.coverageFindings());
        }

        // 第 2 步：用规则参考核对显式诉求。匹配采用“一对一消费”，避免两个相同类型诉求共用一个 task。
        List<CustomerTaskSpec> missing = findMissingRuleTasks(sanitized,
                ruleReference == null ? List.of() : ruleReference.subTasks());
        if (!missing.isEmpty()) {
            findings.add("完整性门禁发现并恢复 " + missing.size() + " 个 Planner 遗漏/未覆盖诉求");
            recoverMissingTasks(sanitized, missing, findings);
        }

        // 第 3 步：空计划绝不放行，构造显式追问任务。
        if (sanitized.isEmpty()) {
            sanitized.add(unknownTask(1,
                    draft == null ? "" : draft.originalQuery(),
                    "候选计划为空，必须向用户确认具体诉求"));
            findings.add("候选计划为空，已转换为 NEED_CLARIFICATION");
        }

        // 第 4 步：重新编号并按 originalIndex 排序。taskId 由后端重建，避免模型或旧 checkpoint 重复 ID。
        sanitized.sort(Comparator.comparingInt(CustomerTaskSpec::originalIndex));
        List<CustomerTaskSpec> normalized = new ArrayList<>();
        int index = 1;
        for (CustomerTaskSpec task : sanitized.stream().limit(properties.getMaxTasks()).toList()) {
            normalized.add(copyWithIdentity(task, index));
            index++;
        }

        boolean hasExplicitUncertainty = normalized.stream()
                .anyMatch(task -> task.status() == CustomerTaskStatus.NEED_CLARIFICATION);
        boolean coverageComplete = missing.isEmpty() || !hasSilentPendingGap(normalized);
        String source = missing.isEmpty()
                ? safeSource(draft)
                : "HYBRID_RECOVERED";

        return new CustomerTaskPlan(
                "v1",
                draft == null ? "" : draft.originalQuery(),
                normalized.size() > 1,
                source,
                draft == null ? 0.0 : clamp(draft.plannerConfidence()),
                coverageComplete,
                List.copyOf(findings),
                List.copyOf(normalized)
        );
    }

    /** 清洗未知类型、空 query、越权订单号和不一致状态。 */
    private List<CustomerTaskSpec> sanitizeDraft(CustomerTaskPlan draft, List<String> allowedOrderNos) {
        if (draft == null || draft.subTasks() == null) {
            return new ArrayList<>();
        }
        List<String> allowed = allowedOrderNos == null ? List.of() : allowedOrderNos;
        List<CustomerTaskSpec> result = new ArrayList<>();
        Set<String> fingerprints = new HashSet<>();
        int fallbackIndex = 1;
        for (CustomerTaskSpec raw : draft.subTasks()) {
            if (raw == null) {
                continue;
            }
            CustomerTaskType type = raw.taskType() == null ? CustomerTaskType.UNKNOWN : raw.taskType();
            String query = StringUtils.hasText(raw.normalizedQuery())
                    ? raw.normalizedQuery().trim()
                    : (StringUtils.hasText(raw.sourceSpan()) ? raw.sourceSpan().trim() : "");
            if (!StringUtils.hasText(query)) {
                type = CustomerTaskType.UNKNOWN;
                query = "请说明需要办理或查询的具体事项";
            }

            Map<String, String> businessKeys = new LinkedHashMap<>();
            boolean suppliedOrderNo = raw.businessKeys() != null
                    && StringUtils.hasText(raw.businessKeys().get("orderNo"));
            if (suppliedOrderNo) {
                String candidate = raw.businessKeys().get("orderNo").trim().toUpperCase(Locale.ROOT);
                if (allowed.contains(candidate)) {
                    businessKeys.put("orderNo", candidate);
                }
            }
            // 只有 Planner 完全没给订单号时，才允许继承唯一授权订单。
            // 如果它明确给了一个越权/错误订单号，不能悄悄换成另一个合法订单，否则会“查错单”。
            if (!suppliedOrderNo && !businessKeys.containsKey("orderNo")
                    && allowed.size() == 1 && requiresOrderNo(type)) {
                businessKeys.put("orderNo", allowed.get(0));
            }

            CustomerTaskStatus status = normalizeStatus(type, raw.confidence(), businessKeys);
            String fingerprint = type.name() + "|" + query.toLowerCase(Locale.ROOT).replaceAll("\\s+", "");
            if (!fingerprints.add(fingerprint)) {
                continue;
            }
            result.add(new CustomerTaskSpec(
                    raw.taskId(),
                    raw.originalIndex() > 0 ? raw.originalIndex() : fallbackIndex,
                    StringUtils.hasText(raw.sourceSpan()) ? raw.sourceSpan().trim() : query,
                    type,
                    CustomerAgentRole.UNASSIGNED,
                    query,
                    requiresOrderNo(type) ? List.of("orderNo") : List.of(),
                    Map.copyOf(businessKeys),
                    isAction(type),
                    clamp(raw.confidence()),
                    status,
                    List.of(),
                    StringUtils.hasText(raw.planningReason()) ? raw.planningReason().trim() : "候选计划清洗"
            ));
            fallbackIndex++;
        }
        return result;
    }

    /** 一对一比对规则任务，规则明确识别到但候选未覆盖的任务视为遗漏。 */
    private List<CustomerTaskSpec> findMissingRuleTasks(List<CustomerTaskSpec> draft,
                                                        List<CustomerTaskSpec> references) {
        List<CustomerTaskSpec> missing = new ArrayList<>();
        Set<Integer> usedDraftIndexes = new HashSet<>();
        for (CustomerTaskSpec reference : references == null ? List.<CustomerTaskSpec>of() : references) {
            int matched = -1;
            for (int i = 0; i < draft.size(); i++) {
                if (usedDraftIndexes.contains(i)) {
                    continue;
                }
                CustomerTaskSpec candidate = draft.get(i);
                if (candidate.taskType() == reference.taskType()
                        || textCovers(candidate, reference)) {
                    matched = i;
                    break;
                }
            }
            if (matched >= 0) {
                usedDraftIndexes.add(matched);
            } else {
                missing.add(reference);
            }
        }
        return missing;
    }

    /** 同类型判断之外，再用原文片段做保守覆盖核对，避免 UNKNOWN 规则误补重复任务。 */
    private boolean textCovers(CustomerTaskSpec candidate, CustomerTaskSpec reference) {
        String candidateText = normalizeText(candidate.sourceSpan() + candidate.normalizedQuery());
        String referenceText = normalizeText(reference.sourceSpan());
        return referenceText.length() >= 2
                && (candidateText.contains(referenceText) || referenceText.contains(candidateText));
    }

    /** 有容量就补回规则任务；没有容量就把未覆盖内容合并成显式 UNKNOWN 追问任务。 */
    private void recoverMissingTasks(List<CustomerTaskSpec> tasks,
                                     List<CustomerTaskSpec> missing,
                                     List<String> findings) {
        for (CustomerTaskSpec task : missing) {
            if (tasks.size() < properties.getMaxTasks()) {
                tasks.add(task);
                continue;
            }
            int replaceIndex = indexOfLowestConfidence(tasks);
            CustomerTaskSpec replaced = tasks.get(replaceIndex);
            String unresolved = replaced.sourceSpan() + "；" + task.sourceSpan();
            tasks.set(replaceIndex, unknownTask(replaced.originalIndex(), unresolved,
                    "任务数达到上限，合并为显式追问，避免静默遗漏"));
            findings.add("任务数达到 maxTasks，未覆盖内容已合并为 NEED_CLARIFICATION");
        }
    }

    private int indexOfLowestConfidence(List<CustomerTaskSpec> tasks) {
        int index = 0;
        double min = Double.MAX_VALUE;
        for (int i = 0; i < tasks.size(); i++) {
            if (tasks.get(i).confidence() < min) {
                min = tasks.get(i).confidence();
                index = i;
            }
        }
        return index;
    }

    private CustomerTaskSpec unknownTask(int index, String sourceSpan, String reason) {
        return new CustomerTaskSpec(
                "task-" + index,
                index,
                sourceSpan == null ? "" : sourceSpan,
                CustomerTaskType.UNKNOWN,
                CustomerAgentRole.UNASSIGNED,
                sourceSpan == null ? "" : sourceSpan,
                List.of(),
                Map.of(),
                false,
                0.20,
                CustomerTaskStatus.NEED_CLARIFICATION,
                List.of(),
                reason
        );
    }

    private CustomerTaskSpec copyWithIdentity(CustomerTaskSpec task, int index) {
        return new CustomerTaskSpec(
                "task-" + index,
                index,
                task.sourceSpan(),
                task.taskType(),
                CustomerAgentRole.UNASSIGNED,
                task.normalizedQuery(),
                task.requiredSlots(),
                task.businessKeys(),
                task.requiresApproval(),
                task.confidence(),
                task.status(),
                List.of(),
                task.planningReason()
        );
    }

    private CustomerTaskStatus normalizeStatus(CustomerTaskType type,
                                               double confidence,
                                               Map<String, String> businessKeys) {
        if (type == CustomerTaskType.UNKNOWN || confidence < properties.getMinTaskConfidence()) {
            return CustomerTaskStatus.NEED_CLARIFICATION;
        }
        if (requiresOrderNo(type) && !businessKeys.containsKey("orderNo")) {
            return CustomerTaskStatus.NEED_CLARIFICATION;
        }
        return CustomerTaskStatus.PENDING;
    }

    private boolean requiresOrderNo(CustomerTaskType type) {
        return switch (type) {
            case ORDER_DETAIL, LOGISTICS_QUERY, RETURN_ELIGIBILITY, AFTER_SALES_ACTION, INVOICE_ACTION -> true;
            default -> false;
        };
    }

    private boolean isAction(CustomerTaskType type) {
        return type == CustomerTaskType.AFTER_SALES_ACTION
                || type == CustomerTaskType.INVOICE_ACTION
                || type == CustomerTaskType.COUPON_ACTION;
    }

    /** 当前实现只要遗漏已转成显式追问，就不存在“静默未覆盖”的 pending gap。 */
    private boolean hasSilentPendingGap(List<CustomerTaskSpec> tasks) {
        return tasks.stream().anyMatch(task -> task.taskType() == null || !StringUtils.hasText(task.normalizedQuery()));
    }

    private String normalizeText(String text) {
        return text == null ? "" : text.toLowerCase(Locale.ROOT).replaceAll("[\\s，。！？；,.!?;]", "");
    }

    private double clamp(double value) {
        if (Double.isNaN(value) || Double.isInfinite(value)) {
            return 0.0;
        }
        return Math.max(0.0, Math.min(1.0, value));
    }

    private String safeSource(CustomerTaskPlan draft) {
        return draft == null || !StringUtils.hasText(draft.source()) ? "UNKNOWN" : draft.source();
    }
}
