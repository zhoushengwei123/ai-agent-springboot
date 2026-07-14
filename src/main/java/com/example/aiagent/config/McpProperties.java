package com.example.aiagent.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * MCP 服务端配置（第七阶段步骤 1 新增）。
 *
 * 职责：
 *   集中管理 MCP 单端点路径、协议版本、服务端元信息。
 *   和项目里其他配置类（ChatModelProperties / AgentProperties / RagProperties）保持同样风格。
 *
 * 协作：
 *   被 McpController / McpServerService 读取。
 *
 * 对应 application.yml 的 mcp 配置块。
 */
@Getter
@Setter
@Component
@ConfigurationProperties(prefix = "mcp")
public class McpProperties {

    /**
     * MCP 单端点路径。
     *
     * 规范建议叫 /mcp，但可以自定义。本步骤固定 /mcp。
     * Streamable HTTP 的核心特征：所有 JSON-RPC 消息都打到同一个 URL。
     */
    private String endpoint = "/mcp";

    /**
     * 支持的协议版本。
     *
     * 固定为 2025-06-18（当前正式版本）。
     * 客户端 initialize 时会带 protocolVersion，不一致也能握手，服务端返回自己支持的版本。
     */
    private String protocolVersion = "2025-06-18";

    /**
     * 服务端名称。
     *
     * initialize 响应的 serverInfo.name 字段，返回给客户端用于识别。
     */
    private String serverName = "ai-agent-learning-mcp-server";

    /**
     * 服务端版本。
     */
    private String serverVersion = "1.0.0";

    /**
     * 本地资源根目录（步骤 2 Resources 原语用）。
     *
     * MCP 的 Resources 允许客户端读取服务端的文件/数据。
     * 学习阶段从本地磁盘读，生产环境换成对象存储。
     */
    private String resourceDir = "./data/mcp-resources";

    /**
     * 是否放开 CORS（跨域资源共享）。
     *
     * 背景：MCP 规范要求 Streamable HTTP Server 校验 Origin 头防 DNS rebinding 攻击。
     * 但 MCP Inspector 是浏览器网页版，跨域访问 localhost:8081 会被浏览器拦截。
     *
     * 两阶段策略：
     *   学习阶段（corsEnabled=true）：放开 CORS 让 Inspector 能连
     *   生产阶段（corsEnabled=false）：严格校验 Origin 白名单
     *
     * 默认 true，方便用 Inspector 联调。上线前必须改成 false + 配 allowedOrigins。
     */
    private boolean corsEnabled = true;

    /**
     * 允许的 Origin 白名单（生产环境用）。
     *
     * corsEnabled=false 时生效：只有这里列出的 Origin 才能访问 MCP Server。
     * 典型值：你部署前端应用的域名，如 https://your-app.com。
     */
    private java.util.List<String> allowedOrigins = new java.util.ArrayList<>();
}
