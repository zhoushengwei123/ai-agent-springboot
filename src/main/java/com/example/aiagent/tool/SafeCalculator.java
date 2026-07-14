package com.example.aiagent.tool;

import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;

/**
 * 安全四则运算器。
 *
 * 企业项目里不要用 eval、JavaScript 引擎、动态脚本去执行用户输入的表达式。
 * 原因：
 * 1. 用户输入不可控，动态执行有安全风险。
 * 2. 表达式能力越大，攻击面越大。
 * 3. 线上问题难审计、难限制、难定位。
 *
 * 当前学习阶段只支持：
 * - 数字：整数、小数，例如 12、3.14
 * - 运算符：+ - * /
 * - 括号：( )
 * - 一元正负号：-1、+2、1 * -2
 *
 * 不支持：
 * - 变量
 * - 函数
 * - 幂运算
 * - Java 方法调用
 * - 任意脚本执行
 */
public class SafeCalculator {

    private static final int MAX_EXPRESSION_LENGTH = 100;
    private static final MathContext MATH_CONTEXT = new MathContext(20, RoundingMode.HALF_UP);

    private String expression;
    private int index;

    /**
     * 计算表达式。
     *
     * @param rawExpression 用户或模型传入的表达式，例如 "128 * 36 + 520"。
     * @return 计算结果，使用 BigDecimal 保留十进制精度。
     */
    public BigDecimal calculate(String rawExpression) {
        validateRawExpression(rawExpression);

        this.expression = rawExpression.replace(" ", "");
        this.index = 0;

        BigDecimal result = parseExpression();

        // 如果解析完后 index 没走到末尾，说明表达式中有无法识别的尾部内容。
        // 例如：1+2abc 会在解析 1+2 后剩下 abc。
        if (index != expression.length()) {
            throw new IllegalArgumentException("表达式存在无法解析的内容：" + expression.substring(index));
        }

        return result.stripTrailingZeros();
    }

    /**
     * 第一层：处理加减法。
     *
     * 文法：
     * expression = term (('+' | '-') term)*
     *
     * 这样设计是为了让乘除法优先级高于加减法。
     */
    private BigDecimal parseExpression() {
        BigDecimal result = parseTerm();

        while (hasNext()) {
            char operator = currentChar();
            if (operator != '+' && operator != '-') {
                break;
            }

            index++;
            BigDecimal right = parseTerm();

            if (operator == '+') {
                result = result.add(right, MATH_CONTEXT);
            } else {
                result = result.subtract(right, MATH_CONTEXT);
            }
        }

        return result;
    }

    /**
     * 第二层：处理乘除法。
     *
     * 文法：
     * term = factor (('*' | '/') factor)*
     */
    private BigDecimal parseTerm() {
        BigDecimal result = parseFactor();

        while (hasNext()) {
            char operator = currentChar();
            if (operator != '*' && operator != '/') {
                break;
            }

            index++;
            BigDecimal right = parseFactor();

            if (operator == '*') {
                result = result.multiply(right, MATH_CONTEXT);
            } else {
                if (BigDecimal.ZERO.compareTo(right) == 0) {
                    throw new IllegalArgumentException("除数不能为 0");
                }
                result = result.divide(right, MATH_CONTEXT);
            }
        }

        return result;
    }

    /**
     * 第三层：处理数字、括号、一元正负号。
     *
     * 文法：
     * factor = number | '(' expression ')' | ('+' | '-') factor
     */
    private BigDecimal parseFactor() {
        if (!hasNext()) {
            throw new IllegalArgumentException("表达式不完整");
        }

        char current = currentChar();

        // 支持一元正负号。
        // 例如：-1、+2、1*-2。
        if (current == '+' || current == '-') {
            index++;
            BigDecimal value = parseFactor();
            return current == '-' ? value.negate(MATH_CONTEXT) : value;
        }

        // 支持括号。
        // 遇到左括号后，递归解析括号内的 expression。
        if (current == '(') {
            index++;
            BigDecimal result = parseExpression();
            if (!hasNext() || currentChar() != ')') {
                throw new IllegalArgumentException("括号不匹配，缺少右括号");
            }
            index++;
            return result;
        }

        return parseNumber();
    }

    /**
     * 解析数字。
     *
     * 支持：
     * - 12
     * - 12.34
     *
     * 不支持：
     * - .5
     * - 1.
     * - 1.2.3
     */
    private BigDecimal parseNumber() {
        int start = index;
        boolean hasDot = false;

        while (hasNext()) {
            char current = currentChar();
            if (Character.isDigit(current)) {
                index++;
                continue;
            }

            if (current == '.') {
                if (hasDot) {
                    throw new IllegalArgumentException("数字格式不合法");
                }
                hasDot = true;
                index++;
                continue;
            }

            break;
        }

        if (start == index) {
            throw new IllegalArgumentException("期望数字，但遇到：" + currentChar());
        }

        String numberText = expression.substring(start, index);
        if (numberText.startsWith(".") || numberText.endsWith(".")) {
            throw new IllegalArgumentException("数字格式不合法：" + numberText);
        }

        return new BigDecimal(numberText, MATH_CONTEXT);
    }

    /**
     * 基础输入校验。
     *
     * 注意：
     * 这里先做字符白名单，后面再做语法解析。
     * 两层校验配合使用：
     * - 白名单负责挡住明显非法字符。
     * - 解析器负责判断表达式结构是否正确。
     */
    private void validateRawExpression(String rawExpression) {
        if (!StringUtils.hasText(rawExpression)) {
            throw new IllegalArgumentException("expression 不能为空");
        }

        if (rawExpression.length() > MAX_EXPRESSION_LENGTH) {
            throw new IllegalArgumentException("expression 长度不能超过 " + MAX_EXPRESSION_LENGTH + " 个字符");
        }

        for (int i = 0; i < rawExpression.length(); i++) {
            char current = rawExpression.charAt(i);
            if (Character.isDigit(current)
                    || current == '.'
                    || current == '+'
                    || current == '-'
                    || current == '*'
                    || current == '/'
                    || current == '('
                    || current == ')'
                    || current == ' ') {
                continue;
            }

            throw new IllegalArgumentException("expression 包含不支持的字符：" + current);
        }
    }

    private boolean hasNext() {
        return index < expression.length();
    }

    private char currentChar() {
        return expression.charAt(index);
    }
}
