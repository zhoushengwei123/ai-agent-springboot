package com.example.aiagent.tool;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.Map;

/**
 * AI 可调用工具的统一接口。
 *
 * 在 Tool Calling 里，大模型不会真正执行 Java 代码。
 * 大模型只会根据工具描述，返回类似“我要调用 getCurrentTime”的结构化指令。
 *
 * 后端真正要做的是：
 * 1. 把工具说明转换成 OpenAI 兼容的 tools schema。
 * 2. 收到模型的 tool_calls 后，根据 name 找到对应 Java 工具。
 * 3. 执行工具，把结果再作为 tool 消息发回模型。
 */
public interface AiTool {

    /**
     * 工具名称。
     *
     * 这个名字会暴露给大模型，也会出现在模型返回的 tool_calls 里。
     * 企业项目中要保持稳定，不要随意改名，否则历史 Prompt 和客户端可能失效。
     */
    String name();

    /**
     * 工具用途说明。
     *
     * 模型会根据 description 判断什么时候该调用这个工具。
     * 描述要具体，不要写成“一个工具”这种泛泛说明。
     */
    String description();

    /**
     * 工具参数 JSON Schema。
     *
     * getCurrentTime 当前不需要参数，所以 properties 为空。
     * 后续 calculate、queryUserById 会在这里声明参数名、类型、是否必填。
     */
    Map<String, Object> parametersSchema();

    /**
     * 是否是动作型工具。
     *
     * 查询型工具（getCurrentTime、queryOrderStatus 等）：只读操作，后端直接执行。
     * 动作型工具（sendNotification、改状态、删数据等）：有副作用，需要人工确认后才执行。
     *
     * 默认返回 false（查询型），动作型工具覆盖为 true。
     *
     * ToolCallingChatService 在收到模型的 tool_calls 后，
     * 会检查这个标记来决定是"直接执行"还是"创建 pending_action 等待确认"。
     */
    default boolean isActionTool() {
        return false;
    }

    /**
     * 生成人工确认提示内容。
     *
     * 只有动作型工具需要实现这个方法。
     * 返回一段人类可读的文字，告诉用户"即将执行什么操作"。
     *
     * 例如：
     *   "即将给 张三 发送短信通知，内容是：您的订单已发货。请确认是否执行？"
     *
     * @param arguments 模型生成的工具参数
     * @return 确认提示文字
     */
    default String buildConfirmMessage(JsonNode arguments) {
        return "即将执行操作：" + name() + "，请确认。";
    }

    /**
     * 执行工具。
     *
     * @param arguments 模型生成的工具参数，来自 tool_calls.function.arguments
     * @return 工具执行结果。OpenAI 兼容协议要求 tool 消息的 content 是字符串。
     */
    String execute(JsonNode arguments);

    /**
     * 转成 OpenAI 兼容 tools 数组里的单个工具定义。
     *
     * 发送给模型的大致结构：
     * {
     *   "type": "function",
     *   "function": {
     *     "name": "getCurrentTime",
     *     "description": "...",
     *     "parameters": {...}
     *   }
     * }
     *
     * 这个方法会在 ToolRegistry.getOpenAiToolSchemas() 中被调用。
     *
     * 返回值最终会进入模型请求体：
     *
     * {
     *   "model": "...",
     *   "messages": [...],
     *   "tools": [
     *     这里就是当前方法返回的 Map
     *   ],
     *   "tool_choice": "auto"
     * }
     *
     * 为什么用 default 方法：
     * 每个工具的 OpenAI 外层结构都一样，
     * 只有 name/description/parameters 不一样。
     * 放在接口默认方法里，可以避免每个工具重复写这段 Map 拼装代码。
     */
    default Map<String, Object> toOpenAiToolSchema() {
        return Map.of(
                "type", "function",
                "function", Map.of(
                        "name", name(),
                        "description", description(),
                        "parameters", parametersSchema()
                )
        );
    }
}
