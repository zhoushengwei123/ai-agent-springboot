package com.example.aiagent.config;

import com.example.aiagent.token.TokenBudgetAdvisor;
import org.springframework.ai.chat.client.ChatClientBuilderCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 把 TokenBudgetAdvisor 注册到 Spring AI 自动装配的每一个 ChatClient.Builder。
 *
 * <p>项目中有多个业务服务分别注入 {@code ChatClient.Builder}。如果逐个手写
 * {@code .defaultAdvisors(tokenBudgetAdvisor)}，很容易遗漏新增链路；使用官方
 * {@link ChatClientBuilderCustomizer} 才能让普通 Chat、RAG、Workflow、Copilot 等 Spring AI
 * 调用共享同一输入预算门禁。</p>
 */
@Configuration
public class TokenBudgetChatClientConfiguration {

    @Bean
    public ChatClientBuilderCustomizer tokenBudgetChatClientBuilderCustomizer(TokenBudgetAdvisor tokenBudgetAdvisor) {
        return builder -> builder.defaultAdvisors(tokenBudgetAdvisor);
    }
}
