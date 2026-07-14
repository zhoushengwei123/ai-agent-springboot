package com.example.aiagent.mcp;

import com.example.aiagent.config.McpRemoteServerProperties;
import com.example.aiagent.tool.AiTool;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PreDestroy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * MCP 工具管理器（第七阶段步骤 4 新增）。
 *
 * 职责：
 *   1. 应用启动后，连配置的所有远程 MCP Server（每个建一个 McpClient）。
 *   2. 对每个 Server 执行握手（initialize）+ 拉工具列表（tools/list）。
 *   3. 把每个远程工具包装成 McpRemoteTool（适配成本地 AiTool）。
 *   4. 应用关闭时，优雅断开所有 McpClient 会话。
 *
 * 作用边界：
 *   只管"远程工具的生命周期"——连接、注册、断开。
 *   不管"工具怎么被调用"（由 Agent / Controller 通过 getRemoteTools 拿走用）。
 *
 * 协作：
 *   - McpRemoteServerProperties：读要连哪些 Server
 *   - McpClient：实际通信
 *   - McpRemoteTool：远程工具适配器
 *
 * 设计决策：
 *   远程工具**不**自动注册到 ToolRegistry。
 *   原因：ToolRegistry 是 Agent 的默认工具池，自动注入远程工具会让 Agent
 *   在不知情的情况下依赖外部服务（外部 Server 挂了 Agent 就崩）。
 *   所以远程工具单独放这里，要用的地方（演示 Controller / 自定义 Agent）显式取。
 *
 * 容错：
 *   单个 Server 连接失败不影响其他 Server，也不阻止应用启动。
 *   学习阶段：连不上就跳过，记日志。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class McpToolManager {

    private final McpRemoteServerProperties properties;
    private final ObjectMapper objectMapper;
    private final RestClient.Builder restClientBuilder;

    /** 所有 McpClient 实例（一个远程 Server 一个）。 */
    private final List<McpClient> clients = new ArrayList<>();

    /** 所有远程工具（按"serverName:toolName"索引，避免跨 Server 同名冲突）。 */
    private final Map<String, McpRemoteTool> remoteTools = new ConcurrentHashMap<>();

    /**
     * 应用启动后自动连接所有配置的 Server。
     *
     * 用 @PostConstruct 或 ApplicationRunner 都行，这里用显式 connectAll() 方法，
     * 由 ApplicationRunner（见 McpClientBootstrap）调用，方便控制时机和异常。
     */
    public void connectAll() {
        for (McpRemoteServerProperties.RemoteServer server : properties.getServers()) {
            if (!server.isEnabled()) {
                log.info("MCP 远程 Server 已禁用，跳过：{}", server.getName());
                continue;
            }
            connectOne(server);
        }
        log.info("MCP 远程工具加载完成，共 {} 个工具", remoteTools.size());
    }

    /**
     * 连接单个 Server：握手 + 拉工具 + 注册。
     */
    private void connectOne(McpRemoteServerProperties.RemoteServer server) {
        try {
            log.info("连接 MCP Server: {} ({})", server.getName(), server.getUrl());

            McpClient client = new McpClient(
                    server.getName(), server.getUrl(),
                    objectMapper, restClientBuilder
            );
            client.initialize();
            clients.add(client);

            // 拉工具列表，逐个包装成 McpRemoteTool。
            JsonNode tools = client.listTools();
            int count = 0;
            for (JsonNode tool : tools) {
                String toolName = tool.path("name").asText("");
                if (toolName.isBlank()) {
                    continue;
                }
                String desc = tool.path("description").asText("");
                @SuppressWarnings("unchecked")
                Map<String, Object> inputSchema = objectMapper.convertValue(
                        tool.path("inputSchema"), Map.class);

                McpRemoteTool remoteTool = new McpRemoteTool(toolName, desc, inputSchema, client);
                // 用 "serverName:toolName" 做 key，避免跨 Server 工具同名冲突。
                String key = server.getName() + ":" + toolName;
                remoteTools.put(key, remoteTool);
                count++;
                log.info("  注册远程工具: {} (来自 {})", toolName, server.getName());
            }
            log.info("MCP Server {} 连接成功，注册 {} 个工具", server.getName(), count);
        } catch (Exception e) {
            // 容错：单个 Server 连接失败不影响其他。
            log.error("MCP Server 连接失败，跳过：{} ({}), error={}",
                    server.getName(), server.getUrl(), e.getMessage());
        }
    }

    /**
     * 获取所有已注册的远程工具。
     */
    public List<AiTool> getRemoteTools() {
        return new ArrayList<>(remoteTools.values());
    }

    /**
     * 获取所有远程工具的清单信息（调试/展示用）。
     *
     * @return 每个工具一条记录：server / name / description
     */
    public List<Map<String, Object>> describeRemoteTools() {
        List<Map<String, Object>> list = new ArrayList<>();
        remoteTools.forEach((key, tool) -> {
            String[] parts = key.split(":", 2);
            Map<String, Object> info = new LinkedHashMap<>();
            info.put("registryKey", key);
            info.put("server", parts.length == 2 ? parts[0] : "unknown");
            info.put("name", tool.name());
            info.put("description", tool.description());
            list.add(info);
        });
        return list;
    }

    /**
     * 按 key 精确获取单个远程工具（测试用）。
     */
    public McpRemoteTool getRemoteTool(String registryKey) {
        return remoteTools.get(registryKey);
    }

    /**
     * 应用关闭时优雅断开所有 Client。
     */
    @PreDestroy
    public void shutdown() {
        log.info("MCP 客户端关闭中，共 {} 个连接", clients.size());
        for (McpClient client : clients) {
            client.close();
        }
        clients.clear();
        remoteTools.clear();
    }
}
