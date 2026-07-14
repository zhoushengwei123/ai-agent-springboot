package com.example.aiagent.mcp;

import com.example.aiagent.tool.AiTool;
import com.fasterxml.jackson.databind.JsonNode;
import lombok.extern.slf4j.Slf4j;

import java.util.List;
import java.util.Map;

/**
 * MCP 远程工具适配器（第七阶段步骤 4 新增）。
 *
 * ★ 这一步的核心设计：适配器模式（Adapter Pattern）。
 *
 * 作用：
 *   把一个"远程 MCP 工具"伪装成一个"本地 AiTool"。
 *   这样第三阶段的 ToolRegistry / 第六阶段的 AgentExecutor 都不用改一行代码，
 *   就能用上远程工具。
 *
 * 工作原理：
 *   AiTool 接口要求实现 4 个方法：name / description / parametersSchema / execute。
 *   McpRemoteTool 把这 4 个方法的实现"委托"给远程 Server：
 *     name()            → 握手时从 tools/list 拿到的工具名
 *     description()     → 握手时从 tools/list 拿到的描述
 *     parametersSchema()→ 握手时从 tools/list 拿到的 inputSchema
 *     execute()         → 真正执行时，调 McpClient.callTool 把请求转发给远程 Server
 *
 * 设计价值（适配器模式的威力）：
 *   AgentExecutor 只认 AiTool 接口，不关心工具是"本地 Java 类"还是"远程 MCP 服务"。
 *   对 Agent 来说，远程工具和本地工具完全一样。
 *   → 这就是 MCP "标准化"的终极价值：工具的位置对调用方透明。
 *
 * 和本地工具的区别：
 *   本地工具（GetCurrentTimeTool）：execute 在同进程内执行，微秒级
 *   远程工具（McpRemoteTool）：execute 走 HTTP 到远程 Server，毫秒级
 *   但接口契约一致，Agent 感知不到差异。
 */
@Slf4j
public class McpRemoteTool implements AiTool {

    /** 工具名（从远程 Server 拉来的）。 */
    private final String toolName;

    /** 工具描述（从远程 Server 拉来的）。 */
    private final String toolDescription;

    /** 输入参数 schema（从远程 Server 拉来的，MCP 的 inputSchema）。 */
    private final Map<String, Object> inputSchema;

    /** 持有 McpClient 引用，execute 时用它转发请求。 */
    private final McpClient mcpClient;

    public McpRemoteTool(String toolName, String toolDescription,
                         Map<String, Object> inputSchema, McpClient mcpClient) {
        this.toolName = toolName;
        this.toolDescription = toolDescription;
        this.inputSchema = inputSchema;
        this.mcpClient = mcpClient;
    }

    @Override
    public String name() {
        return toolName;
    }

    @Override
    public String description() {
        return toolDescription;
    }

    /**
     * 参数 schema。
     *
     * 这里有个细节：MCP 用 "inputSchema"，OpenAI Tool Calling 用 "parameters"。
     * 但 AiTool 接口的 parametersSchema() 返回的是 JSON Schema 的"内容"，
     * 不带外层 "inputSchema" 或 "parameters" 的 key。
     * 所以这里直接返回从远程拿到的 inputSchema 对象本身即可。
     */
    @Override
    @SuppressWarnings("unchecked")
    public Map<String, Object> parametersSchema() {
        return inputSchema != null ? inputSchema : Map.of();
    }

    /**
     * 执行工具——这是适配器最关键的方法。
     *
     * 不是在本地跑 Java 代码，而是把调用转发给远程 MCP Server。
     *
     * @param arguments 调用参数（Agent 模型生成的，或 Controller 测试时传的）
     * @return 远程工具返回的结果文本
     */
    @Override
    public String execute(JsonNode arguments) {
        log.info("调用远程 MCP 工具 server={}, tool={}, args={}",
                mcpClient.getServerUrl(), toolName, arguments);
        // 把执行委托给 McpClient（它会 POST tools/call 到远程 Server）。
        return mcpClient.callTool(toolName, arguments);
    }

    /**
     * 远程工具默认是查询型（isActionTool=false）。
     *
     * 安全考虑：远程工具的副作用不可控（我们不知道远端工具会做什么）。
     * 如果某个远程工具确实是动作型，应该单独配置或在适配器里覆盖。
     * 学习阶段统一按查询型处理。
     */
    @Override
    public boolean isActionTool() {
        return false;
    }
}
