package com.example.aiagent.mcp;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

/**
 * MCP 客户端启动钩子（第七阶段步骤 4 新增）。
 *
 * 职责：
 *   应用启动完成后，自动调用 McpToolManager.connectAll() 连接所有远程 Server。
 *
 * 为什么用 ApplicationRunner 而不是 @PostConstruct：
 *   @PostConstruct 在 Bean 初始化时就跑，此时所有依赖（RestClient 等）可能还没就绪。
 *   ApplicationRunner 在整个 Spring 容器完全启动后才跑，更安全。
 *
 * 容错：
 *   连接失败由 McpToolManager 内部 try-catch 处理，不影响应用启动。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class McpClientBootstrap implements ApplicationRunner {

    private final McpToolManager mcpToolManager;

    @Override
    public void run(ApplicationArguments args) {
        mcpToolManager.connectAll();
    }
}
