package com.example.aiagent.tool;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;

/**
 * 查询当前时间工具。
 *
 * 这是第三阶段的第一个工具，刻意保持简单：
 * - 不查数据库。
 * - 不调用外部接口。
 * - 不需要用户授权。
 *
 * 它适合用来理解 Tool Calling 的完整闭环。
 */
@Component
@RequiredArgsConstructor
public class GetCurrentTimeTool implements AiTool {

    private static final ZoneId DEFAULT_ZONE_ID = ZoneId.of("Asia/Shanghai");
    private static final DateTimeFormatter FORMATTER = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    /**
     * Jackson JSON 工具。
     *
     * 这里用于把 Java Map 转成 JSON 字符串。
     * 工具结果最终要放到 role=tool 的 content 字段里，
     * 而 OpenAI 兼容协议要求 content 是字符串。
     */
    private final ObjectMapper objectMapper;

    @Override
    public String name() {
        // 工具名必须稳定。
        //
        // 这个返回值会出现在两个地方：
        // 1. 请求模型时的 tools[0].function.name。
        // 2. 模型返回 tool_calls[0].function.name。
        //
        // ToolRegistry 也是根据这个名字找到当前工具。
        return "getCurrentTime";
    }

    @Override
    public String description() {
        // description 是写给模型看的，不是写给用户看的。
        //
        // 模型会根据这段描述判断：
        // 用户问“现在几点？”时，是否应该调用 getCurrentTime。
        //
        // 描述越具体，模型越容易选对工具。
        return "查询服务器当前时间。当用户询问现在几点、今天日期、当前时间时使用。";
    }

    @Override
    public Map<String, Object> parametersSchema() {
        // getCurrentTime 不需要任何参数。
        //
        // 所以：
        // - properties 为空对象。
        // - required 为空数组。
        // - additionalProperties=false 表示不要让模型额外生成参数。
        //
        // 后续 calculate 会在 properties 里声明 expression 参数。
        return Map.of(
                "type", "object",
                "properties", Map.of(),
                "required", List.of(),
                "additionalProperties", false
        );
    }

    @Override
    public String execute(JsonNode arguments) {
        // execute 是后端真正执行工具的地方。
        //
        // 参数 arguments：
        // - 来自模型返回的 tool_calls.function.arguments。
        // - 当前工具不需要参数，所以这里不会读取它。
        //
        // 这里使用服务器时间，而不是模型自己回答的时间。
        // 这就是工具调用的价值：实时、确定、可审计。
        LocalDateTime now = LocalDateTime.now(DEFAULT_ZONE_ID);

        // 构造工具结果。
        //
        // 使用 Map 而不是直接拼字符串的好处：
        // - 字段结构清晰。
        // - 后续加字段方便。
        // - 模型更容易理解 timezone/currentTime 的含义。
        Map<String, Object> result = Map.of(
                "timezone", DEFAULT_ZONE_ID.getId(),
                "currentTime", now.format(FORMATTER)
        );

        try {
            // 工具结果用 JSON 字符串返回，便于模型稳定理解字段含义。
            return objectMapper.writeValueAsString(result);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("当前时间工具结果序列化失败", exception);
        }
    }
}
