package com.example.aiagent.customer.agent.eval.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

/**
 * 创建 AgentGraph 评估数据集的请求。
 *
 * <p>数据集是全链路评估的版本边界。后续每次 run 都绑定 datasetId，
 * 这样指标对比才有固定样本基础。</p>
 */
public record AgentGraphEvalDatasetCreateRequest(
        @NotNull(message = "tenantId 不能为空")
        Long tenantId,
        @NotBlank(message = "datasetCode 不能为空")
        String datasetCode,
        @NotBlank(message = "version 不能为空")
        String version,
        @NotBlank(message = "name 不能为空")
        String name,
        String description,
        String domain
) {
}
