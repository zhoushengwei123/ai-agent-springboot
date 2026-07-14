package com.example.aiagent.tool;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SafeCalculatorTest {

    private final SafeCalculator calculator = new SafeCalculator();

    @Test
    void shouldCalculateExpressionWithOperatorPrecedence() {
        BigDecimal result = calculator.calculate("128 * 36 + 520");

        assertThat(result.toPlainString()).isEqualTo("5128");
    }

    @Test
    void shouldCalculateExpressionWithParentheses() {
        BigDecimal result = calculator.calculate("(1 + 2) * 3");

        assertThat(result.toPlainString()).isEqualTo("9");
    }

    @Test
    void shouldCalculateExpressionWithUnaryMinus() {
        BigDecimal result = calculator.calculate("1 * -2 + 3");

        assertThat(result.toPlainString()).isEqualTo("1");
    }

    @Test
    void shouldRejectUnsupportedCharacters() {
        assertThatThrownBy(() -> calculator.calculate("Runtime.getRuntime()"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("不支持的字符");
    }

    @Test
    void shouldRejectDivisionByZero() {
        assertThatThrownBy(() -> calculator.calculate("1 / 0"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("除数不能为 0");
    }

    @Test
    void shouldRejectInvalidParentheses() {
        assertThatThrownBy(() -> calculator.calculate("(1 + 2"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("缺少右括号");
    }
}
