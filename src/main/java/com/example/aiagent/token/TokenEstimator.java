package com.example.aiagent.token;

import com.example.aiagent.config.TokenBudgetProperties;
import org.springframework.stereotype.Component;

/**
 * 无供应商 tokenizer 时的保守 Token 估算器。
 *
 * <p>为什么不直接按 {@code text.length()} 计算：中文、英文、JSON、代码和标点的 Token 密度不同。
 * 为什么当前仍使用估算而不是引入 GLM tokenizer：智谱 OpenAI-compatible API 没有在本项目中提供
 * 可直接复用的 Java tokenizer；生产第一步应先做“宁可保守拒绝、绝不超过窗口”的统一治理。
 * 后续若接入供应商 tokenizer，只替换本类，所有 Budget 策略不需要改。</p>
 */
@Component
public class TokenEstimator {

    private final TokenBudgetProperties properties;

    public TokenEstimator(TokenBudgetProperties properties) {
        this.properties = properties;
    }

    /**
     * 估算一段文本的 Token 数。
     *
     * <p>经验模型：中文约 0.8 Token/字；英文/数字连续字符约 0.3 Token/字符；
     * JSON 标点、代码符号和 Emoji 的分词更碎，按更高权重计算。最后乘安全系数并向上取整。</p>
     *
     * @param text 任意待发送给模型的文本；空值返回 0。
     * @return 已包含安全系数的保守估算值。
     */
    public int estimateText(String text) {
        if (text == null || text.isBlank()) {
            return 0;
        }

        double tokens = 0D;
        for (int offset = 0; offset < text.length();) {
            int codePoint = text.codePointAt(offset);
            offset += Character.charCount(codePoint);

            if (Character.UnicodeScript.of(codePoint) == Character.UnicodeScript.HAN) {
                tokens += 0.8D;
            } else if (Character.isLetterOrDigit(codePoint)) {
                tokens += 0.3D;
            } else if (Character.isWhitespace(codePoint)) {
                tokens += 0.05D;
            } else {
                // JSON 花括号、引号、路径、代码符号、Emoji 等通常比自然语言更碎。
                tokens += 0.6D;
            }
        }
        return Math.max(1, (int) Math.ceil(tokens * properties.getEstimateSafetyRatio()));
    }
}
