package com.example.aiagent.tool;

import com.fasterxml.jackson.databind.JsonNode;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 工具注册中心。
 *
 * 企业项目里不要在 ChatService 里写一堆 if/else 判断工具名。
 * 更推荐把工具统一注册到一个 Registry：
 * - 新增工具时，只新增一个 AiTool 实现类。
 * - 调用工具时，统一从 Registry 根据 name 分发。
 * - 后续加权限、审计、限流、耗时统计，也可以集中放在这里。
 */
@Slf4j
@Component
public class ToolRegistry {

    private final Map<String, AiTool> toolMap;

    /**
     * 构造工具注册中心。
     *
     * @param tools Spring 容器中所有 AiTool 实现类。
     *
     * 当前项目里，Spring 会自动找到：
     * - GetCurrentTimeTool
     * - CalculateTool
     * - QueryUserByIdTool
     *
     * 后续你新增更多业务工具，
     * 只要它们也实现 AiTool 并加上 @Component，
     * Spring 就会自动把它们放进这个 List。
     */
    public ToolRegistry(List<AiTool> tools) {
        // 把 List<AiTool> 转成 Map<String, AiTool>。
        //
        // key：工具名，例如 getCurrentTime。
        // value：工具对象，例如 GetCurrentTimeTool 实例。
        //
        // 为什么要转 Map：
        // 模型返回 toolName 后，后端需要快速根据名称找到对应工具。
        // 如果每次都遍历 List，工具多了以后不够直接。
        this.toolMap = tools.stream()
                .collect(Collectors.toUnmodifiableMap(AiTool::name, Function.identity()));
    }

    /**
     * 根据工具名获取工具对象。
     *
     * ToolCallingChatService 在判断工具类型时需要拿到工具对象，
     * 调用 isActionTool() 来决定是直接执行还是创建 pending_action。
     *
     * @param toolName 工具名
     * @return 工具对象，不存在时返回 null
     */
    public AiTool getTool(String toolName) {
        return toolMap.get(toolName);
    }

    /**
     * 返回所有工具的 OpenAI 兼容 schema。
     *
     * 这个结果会放进请求体 tools 字段，告诉模型“后端有哪些工具可用”。
     */
    public List<Map<String, Object>> getOpenAiToolSchemas() {
        // 遍历所有已注册工具。
        // 每个工具调用 AiTool.toOpenAiToolSchema()，转成模型能理解的工具说明。
        //
        // 当前只有 getCurrentTime，所以返回数组里只有一个工具 schema。
        // 后续新增工具后，这里会自动返回多个 schema。
        return toolMap.values()
                .stream()
                .map(AiTool::toOpenAiToolSchema)
                .toList();
    }

    /**
     * 根据模型返回的工具名执行真实 Java 工具。
     *
     * @param toolName 模型返回的 function.name，例如 getCurrentTime。
     * @param arguments 模型返回的 function.arguments，已经被解析成 JsonNode。
     * @return 工具执行结果字符串，会作为 role=tool 的 content 发回模型。
     */
    public String execute(String toolName, JsonNode arguments) {
        // 根据工具名从注册表中查找工具对象。
        //
        // 如果 toolName = "getCurrentTime"，这里拿到的是 GetCurrentTimeTool。
        // 如果 toolName = "calculate"，这里拿到的是 CalculateTool。
        // 如果 toolName = "queryUserById"，这里拿到的是 QueryUserByIdTool。
        AiTool tool = toolMap.get(toolName);
        if (tool == null) {
            // 这里不能静默忽略。
            // 如果模型返回了一个后端没有注册的工具名，说明模型输出不可信或 schema 不一致。
            throw new IllegalStateException("未注册的工具：" + toolName);
        }

        // 记录开始时间，用于统计工具耗时。
        // 企业项目中工具调用耗时很重要，因为工具可能查数据库、调第三方接口。
        long startTime = System.currentTimeMillis();
        try {
            // 调用具体工具的 execute 方法。
            //
            // 这里是多态：
            // - 当前 tool 实际类型是 GetCurrentTimeTool，就进入 GetCurrentTimeTool.execute(arguments)。
            // - 当前 tool 实际类型是 CalculateTool，就进入 CalculateTool.execute(arguments)。
            // - 当前 tool 实际类型是 QueryUserByIdTool，就进入 QueryUserByIdTool.execute(arguments)。
            String result = tool.execute(arguments);
            log.info("工具调用成功 toolName={}, costMs={}, result={}",
                    toolName, System.currentTimeMillis() - startTime, result);
            return result;
        } catch (Exception exception) {
            log.error("工具调用失败 toolName={}, costMs={}",
                    toolName, System.currentTimeMillis() - startTime, exception);
            throw exception;
        }
    }
}
