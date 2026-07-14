package com.example.aiagent.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * MCP 远程服务端配置（第七阶段步骤 4 新增）。
 *
 * 职责：
 *   配置"我们的应用要连哪些外部 MCP Server"。
 *   这是 MCP Client 能力的入口配置。
 *
 * 场景：
 *   step1~2 我们做了 MCP Server（暴露工具给别人）。
 *   step4 我们做 MCP Client（消费别人的工具）。
 *   典型用法：连上自己 step1 写的 Server（localhost:8081/mcp），
 *            验证"同一套代码既能当 Server 又能当 Client"。
 *
 * 协作：
 *   被 McpToolManager 读取（启动时连所有配置的 Server，拉取工具列表）。
 *
 * 对应 application.yml 的 mcp.client 配置块。
 */
@Getter
@Setter
@Component
@ConfigurationProperties(prefix = "mcp.client")
public class McpRemoteServerProperties {

    /**
     * 要连接的外部 MCP Server 列表。
     *
     * 每个配置项：
     *   - name：本地标识名（用于日志和调试）
     *   - url：Server 的 Streamable HTTP 端点（如 http://localhost:8081/mcp）
     *   - enabled：是否启用（可以配置多个但只启用部分）
     */
    private List<RemoteServer> servers = new ArrayList<>();

    /**
     * 单个远程 Server 配置。
     */
    @Getter
    @Setter
    public static class RemoteServer {
        /** 本地标识名（日志/调试用）。 */
        private String name;
        /** Server 的 Streamable HTTP 端点 URL。 */
        private String url;
        /** 是否启用。 */
        private boolean enabled = true;
    }
}
