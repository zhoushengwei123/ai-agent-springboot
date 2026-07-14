package com.example.aiagent.controller;

import com.example.aiagent.service.McpServerService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * MCP 单端点控制器（第七阶段步骤 1 新增，步骤 2 扩展三大原语分发）。
 *
 * 职责：
 *   按 Streamable HTTP 规范，用一个端点（默认 /mcp）处理所有 JSON-RPC 消息。
 *   负责"传输层"：解析请求、分发到 Service、组装响应、管理会话头。
 *
 * 作用边界：
 *   只管 HTTP 协议和 JSON-RPC 解析，不管业务逻辑（交给 McpServerService）。
 *
 * 规范要点（Streamable HTTP）：
 *   - 单端点，同时支持 POST（核心）和 DELETE（结束会话）
 *   - 客户端每个 JSON-RPC 消息都是一次独立的 POST
 *   - initialize 响应要带 Mcp-Session-Id 头
 *   - 后续正式请求的请求头要带 Mcp-Session-Id
 *
 * 本步骤简化（学习阶段）：
 *   - 只实现 POST（处理所有 JSON-RPC 消息）和 DELETE（销毁会话）
 *   - 不实现 GET（GET 是可选的，用于服务端主动推消息）
 *   - 不实现 SSE 流式（所有响应直接 application/json）
 *
 * JSON-RPC 错误码约定（规范定义的标准码）：
 *   -32600  Invalid Request（不是合法的 JSON-RPC 请求）
 *   -32601  Method not found（方法不存在）
 *   -32602  Invalid params（参数无效，如会话过期）
 *   -32603  Internal error（服务端内部错误）
 */
@Slf4j
@RestController
@RequiredArgsConstructor
public class McpController {

    /** 请求/响应头：MCP 会话 ID（规范规定的大小写）。 */
    private static final String HEADER_SESSION_ID = "Mcp-Session-Id";

    private final McpServerService mcpServerService;
    private final ObjectMapper objectMapper;

