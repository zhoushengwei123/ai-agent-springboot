package com.example.aiagent.controller;

import com.example.aiagent.mcp.McpRemoteTool;
import com.example.aiagent.mcp.McpToolManager;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * MCP Client 演示控制器（第七阶段步骤 4 新增）。
 *
 * 职责：
 *   暴露 HTTP 接口，让我们能"作为 MCP Client"操作远程工具：
 *     1. 查看所有已连接的远程 Server 和它们的工具
 *     2. 调用某个远程工具
 *
 * 这个 Controller 的价值：
 *   不写它的话，远程工具只是注册了但没法手动验证。
 *   有了它，可以用 Apifox 直接调，验证"我们连上了 Server + 能调它的工具"。
 *
 * 注意：
 *   这些接口是"演示 MCP Client 能力"用的，不是 Agent 正式接入。
 *   Agent 正式接入远程工具是把这些 McpRemoteTool 喂给 AgentExecutor（见 step4 文档）。
 */
@Slf4j
@RestController
@RequestMapping("/api/mcp/client")
@RequiredArgsConstructor
public class McpClientDemoController {

    private final McpToolManager mcpToolManager;
    private final ObjectMapper objectMapper;

    /**
     * 列出所有已连接的远程工具。
     *
     * 用途：看 MCP Client 连上了哪些 Server、拉到了哪些工具。
     *
     * GET /api/mcp/client/tools
     */
    @GetMapping("/tools")
    public ResponseEntity<List<Map<String, Object>>> listRemoteTools() {
        return ResponseEntity.ok(mcpToolManager.describeRemoteTools());
    }

    /**
     * 调用一个远程工具。
     *
     * 用途：手动验证"远程工具能调通"。
     *
     * POST /api/mcp/client/tools/{registryKey}/call
     * Body: { "参数名": "参数值" }   （直接作为工具 arguments）
     *
     * registryKey 格式：serverName:toolName（从 listRemoteTools 能看到）
     *
     * 示例：
     *   POST /api/mcp/client/tools/local-server:getCurrentTime/call
     *   Body: {}
     */
    @PostMapping("/tools/{serverName}/{toolName}/call")
    public ResponseEntity<Map<String, Object>> callRemoteTool(
            @PathVariable String serverName,
            @PathVariable String toolName,
            @RequestBody(required = false) JsonNode arguments) {

        String registryKey = serverName + ":" + toolName;
        McpRemoteTool tool = mcpToolManager.getRemoteTool(registryKey);
        if (tool == null) {
            return ResponseEntity.badRequest().body(Map.of(
                    "error", "远程工具不存在：" + registryKey
            ));
        }

        // arguments 可能为空（getCurrentTime 这种无参工具）。
        JsonNode args = arguments != null ? arguments : objectMapper.createObjectNode();

        try {
            String result = tool.execute(args);
            return ResponseEntity.ok(Map.of(
                    "registryKey", registryKey,
                    "success", true,
                    "result", result
            ));
        } catch (Exception e) {
            log.warn("远程工具调用失败 registryKey={}, error={}", registryKey, e.getMessage());
            return ResponseEntity.ok(Map.of(
                    "registryKey", registryKey,
                    "success", false,
                    "error", e.getMessage()
            ));
        }
    }
}
