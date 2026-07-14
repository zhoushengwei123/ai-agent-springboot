package com.example.aiagent.service;

import com.example.aiagent.config.McpProperties;
import com.example.aiagent.mcp.McpPromptDefinition;
import com.example.aiagent.mcp.McpResourceDefinition;
import com.example.aiagent.mcp.McpSession;
import com.example.aiagent.mcp.McpToolDefinition;
import com.example.aiagent.tool.AiTool;
import com.example.aiagent.tool.ToolRegistry;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * MCP 服务端核心逻辑（第七阶段步骤 1 新增，步骤 2 扩展原语）。
 *
 * 职责：
 *   1. 处理 MCP 协议的所有核心请求：initialize / tools/list / tools/call /
 *      resources/list / resources/read / prompts/list / prompts/get。
 *   2. 管理会话（创建、查询、销毁）。
 *
 * 作用边界：
 *   只管"协议逻辑"，不管 HTTP 传输细节（那是 McpController 的事）。
 *   只管"调用谁"，不管"工具怎么实现"（业务逻辑复用 ToolRegistry）。
 *
 * 协作：
 *   - McpController：把 HTTP 请求体解析后传进来，拿回响应体
 *   - ToolRegistry：复用第三阶段的工具，执行 tools/call
 *   - McpProperties：读协议版本、服务端元信息、资源目录
 *
 * 会话存储（学习阶段简化）：
 *   内存 ConcurrentHashMap<sessionId, McpSession>。
 *   进程重启会丢，学习阶段可接受。
 *   企业级要改成 Redis / 数据库持久化。
 *
 * MCP 工具结果格式（重要，tools/call 的返回结构）：
 *   {
 *     "content": [ { "type": "text", "text": "结果文本" } ],
 *     "isError": false
 *   }
 *   - content 是数组，因为 MCP 允许返回多段内容（文本、图片等）
 *   - isError 区分"协议错误"和"业务失败"：
 *     协议错误（unknown tool / 参数错）→ Controller 返回 JSON-RPC error
 *     业务失败（工具抛异常）→ 这里返回 isError=true
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class McpServerService {

    /** 会话表：sessionId → 会话对象。并发安全。 */
    private final Map<String, McpSession> sessions = new ConcurrentHashMap<>();

    private final McpProperties mcpProperties;
    private final ToolRegistry toolRegistry;
    private final ObjectMapper objectMapper;

    // ============================================================
    // 生命周期：initialize / initialized / destroy
    // ============================================================

    /**
     * 处理 initialize 请求（握手）。
     *
     * 流程：
     *   1. 读客户端要的协议版本
     *   2. 协商（我们固定 2025-06-18，不一致也返回我们的版本）
     *   3. 创建会话，生成 Mcp-Session-Id
     *   4. 声明我们的能力（tools + resources + prompts）
     *
     * @param params 客户端 initialize 请求的 params
     * @return 握手响应（result 部分） + 创建的会话 ID（用于设响应头）
     */
    public InitializeResult handleInitialize(JsonNode params) {
        // 第 1 步：读客户端协议版本和名称（不一致也能握手，返回我们自己支持的）。
        String clientVersion = params.path("protocolVersion").asText("");
        String clientName = params.path("clientInfo").path("name").asText("unknown");
        log.info("MCP initialize, client={}, client 请求版本={}, server 支持版本={}",
                clientName, clientVersion, mcpProperties.getProtocolVersion());

        // 第 2 步：创建会话（生成会话 ID）。
        McpSession session = new McpSession(mcpProperties.getProtocolVersion(), clientName);
        sessions.put(session.getSessionId(), session);

        // 第 3 步：构造响应 result（按规范字段顺序）。
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("protocolVersion", mcpProperties.getProtocolVersion());
        // 声明能力：我们提供 tools + resources + prompts（步骤 2 全部支持）。
        // listChanged=false 表示这些列表不会动态变化（变了要主动通知客户端）。
        result.put("capabilities", Map.of(
                "tools", Map.of("listChanged", false),
                "resources", Map.of("listChanged", false, "subscribe", false),
                "prompts", Map.of("listChanged", false)
        ));
        // 服务端元信息。
        result.put("serverInfo", Map.of(
                "name", mcpProperties.getServerName(),
                "version", mcpProperties.getServerVersion()
        ));

        return new InitializeResult(result, session.getSessionId());
    }

    /**
     * 处理 notifications/initialized 通知。
     *
     * 这是个通知（没有 id，不需要响应）。服务端只记录一下会话进入正式交互阶段。
     */
    public void handleInitialized(String sessionId) {
        log.info("MCP 会话 {} 进入正式交互阶段", sessionId);
    }

    /**
     * 校验会话存在。tools/list、tools/call 等正式请求都要先校验。
     *
     * @throws IllegalArgumentException 会话不存在时抛（Controller 转成 JSON-RPC error）
     */
    public void validateSession(String sessionId) {
        if (sessionId == null || sessionId.isBlank()) {
            throw new IllegalArgumentException("缺少 Mcp-Session-Id 请求头");
        }
        if (!sessions.containsKey(sessionId)) {
            throw new IllegalArgumentException("无效或已过期的 Mcp-Session-Id：" + sessionId);
        }
    }

    /**
     * 销毁会话（客户端 DELETE 时调用）。
     */
    public void destroySession(String sessionId) {
        sessions.remove(sessionId);
        log.info("MCP 会话已销毁 sessionId={}", sessionId);
    }

    // ============================================================
    // Tools 原语：tools/list / tools/call
    // ============================================================

    /**
     * 处理 tools/list 请求（列出所有工具）。
     *
     * 设计决策（步骤 2）：
     *   本方法暴露 ToolRegistry 里所有"查询型"工具（isActionTool=false）。
     *   动作型工具（sendNotification）不暴露，因为 MCP 调用没有人工确认环节，
     *   直接暴露动作型工具会有"未授权执行"的风险。
     *
     * @return tools/list 响应的 result 部分
     */
    public Map<String, Object> handleListTools() {
        // 遍历 ToolRegistry 所有工具，过滤掉动作型，转成 MCP 格式。
        // 具体转换逻辑在 buildToolDefinitions() 里。
        return Map.of("tools", buildToolDefinitions());
    }

    /**
     * 处理 tools/call 请求（调用工具）。
     *
     * 流程：
     *   1. 读 toolName 和 arguments
     *   2. 校验工具存在（不存在 → 抛异常 → Controller 返回 JSON-RPC error）
     *   3. 调 ToolRegistry.execute 真正执行
     *   4. 把结果包成 MCP 的 content 格式
     *
     * @param params tools/call 请求的 params（含 name 和 arguments）
     * @return tools/call 响应的 result 部分
     * @throws IllegalArgumentException 工具不存在时抛
     */
    public Map<String, Object> handleCallTool(JsonNode params) {
        // 第 1 步：读工具名和参数。
        String toolName = params.path("name").asText("");
        JsonNode arguments = params.path("arguments");
        if (toolName.isBlank()) {
            throw new IllegalArgumentException("tools/call 缺少必填参数 name");
        }

        // 第 2 步：校验工具存在 + 是否动作型（动作型不允许通过 MCP 调用）。
        AiTool tool = toolRegistry.getTool(toolName);
        if (tool == null) {
            throw new IllegalArgumentException("未知的 MCP 工具：" + toolName);
        }
        if (tool.isActionTool()) {
            // 安全策略：MCP 客户端通常是远程 AI 应用，没有人工确认环节。
            // 暴露动作型工具（如发通知）会有未授权执行风险。
            throw new IllegalArgumentException(
                    "工具 " + toolName + " 是动作型工具，出于安全考虑不允许通过 MCP 调用");
        }

        log.info("MCP tools/call, toolName={}, arguments={}", toolName, arguments);

        // 第 3 步：执行工具（复用 ToolRegistry，业务逻辑零修改）。
        try {
            String result = toolRegistry.execute(toolName, arguments);

            // 第 4 步：包成 MCP content 格式（必须用 content 数组，type=text）。
            Map<String, Object> textContent = new LinkedHashMap<>();
            textContent.put("type", "text");
            textContent.put("text", result);
            return Map.of(
                    "content", List.of(textContent),
                    "isError", false
            );
        } catch (Exception e) {
            // 工具执行失败：返回 isError=true 的结果（不是 JSON-RPC error）。
            // 注意区分：协议错误（unknown tool）用 JSON-RPC error；
            //          工具业务失败（执行抛异常）用 isError=true。
            log.warn("MCP 工具执行失败 toolName={}, error={}", toolName, e.getMessage());
            Map<String, Object> textContent = new LinkedHashMap<>();
            textContent.put("type", "text");
            textContent.put("text", "工具执行失败：" + e.getMessage());
            return Map.of(
                    "content", List.of(textContent),
                    "isError", true
            );
        }
    }

    // ============================================================
    // Resources 原语（步骤 2）：resources/list / resources/read
    // ============================================================

    /**
     * 处理 resources/list 请求（列出所有可用资源）。
     *
     * 本步骤的 Resources 实现：扫描 resourceDir 目录下的所有文件，
     * 每个文件作为一个 Resource 暴露给客户端。
     */
    public Map<String, Object> handleListResources() {
        List<McpResourceDefinition> resources = buildResourceDefinitions();
        return Map.of("resources", resources);
    }

    /**
     * 处理 resources/read 请求（读取指定资源内容）。
     *
     * @param params 含 uri 字段，指向要读的资源
     * @return resources/read 响应的 result 部分
     */
    public Map<String, Object> handleReadResource(JsonNode params) {
        String uri = params.path("uri").asText("");
        if (uri.isBlank()) {
            throw new IllegalArgumentException("resources/read 缺少必填参数 uri");
        }

        // 安全：只允许读 resourceDir 下的文件（防路径穿越攻击）。
        Path resourcePath = resolveResourcePath(uri);
        if (!Files.isReadable(resourcePath)) {
            throw new IllegalArgumentException("资源不存在或不可读：" + uri);
        }

        try {
            String content = Files.readString(resourcePath, StandardCharsets.UTF_8);
            String fileName = resourcePath.getFileName().toString();
            String mimeType = guessMimeType(fileName);

            // MCP resources/read 响应结构（注意 contents 是数组）：
            // {
            //   "contents": [ { "uri":"...", "mimeType":"...", "text":"..." } ]
            // }
            Map<String, Object> contentItem = new LinkedHashMap<>();
            contentItem.put("uri", uri);
            contentItem.put("mimeType", mimeType);
            contentItem.put("text", content);

            return Map.of("contents", List.of(contentItem));
        } catch (IOException e) {
            throw new IllegalStateException("读取资源失败：" + uri, e);
        }
    }

    // ============================================================
    // Prompts 原语（步骤 2）：prompts/list / prompts/get
    // ============================================================

    /**
     * 处理 prompts/list 请求（列出所有提示模板）。
     *
     * 本步骤预置 2 个提示模板（代码审查 + 日志分析），演示概念。
     */
    public Map<String, Object> handleListPrompts() {
        return Map.of("prompts", buildPromptDefinitions());
    }

    /**
     * 处理 prompts/get 请求（获取提示模板内容）。
     *
     * @param params 含 name 和 arguments
     * @return prompts/get 响应的 result 部分（含 messages 数组）
     */
    public Map<String, Object> handleGetPrompt(JsonNode params) {
        String name = params.path("name").asText("");
        JsonNode arguments = params.path("arguments");

        String template = renderPromptTemplate(name, arguments);
        if (template == null) {
            throw new IllegalArgumentException("未知的提示模板：" + name);
        }

        // MCP prompts/get 响应结构（messages 数组，每条有 role 和 content）：
        // {
        //   "description": "...",
        //   "messages": [ { "role":"user", "content":{ "type":"text", "text":"..." } } ]
        // }
        Map<String, Object> message = Map.of(
                "role", "user",
                "content", Map.of("type", "text", "text", template)
        );
        return Map.of(
                "description", "服务端预定义提示模板",
                "messages", List.of(message)
        );
    }

    // ============================================================
    // 私有：工具定义构建
    // ============================================================

    /**
     * 把 ToolRegistry 里所有查询型工具转成 MCP 工具定义。
     *
     * 复用第三阶段的 AiTool，不重写工具逻辑。
     * MCP 的 inputSchema = AiTool 的 parameters_schema（同一个 JSON Schema）。
     */
    private List<McpToolDefinition> buildToolDefinitions() {
        List<McpToolDefinition> result = new ArrayList<>();
        // 通过 schema 列表反推工具名（schema.function.name），再用 getTool 拿对象判断是否动作型。
        // 这样不污染 ToolRegistry 的 API。
        for (Map<String, Object> schema : toolRegistry.getOpenAiToolSchemas()) {
            @SuppressWarnings("unchecked")
            Map<String, Object> function = (Map<String, Object>) schema.get("function");
            String toolName = (String) function.get("name");
            AiTool tool = toolRegistry.getTool(toolName);
            if (tool != null && !tool.isActionTool()) {
                @SuppressWarnings("unchecked")
                Map<String, Object> inputSchema = (Map<String, Object>) function.get("parameters");
                result.add(new McpToolDefinition(
                        toolName,
                        tool.description(),
                        inputSchema
                ));
            }
        }
        return result;
    }

    // ============================================================
    // 私有：Resources 构建
    // ============================================================

    /**
     * 扫描 resourceDir，把每个文件转成一个 Resource 定义。
     */
    private List<McpResourceDefinition> buildResourceDefinitions() {
        List<McpResourceDefinition> resources = new ArrayList<>();
        Path dir = Path.of(mcpProperties.getResourceDir());
        if (!Files.isDirectory(dir)) {
            log.debug("资源目录不存在，返回空列表：{}", dir);
            return resources;
        }
        try (var paths = Files.list(dir)) {
            paths.filter(Files::isRegularFile).forEach(path -> {
                String fileName = path.getFileName().toString();
                String uri = "file:///" + fileName;
                resources.add(new McpResourceDefinition(
                        uri,
                        fileName,
                        "本地资源：" + fileName,
                        guessMimeType(fileName),
                        null
                ));
            });
        } catch (IOException e) {
            log.warn("扫描资源目录失败：{}", e.getMessage());
        }
        return resources;
    }

    /**
     * 把 URI 解析成本地文件路径，并做路径穿越防护。
     *
     * 安全要点：客户端可能传 uri="file:///../../../etc/passwd" 想越权读文件。
     * 这里强制只读 resourceDir 下的文件。
     */
    private Path resolveResourcePath(String uri) {
        // 简单解析：file:///xxx → 取最后一段文件名，拼到 resourceDir 下。
        String fileName;
        if (uri.startsWith("file:///")) {
            fileName = uri.substring("file:///".length());
        } else if (uri.startsWith("file://")) {
            fileName = uri.substring("file://".length());
        } else {
            fileName = uri;
        }
        // 防路径穿越：只取文件名，丢弃任何路径前缀。
        fileName = Path.of(fileName).getFileName().toString();
        return Path.of(mcpProperties.getResourceDir()).resolve(fileName).normalize();
    }

    /**
     * 根据扩展名猜 MIME 类型（学习阶段简单实现）。
     */
    private String guessMimeType(String fileName) {
        String lower = fileName.toLowerCase();
        if (lower.endsWith(".md")) return "text/markdown";
        if (lower.endsWith(".txt")) return "text/plain";
        if (lower.endsWith(".json")) return "application/json";
        if (lower.endsWith(".html")) return "text/html";
        return "application/octet-stream";
    }

    // ============================================================
    // 私有：Prompts 构建
    // ============================================================

    /**
     * 预置提示模板列表。
     */
    private List<McpPromptDefinition> buildPromptDefinitions() {
        List<McpPromptDefinition> prompts = new ArrayList<>();

        // 模板 1：代码审查
        prompts.add(new McpPromptDefinition(
                "code-review",
                "审查 Java 代码，找出潜在问题（空指针、资源泄漏、线程安全等）",
                List.of(Map.of(
                        "name", "code",
                        "description", "要审查的 Java 代码片段",
                        "required", true
                ))
        ));

        // 模板 2：日志分析
        prompts.add(new McpPromptDefinition(
                "log-analyze",
                "分析日志文本，定位错误原因并给出修复建议",
                List.of(Map.of(
                        "name", "logs",
                        "description", "要分析的日志文本",
                        "required", true
                ))
        ));

        return prompts;
    }

    /**
     * 渲染提示模板（把参数填进去）。
     *
     * @return 渲染后的提示文本；模板不存在返回 null
     */
    private String renderPromptTemplate(String name, JsonNode arguments) {
        return switch (name) {
            case "code-review" -> {
                String code = arguments.path("code").asText("（未提供代码）");
                yield """
                        请审查以下 Java 代码，重点关注：
                        1. 空指针风险
                        2. 资源泄漏（未关闭的流/连接）
                        3. 线程安全问题
                        4. 异常处理是否合理

                        代码：
                        ```
                        %s
                        ```
                        """.formatted(code);
            }
            case "log-analyze" -> {
                String logs = arguments.path("logs").asText("（未提供日志）");
                yield """
                        请分析以下日志，找出：
                        1. 错误的根本原因
                        2. 受影响的功能
                        3. 修复建议

                        日志：
                        ```
                        %s
                        ```
                        """.formatted(logs);
            }
            default -> null;
        };
    }

    // ============================================================
    // 返回值封装
    // ============================================================

    /**
     * initialize 处理结果（响应体 result + 会话 ID）。
     *
     * Controller 需要会话 ID 来设置 Mcp-Session-Id 响应头。
     */
    public record InitializeResult(Map<String, Object> result, String sessionId) {
    }
}
