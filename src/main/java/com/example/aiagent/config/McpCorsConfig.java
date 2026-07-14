package com.example.aiagent.config;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;
import org.springframework.lang.NonNull;
import org.springframework.web.servlet.config.annotation.CorsRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * MCP CORS 配置（第七阶段步骤 2 联调用）。
 *
 * 职责：
 *   只对 MCP 端点（默认 /mcp）放开 CORS，让浏览器版的 MCP Inspector 能跨域连上。
 *   其他接口（/api/chat 等）不受影响。
 *
 * 背景（MCP 规范安全要求）：
 *   MCP 2025-06-18 规范明确要求 Streamable HTTP Server 校验 Origin 头，
 *   防 DNS rebinding 攻击（一种浏览器安全漏洞）。
 *   所以严格说"放开 CORS"是学习阶段的妥协，生产环境必须用白名单。
 *
 * 两阶段策略：
 *   学习阶段（mcp.cors-enabled=true，默认）：
 *     放开 CORS，允许任何 Origin 访问 /mcp，方便 Inspector 联调。
 *   生产阶段（mcp.cors-enabled=false）：
 *     只允许 allowedOrigins 里的域名访问，符合规范安全要求。
 *
 * 配合 application.yml 的 mcp 配置块：
 *   mcp:
 *     cors-enabled: true          # 学习阶段
 *     allowed-origins:            # 生产环境白名单
 *       - https://your-app.com
 */
@Slf4j
@Configuration
@RequiredArgsConstructor
public class McpCorsConfig implements WebMvcConfigurer {

    private final McpProperties mcpProperties;

    /** MCP 端点路径，从 mcp.endpoint 读，默认 /mcp。 */
    @Value("${mcp.endpoint:/mcp}")
    private String mcpEndpoint;

    @Override
    public void addCorsMappings(@NonNull CorsRegistry registry) {
        if (!mcpProperties.isCorsEnabled()) {
            // 生产模式：用白名单，符合规范要求。
            if (mcpProperties.getAllowedOrigins().isEmpty()) {
                log.warn("MCP CORS 未启用且未配置 allowed-origins，浏览器客户端将无法连接 /mcp");
                return;
            }
            // 把 List 转成数组传给 allowedOrigins。
            String[] origins = mcpProperties.getAllowedOrigins().toArray(new String[0]);
            registry.addMapping(mcpEndpoint)
                    .allowedOrigins(origins)
                    .allowedMethods("GET", "POST", "DELETE", "OPTIONS")
                    .allowedHeaders("*")
                    .exposedHeaders("Mcp-Session-Id")  // ★ 必须暴露这个头，否则浏览器读不到会话 ID
                    .allowCredentials(false);
            log.info("MCP CORS 白名单模式，允许的 Origin：{}", mcpProperties.getAllowedOrigins());
            return;
        }

        // 学习模式：放开 CORS，允许 Inspector 连接。
        // 注意：allowedOriginPatterns("*") 而不是 allowedOrigins("*")，
        // 因为后者和 allowCredentials=true 冲突。这里用 patterns + 关闭 credentials 更稳。
        registry.addMapping(mcpEndpoint)
                .allowedOriginPatterns("*")
                .allowedMethods("GET", "POST", "DELETE", "OPTIONS")
                .allowedHeaders("*")
                .exposedHeaders("Mcp-Session-Id")  // ★ 关键：让 Inspector 能读会话 ID
                .allowCredentials(false);
        log.info("MCP CORS 已放开（学习模式），端点 {} 允许跨域访问", mcpEndpoint);
    }
}