    /**
     * MCP 单端点：处理所有 JSON-RPC 请求（核心入口）。
     *
     * 流程：
     *   1. 解析 JSON-RPC：取 method、id、params
     *   2. initialize / notifications/* 不需要会话校验
     *   3. 其他方法都要先校验会话（validateSession）
     *   4. 按 method 分发到 Service
     *   5. 组装 JSON-RPC 响应（result 或 error）
     *   6. initialize 时额外设置 Mcp-Session-Id 响应头
     *
     * @param body      客户端 POST 的 JSON-RPC 消息体
     * @param sessionId 请求头里的 Mcp-Session-Id（initialize 时为空）
     */
    @PostMapping(value = "${mcp.endpoint:/mcp}", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<JsonNode> handleMcp(
            @RequestBody JsonNode body,
            @RequestHeader(value = HEADER_SESSION_ID, required = false) String sessionId) {

        // 第 1 步：解析 JSON-RPC 核心字段。
        String method = body.path("method").asText("");
        JsonNode id = body.has("id") ? body.get("id") : null;
        JsonNode params = body.path("params");

        log.info("MCP 收到请求 method={}, id={}, sessionId={}", method, id, sessionId);

        // 空方法体（客户端有时只发通知）：返回 202。
        if (method.isBlank()) {
            return ResponseEntity.accepted().build();
        }

        // 第 2 步：按 method 分发。
        try {
            return switch (method) {
                // ===== 生命周期 =====
                case "initialize" -> {
                    McpServerService.InitializeResult initResult =
                            mcpServerService.handleInitialize(params);
                    JsonNode response = buildSuccessResponse(id, initResult.result());
                    yield ResponseEntity.ok()
                            .header(HEADER_SESSION_ID, initResult.sessionId())
                            .contentType(MediaType.APPLICATION_JSON)
                            .body(response);
                }
                case "notifications/initialized" -> {
                    // 通知：无 id，规范要求返回 202 Accepted + 空 body。
                    mcpServerService.handleInitialized(sessionId);
                    yield ResponseEntity.accepted().build();
                }

                // ===== Tools 原语 =====
                case "tools/list" -> {
                    mcpServerService.validateSession(sessionId);
                    yield ResponseEntity.ok(buildSuccessResponse(id,
                            mcpServerService.handleListTools()));
                }
                case "tools/call" -> {
                    mcpServerService.validateSession(sessionId);
                    yield ResponseEntity.ok(buildSuccessResponse(id,
                            mcpServerService.handleCallTool(params)));
                }

                // ===== Resources 原语（步骤 2）=====
                case "resources/list" -> {
                    mcpServerService.validateSession(sessionId);
                    yield ResponseEntity.ok(buildSuccessResponse(id,
                            mcpServerService.handleListResources()));
                }
                case "resources/read" -> {
                    mcpServerService.validateSession(sessionId);
                    yield ResponseEntity.ok(buildSuccessResponse(id,
                            mcpServerService.handleReadResource(params)));
                }

                // ===== Prompts 原语（步骤 2）=====
                case "prompts/list" -> {
                    mcpServerService.validateSession(sessionId);
                    yield ResponseEntity.ok(buildSuccessResponse(id,
                            mcpServerService.handleListPrompts()));
                }
                case "prompts/get" -> {
                    mcpServerService.validateSession(sessionId);
                    yield ResponseEntity.ok(buildSuccessResponse(id,
                            mcpServerService.handleGetPrompt(params)));
                }

                // ===== 心跳 =====
                case "ping" -> ResponseEntity.ok(buildSuccessResponse(id, Map.of()));

                // ===== 未知方法 =====
                default -> ResponseEntity.ok(buildErrorResponse(id, -32601,
                        "未实现的 MCP 方法：" + method));
            };
        } catch (IllegalArgumentException e) {
            // 业务校验失败（如无效会话、未知工具）：返回 JSON-RPC error code -32602。
            log.warn("MCP 参数错误 method={}, msg={}", method, e.getMessage());
            return ResponseEntity.ok(buildErrorResponse(id, -32602, e.getMessage()));
        } catch (Exception e) {
            // 其他异常：返回 JSON-RPC internal error code -32603。
            log.error("MCP 处理异常 method={}", method, e);
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                    .body(buildErrorResponse(id, -32603, "服务端内部错误：" + e.getMessage()));
        }
    }

    /**
     * 销毁会话（客户端 DELETE /mcp 时调用）。
     *
     * 规范：客户端用 DELETE + Mcp-Session-Id 头显式结束会话。
     */
    @DeleteMapping(value = "${mcp.endpoint:/mcp}")
    public ResponseEntity<Void> deleteSession(
            @RequestHeader(value = HEADER_SESSION_ID, required = false) String sessionId) {
        if (sessionId != null) {
            mcpServerService.destroySession(sessionId);
        }
        return ResponseEntity.noContent().build();
    }

    // ============================================================
    // 私有：JSON-RPC 响应组装
    // ============================================================

    /**
     * 组装成功响应：{"jsonrpc":"2.0","id":...,"result":...}
     *
     * 注意：id 可能为 null（某些边界情况），序列化成 JSON 的 null。
     */
    private JsonNode buildSuccessResponse(JsonNode id, Map<String, Object> result) {
        ObjectNode response = objectMapper.createObjectNode();
        response.put("jsonrpc", "2.0");
        response.set("id", id == null ? response.nullNode() : id);
        response.set("result", objectMapper.valueToTree(result));
        return response;
    }

    /**
     * 组装错误响应：{"jsonrpc":"2.0","id":...,"error":{"code":..,"message":..}}
     */
    private JsonNode buildErrorResponse(JsonNode id, int code, String message) {
        ObjectNode response = objectMapper.createObjectNode();
        response.put("jsonrpc", "2.0");
        response.set("id", id == null ? response.nullNode() : id);
        ObjectNode error = response.putObject("error");
        error.put("code", code);
        error.put("message", message);
        return response;
    }
}
