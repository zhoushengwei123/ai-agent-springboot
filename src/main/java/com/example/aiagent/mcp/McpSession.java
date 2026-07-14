package com.example.aiagent.mcp;

import java.time.Instant;
import java.util.UUID;

/**
 * MCP 会话实体（第七阶段步骤 1 新增）。
 *
 * 作用：
 *   记录一个客户端和服务端之间的会话状态。
 *   initialize 握手成功后创建，客户端 DELETE 或超时后销毁。
 *
 * 作用边界：
 *   只是个数据容器（id + 元信息），不包含业务逻辑。
 *   会话的创建和销毁由 McpServerService 管理。
 *
 * 规范要求（Streamable HTTP）：
 *   - 会话 ID 要"全局唯一且密码学安全"，用 UUID 满足。
 *   - 会话 ID 通过 Mcp-Session-Id 响应头返回给客户端。
 *   - 后续请求的请求头要带这个 ID。
 */
public class McpSession {

    /** 会话 ID，作为 Mcp-Session-Id 头返回给客户端。 */
    private final String sessionId;

    /** 创建时间，用于超时清理（学习阶段不实现清理，留作扩展点）。 */
    private final Instant createdAt;

    /** 握手时协商的协议版本。 */
    private final String protocolVersion;

    /** 客户端名称（initialize 时带过来，调试用）。 */
    private final String clientName;

    public McpSession(String protocolVersion, String clientName) {
        this.sessionId = UUID.randomUUID().toString();
        this.createdAt = Instant.now();
        this.protocolVersion = protocolVersion;
        this.clientName = clientName;
    }

    public String getSessionId() {
        return sessionId;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public String getProtocolVersion() {
        return protocolVersion;
    }

    public String getClientName() {
        return clientName;
    }
}
