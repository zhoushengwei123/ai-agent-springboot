package com.example.aiagent.token;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.MeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

/**
 * GLM OpenAI-compatible usage 协议兼容性测试。
 *
 * <p>JSON 结构来自 2026-07-10 对 glm-4.5-flash 的真实最小请求：顶层 usage 除基础三字段外，
 * 还带有 prompt_tokens_details、completion_tokens_details。测试确认新增详情字段不会影响
 * 本项目对总 Token 的解析和 Agent 累计预算。</p>
 */
class TokenUsageRecorderTest {

    /**
     * 验证真实 GLM usage 的基础字段可被准确读取。
     *
     * <p>MeterRegistry 使用 mock，因为该测试关注协议解析，不依赖 Prometheus 或 Spring 容器；
     * recorder 的 ObjectProvider 在没有 registry 时仍应安全工作。</p>
     */
    @Test
    void shouldReadActualGlmOpenAiCompatibleUsageWithDetailFields() throws Exception {
        @SuppressWarnings("unchecked")
        ObjectProvider<MeterRegistry> meterRegistryProvider = mock(ObjectProvider.class);
        TokenUsageRecorder recorder = new TokenUsageRecorder(meterRegistryProvider);
        TokenBudgetSnapshot snapshot = new TokenBudgetSnapshot(
                "chat", 8, 0, 8, 16_000, 2_048, false);

        // 真实响应的 content / id 等不影响 Token 统计，故仅保留协议验证所需字段。
        String actualGlmUsageShape = """
                {
                  "usage": {
                    "completion_tokens": 128,
                    "completion_tokens_details": {"reasoning_tokens": 120},
                    "prompt_tokens": 8,
                    "prompt_tokens_details": {"cached_tokens": 0},
                    "total_tokens": 136
                  }
                }
                """;

        int consumedTokens = recorder.recordOpenAiCompatibleUsage(
                "chat", new ObjectMapper().readTree(actualGlmUsageShape), snapshot);

        assertThat(consumedTokens).isEqualTo(136);
    }
}
