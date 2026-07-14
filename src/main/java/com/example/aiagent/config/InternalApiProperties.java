package com.example.aiagent.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 内部业务 API 配置。
 *
 * 真实企业项目里，订单、库存、CRM、ERP 往往是独立系统。
 * Agent 后端通常不会直接查这些系统的数据库，而是通过内部 REST API 调用它们。
 */
@ConfigurationProperties(prefix = "internal-api")
public record InternalApiProperties(
        /**
         * 内部业务 API 根地址。
         *
         * 学习阶段先指向当前 Spring Boot 应用自己暴露的模拟内部接口。
         * 后续换成真实内部系统时，只需要改配置，不需要改工具代码。
         */
        String baseUrl
) {
}
