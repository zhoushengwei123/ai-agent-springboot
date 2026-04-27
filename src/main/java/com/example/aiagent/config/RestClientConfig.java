package com.example.aiagent.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.client.RestClient;

/**
 * HTTP 客户端配置。
 *
 * RestClient 是 Spring Framework 6 引入的同步 HTTP 客户端。
 * 你可以把它理解成新版 RestTemplate。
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
     */
    @Bean
    public RestClient.Builder restClientBuilder() {
        return RestClient.builder();
    }
}
