package com.example.aiagent.token;

import com.example.aiagent.config.TokenBudgetProperties;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

/**
 * TokenBudgetManager 的边界单测。
 *
 * <p>这里不启动 Spring，也不请求模型；要验证的是最关键的生产约束：请求在超出应用预算时
 * 必须于网络调用前失败，而工具 Schema 也必须纳入输入成本。</p>
 */
class TokenBudgetManagerTest {

    /**
     * 验证超预算以 413 终止，并留下可告警的拒绝指标事件。
     *
     * <p>413（Payload Too Large）比模型侧 400 更清晰：调用方知道该缩短输入，且此次请求
     * 从未产生 Provider 费用。</p>
     */
    @Test
    void shouldRejectBeforeModelCallWhenEstimatedInputExceedsBudget() {
        TokenBudgetProperties properties = testProperties();
        properties.setMaxInputTokens(80);
        TokenUsageRecorder recorder = mock(TokenUsageRecorder.class);
        TokenBudgetManager manager = new TokenBudgetManager(
                properties, new TokenEstimator(properties), recorder);

        assertThatThrownBy(() -> manager.requireMapMessages(
                "chat", List.of(Map.of("role", "user", "content", "测".repeat(300))), 0))
                .isInstanceOf(ResponseStatusException.class)
                .satisfies(error -> assertThat(((ResponseStatusException) error).getStatusCode())
                        .isEqualTo(HttpStatus.PAYLOAD_TOO_LARGE));
        verify(recorder).recordBudgetRejected(any(TokenBudgetSnapshot.class));
    }

    /** 验证工具定义不会漏算；Agent 每一轮都会重发 Schema，这是经常被忽略的成本来源。 */
    @Test
    void shouldReserveTokensForEveryToolSchema() {
        TokenBudgetProperties properties = testProperties();
        properties.setToolSchemaReservePerTool(160);
        TokenBudgetManager manager = new TokenBudgetManager(
                properties, new TokenEstimator(properties), mock(TokenUsageRecorder.class));

        TokenBudgetSnapshot snapshot = manager.requireMapMessages(
                "agent", List.of(Map.of("role", "user", "content", "查询订单")), 3);

        assertThat(snapshot.reservedToolSchemaTokens()).isEqualTo(480);
        assertThat(snapshot.estimatedInputTokens())
                .isEqualTo(snapshot.estimatedMessageTokens() + 480);
        assertThat(snapshot.exceeded()).isFalse();
    }

    /** 构造一组不会触发窗口物理限制的基础配置，让各测试只关注自己的变量。 */
    private TokenBudgetProperties testProperties() {
        TokenBudgetProperties properties = new TokenBudgetProperties();
        properties.setMaxInputTokens(4_000);
        properties.setReservedOutputTokens(256);
        properties.setSafetyMarginTokens(64);
        return properties;
    }
}
