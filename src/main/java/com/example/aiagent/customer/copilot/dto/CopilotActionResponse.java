package com.example.aiagent.customer.copilot.dto;

import java.util.List;

/**
 * 下一步动作建议响应。
 *
 * @param suggestionId Copilot 建议 ID。
 * @param nextAction 建议的下一步动作。
 * @param reason 建议原因。
 * @param alternatives 备选动作列表。
 */
public record CopilotActionResponse(
        Long suggestionId,
        String nextAction,
        String reason,
        List<String> alternatives
) {
}
