package com.example.aiagent.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * MCP 客户端（第七阶段步骤 4 新增）。
 *
 * 职责：
 *   作为 Host/Client 角色，向外部 MCP Server 发送 JSON-RPC 请求。
 *   完整实现 MCP 生命周期：initialize → initialized → 交互 → 关闭。
 *
 * 作用边界：
 *   只管"协议通信"——握手、发请求、收响应、管会话。
 *   不管"工具怎么用"（那是 McpRemoteTool 适配器的事）。
 *
 * 一个 McpClient 实例对应一个远程 Server。
 *   每个 Client 内部维护自己的 sessionId（握手时从 Server 拿）。
 *
 * Streamable HTTP 客户端要点：
 *   1. 所有请求 POST 到同一个 URL（Server 的端点）
 *   2. initialize 响应里拿 Mcp-Session-Id，后续请求都带上
 *   3. 每个请求都是独立的 HTTP 调用（无状态优先）
 *
 * 注意：本类不是 Spring 单例意义上的"全局一个"。
 *   而是每个远程 Server 对应一个实例（由 McpToolManager 手动 new 出来）。
 *   所以这里不用 @Component 注解，构造时注入 ObjectMapper + RestClient.Builder。
 */
@Slf4j
public class McpClient {

    /** JSON-RPC id 自增计数器（同一个会话内每个请求 id 递增）。 */
    private final AtomicInteger idCounter = new AtomicInteger(0);

    private final String serverName;
    private final String serverUrl;
    private final ObjectMapper objectMapper;
    private final RestClient restClient;

    /** 握手成功后保存的会话 ID（后续请求的 Mcp-Session-Id 头）。 */
    private String sessionId;

    /** 是否已初始化（initialize + initialized 完成）。 */
    private boolean initialized = false;

    public McpClient(String serverName, String serverUrl,
                     ObjectMapper objectMapper, RestClient.Builder restClientBuilder) {
        this.serverName = serverName;
        this.serverUrl = serverUrl;
        this.objectMapper = objectMapper;
        this.restClient = restClientBuilder.clone().build();
    }

    /**
     * 执行 MCP 握手（initialize + notifications/initialized）。
     *
     * 流程：
     *   1. POST initialize → 拿 Mcp-Session-Id
     *   2. POST notifications/initialized → 正式进入交互阶段
     *
     * @return true 握手成功
     * @throws IllegalStateException 握手失败
     */
    public boolean initialize() {
        // 第 1 步：构造 initialize 请求。
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("protocolVersion", "2025-06-18");
        params.put("capabilities", Map.of());
        params.put("clientInfo", Map.of(
                "name", "ai-agent-learning-mcp-client",
                "version", "1.0.0"
        ));

        JsonNode response;
        try {
            response = sendRequest("initialize", params, null);
        } catch (Exception e) {
            throw new IllegalStateException("MCP initialize 失败 server=" + serverUrl
                    + ", error=" + e.getMessage(), e);
        }

        // 第 2 步：从响应头拿 Mcp-Session-Id（sendRequest 内部已存到 this.sessionId）。
        if (sessionId == null || sessionId.isBlank()) {
            throw new IllegalStateException("Server 未返回 Mcp-Session-Id：" + serverUrl);
        }

        // 第 3 步：发 notifications/initialized（通知，不需要响应）。
        sendNotification("notifications/initialized");

        initialized = true;
        log.info("MCP 握手成功 server={}, sessionId={}, serverInfo={}",
                serverUrl, sessionId,
                response.path("result").path("serverInfo"));
        return true;
    }

    /**
     * 拉取 Server 的工具列表（tools/list）。
     *
     * @return 工具定义数组（每个元素含 name/description/inputSchema）
     */
    public JsonNode listTools() {
        ensureInitialized();
        JsonNode response = sendRequest("tools/list", Map.of(), sessionId);
        return response.path("result").path("tools");
    }

