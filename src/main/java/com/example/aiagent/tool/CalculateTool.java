package com.example.aiagent.tool;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

/**
 * 四则运算工具。
 *
 * 这是第三阶段第二个工具，用来学习“带参数的工具调用”。
 *
 * 和 getCurrentTime 的区别：
 * - getCurrentTime 不需要参数。
 * - calculate 需要模型生成 expression 参数。
 *
 * 企业级规范重点：
 * 1. 不信任模型生成的参数，后端必须校验。
 * 2. 不使用 eval 或脚本引擎执行用户输入。
 * 3. 工具只做明确、受控、可审计的事情。
 */
@Component
@RequiredArgsConstructor
public class CalculateTool implements AiTool {

    private final ObjectMapper objectMapper;

    @Override
    public String name() {
        // 工具名会暴露给模型，也会作为 ToolRegistry 的查找 key。
        // 命名建议使用稳定英文小驼峰，不要频繁变更。
        return "calculate";
    }

    @Override
    public String description() {
        // 这段描述决定模型什么时候会选择 calculate。
        // 描述里明确“四则运算”，避免模型把复杂数学、方程求解也交给当前工具。
        return "执行安全的四则运算。仅支持数字、加减乘除、小数和括号，例如 128 * 36 + 520。";
    }

    @Override
    public Map<String, Object> parametersSchema() {
        // 这是 calculate 的参数说明书。
        //
        // 模型看到这个 schema 后，应该生成：
        // {
        //   "expression": "128 * 36 + 520"
        // }
        //
        // required 包含 expression，表示这个字段必须有。
        // additionalProperties=false 表示不要额外生成无关字段。
        return Map.of(
                "type", "object",
                "properties", Map.of(
                        "expression", Map.of(
                                "type", "string",
                                "description", "要计算的四则运算表达式。只允许数字、+、-、*、/、小数点、空格和括号。"
                        )
                ),
                "required", List.of("expression"),
                "additionalProperties", false
        );
    }

    @Override
    public String execute(JsonNode arguments) {
        // arguments 来自模型返回的 tool_calls.function.arguments。
        //
        // 理想情况下它是：
        // {
        //   "expression": "128 * 36 + 520"
        // }
        //
        // 但企业项目里不能相信模型一定按 schema 返回，
        // 所以下面仍然要做字段存在性、类型、空值校验。
        JsonNode expressionNode = arguments.path("expression");
        if (!expressionNode.isTextual() || !StringUtils.hasText(expressionNode.asText())) {
            throw new IllegalArgumentException("calculate 工具缺少必填参数 expression");
        }

        String expression = expressionNode.asText();

        // 每次执行创建一个 SafeCalculator。
        //
        // SafeCalculator 内部有 expression/index 这类解析状态，
        // 使用新对象可以避免多线程请求之间共享状态。
        SafeCalculator calculator = new SafeCalculator();
        BigDecimal result = calculator.calculate(expression);

        Map<String, Object> toolResult = Map.of(
                "expression", expression,
                "result", result.toPlainString()
        );

        try {
            // 工具结果仍然返回 JSON 字符串。
            // 这样模型第二次请求时能明确知道：
            // - expression 是原表达式
            // - result 是计算结果
            return objectMapper.writeValueAsString(toolResult);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("计算工具结果序列化失败", exception);
        }
    }
}
