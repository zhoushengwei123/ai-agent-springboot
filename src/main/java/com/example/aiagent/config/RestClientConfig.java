package com.example.aiagent.config;

import org.springframework.boot.http.converter.autoconfigure.HttpMessageConverters;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.client.RestClient;

/**
 * HTTP 客户端配置。
 *
 * RestClient 是 Spring Framework 6 引入的同步 HTTP 客户端。
 * 你可以把它理解成新版 RestTemplate。
 *
 * 第 1 阶段修改（Boot 4 + Spring AI 2.0 适配）：
 *   原版直接 `return RestClient.builder()`，是一个裸 Builder。
 *   但在 Boot 4 + Spring AI 2.0 环境下，裸 Builder 不会拾取 Jackson2WebConfig 注入的
 *   Jackson 2 转换器，导致手写版 ChatService 用 RestClient 读 JsonNode 时撞上 Jackson 3
 *   （报 InvalidDefinitionException）。修复：显式把 messageConverters 传给 Builder。
 */
@Configuration
public class RestClientConfig {

    /**
     * @Bean 表示把 RestClient.Builder 放入 Spring 容器。
     *
     * 这样 ChatService 里只需要声明：
     * private final RestClient.Builder restClientBuilder;
     *
     * Spring 就会自动注入这个 Builder。
     *
     * @param httpMessageConverters Jackson2WebConfig 注入的全局转换器（Jackson 2 置顶）
     */
    @Bean
    public RestClient.Builder restClientBuilder(HttpMessageConverters httpMessageConverters) {
        // 关键改动：用 httpMessageConverters.getConverters() 显式指定转换器链，
        // 这样 RestClient 内部反序列化（如 retrieve().body(JsonNode.class)）会走 Jackson 2，
        // 而不是 Boot 默认的 Jackson 3。
        return RestClient.builder()
                .messageConverters(httpMessageConverters.getConverters());
    }
}