    /**
     * 调用远程工具（tools/call）。
     *
     * @param toolName  工具名
     * @param arguments 工具参数
     * @return 工具执行结果（content 数组里的第一条 text）
     * @throws IllegalStateException 协议错误或工具执行失败（isError=true）
     */
    public String callTool(String toolName, JsonNode arguments) {
        ensureInitialized();

        Map<String, Object> params = new LinkedHashMap<>();
        params.put("name", toolName);
        params.put("arguments", arguments);

        JsonNode response = sendRequest("tools/call", params, sessionId);
        JsonNode result = response.path("result");

        // isError=true 表示工具业务失败（不是协议错误）。
        if (result.path("isError").asBoolean(false)) {
            String errorMsg = result.path("content").path(0).path("text").asText("未知错误");
            throw new IllegalStateException("远程工具执行失败：" + errorMsg);
        }

        // 提取 content 数组里第一条 text 类型的内容。
        JsonNode contents = result.path("content");
        if (contents.isArray() && !contents.isEmpty()) {
            for (JsonNode content : contents) {
                if ("text".equals(content.path("type").asText())) {
                    return content.path("text").asText();
                }
            }
        }
        return "";
    }

    /**
     * 销毁会话（DELETE /mcp）。
     */
    public void close() {
        if (sessionId == null) {
            return;
        }
        try {
            restClient.delete()
                    .uri(serverUrl)
                    .header("Mcp-Session-Id", sessionId)
                    .retrieve()
                    .toBodilessEntity();
            log.info("MCP 会话已关闭 server={}", serverUrl);
        } catch (Exception e) {
            log.warn("MCP 关闭会话失败（可忽略）server={}, error={}", serverUrl, e.getMessage());
        } finally {
            sessionId = null;
            initialized = false;
        }
    }

    public String getServerName() {
        return serverName;
    }

    public String getServerUrl() {
        return serverUrl;
    }

    public boolean isInitialized() {
        return initialized;
    }

    // ============================================================
    // 私有：HTTP 通信
    // ============================================================

    /**
     * 发送 JSON-RPC request（有 id，期待响应）。
     *
     * @param method    方法名
     * @param params    参数
     * @param sessionId 会话 ID（initialize 时为 null，其他请求必须带）
     * @return 完整响应 JSON
     */
    private JsonNode sendRequest(String method, Map<String, Object> params, String sessionId) {
        Map<String, Object> requestBody = new LinkedHashMap<>();
        requestBody.put("jsonrpc", "2.0");
        requestBody.put("id", idCounter.incrementAndGet());
        requestBody.put("method", method);
        requestBody.put("params", params);

        RestClient.RequestBodySpec spec = restClient.post()
                .uri(serverUrl)
                .contentType(MediaType.APPLICATION_JSON)
                .accept(MediaType.APPLICATION_JSON, MediaType.TEXT_EVENT_STREAM);
        if (sessionId != null) {
            spec.header("Mcp-Session-Id", sessionId);
        }

        // 用 exchange 拿响应头（initialize 时要从响应头读 Mcp-Session-Id）。
        return spec.body(requestBody).exchange((req, res) -> {
            // 读响应头里的 Mcp-Session-Id（initialize 握手时 Server 会返回）。
            String responseSessionId = res.getHeaders().getFirst("Mcp-Session-Id");
            if (responseSessionId != null && !responseSessionId.isBlank()) {
                this.sessionId = responseSessionId;
            }

            JsonNode body = objectMapper.readTree(res.getBody());
            // 检查是否是 JSON-RPC error 响应。
            if (body.has("error")) {
                JsonNode error = body.path("error");
                throw new IllegalStateException("MCP 协议错误 code="
                        + error.path("code").asInt() + ", message="
                        + error.path("message").asText());
            }
            return body;
        });
    }

    /**
     * 发送 JSON-RPC notification（无 id，不期待响应）。
     */
    private void sendNotification(String method) {
        Map<String, Object> requestBody = new LinkedHashMap<>();
        requestBody.put("jsonrpc", "2.0");
        requestBody.put("method", method);
        // notification 没有 id 字段。

        restClient.post()
                .uri(serverUrl)
                .contentType(MediaType.APPLICATION_JSON)
                .header("Mcp-Session-Id", sessionId)
                .body(requestBody)
                .retrieve()
                .toBodilessEntity();
    }

    private void ensureInitialized() {
        if (!initialized) {
            throw new IllegalStateException("McpClient 未初始化，请先调用 initialize()，server=" + serverUrl);
        }
    }
}
