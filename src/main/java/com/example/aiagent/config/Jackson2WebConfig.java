package com.example.aiagent.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.http.converter.autoconfigure.HttpMessageConverters;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.converter.json.Jackson2ObjectMapperBuilder;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

import java.util.List;

/**
 * Jackson 2 HTTP 消息转换器强制配置（第 0.5 阶段：Boot 4 过渡期）。
 *
 * 职责：
 *   强制让 Spring MVC 的 HTTP 序列化/反序列化层（@RequestBody / @ResponseBody /
 *   ResponseEntity）使用 <b>Jackson 2</b>（com.fasterxml.jackson.*），而不是 Boot 4
 *   默认的 Jackson 3（tools.jackson.*）。
 *
 * 为什么需要它（本阶段的关键 bug 修复）：
 *   - Boot 4 默认切到 Jackson 3，Spring AI 2.0 也基于 Jackson 3 构建。
 *   - 项目历史代码（33 个文件、72 处 import）全部用 Jackson 2 的类
 *     （com.fasterxml.jackson.databind.JsonNode / ObjectMapper / ObjectNode）。
 *   - 一旦 Controller 的返回类型或参数是 com.fasterxml 的 JsonNode（如 McpController
 *     的 ResponseEntity<JsonNode>、@RequestBody JsonNode），Jackson 3 的转换器
 *     会尝试序列化/反序列化 Jackson 2 的类，报：
 *       InvalidDefinitionException: Cannot construct instance of
 *       `com.fasterxml.jackson.databind.JsonNode` (no Creators...)
 *   - 这个类把 Jackson 2 的转换器插到消息转换器链最前面，抢在 Jackson 3 之前生效，
 *     让 @RequestBody JsonNode / ResponseEntity<JsonNode> 走 Jackson 2。
 *
 * 作用边界：
 *   只管 HTTP 层。service 层内部 `new ObjectMapper()` 直接处理 JSON 不受影响
 *   （那是纯 Jackson 2 API，跟 MVC 无关）。
 *
 * 过渡说明：
 *   这是 Boot 4 + Spring AI 2.0 引入期的临时方案（对标官方 spring-boot-jackson2 模块
 *   的设计意图）。后续把项目代码全量迁移到 Jackson 3 后，这个类可以删除。
 *
 * 协作：
 *   - spring-boot-jackson2 依赖（pom.xml）提供 com.fasterxml.jackson 的类
 *   - spring.ai.* 内部仍用 Jackson 3（互不干扰，因为 Spring AI 不经过 MVC 转换器）
 */
@Configuration
@ConditionalOnClass({ObjectMapper.class, Jackson2ObjectMapperBuilder.class})
public class Jackson2WebConfig implements WebMvcConfigurer {

    /**
     * 暴露一个 Jackson 2 的 ObjectMapper Bean。
     *
     * Boot 4 默认不再自动注册 com.fasterxml 的 ObjectMapper（它注册的是 Jackson 3 的
     * JsonMapper）。但项目里很多 service 通过构造注入 `ObjectMapper`（Jackson 2 的），
     * 如果不显式提供这个 Bean，注入点会拿不到类型匹配的实例。
     *
     * 用 Jackson2ObjectMapperBuilder.json() 构建一个标准的 Jackson 2 ObjectMapper
     * （含 JavaTimeModule 等常用默认模块）。
     */
    @Bean
    public ObjectMapper objectMapper() {
        // 第 1 步：用 Jackson ObjectMapperBuilder 构建而非直接 new ObjectMapper()，
        // 这样能自动注册 JavaTimeModule（LocalDateTime 等 JSR-310 类型）和
        // ParameterNamesModule，避免项目里的日期/record 类型反序列化失败。
        return Jackson2ObjectMapperBuilder.json().build();
    }

    /**
     * 把 Jackson 2 的 HTTP 消息转换器插入到转换器链最前面（MVC 层）。
     *
     * 第 1 步：构造一个 Jackson 2 的 MappingJackson2HttpMessageConverter，绑定上面的 ObjectMapper。
     * 第 2 步：插入到 converters 的第 0 位，让它优先于 Jackson 3 的转换器匹配。
     *
     * 为什么用 add(0, ...) 而不是覆盖整个列表：
     *   - Boot 4 默认链里有 Jackson 3 转换器 + 其它（String、Resource 等）转换器。
     *   - 全量覆盖会丢掉非 JSON 的转换能力。只把 Jackson 2 提到最前，让它优先消费
     *     application/json，其余转换器保留兜底。
     *
     * 注意：这个方法只影响 Spring MVC 的 @RequestBody/@ResponseBody。
     *       RestClient（手写版 ChatService 用）走的是下面的 httpMessageConverters() Bean。
     *
     * @param converters Spring MVC 维护的转换器列表（由框架注入）
     */
    @Override
    public void configureMessageConverters(List<org.springframework.http.converter.HttpMessageConverter<?>> converters) {
        // 第 1 步：构建 Jackson 2 转换器，复用上面的 ObjectMapper Bean（保持单例一致）。
        MappingJackson2HttpMessageConverter jackson2Converter =
                new MappingJackson2HttpMessageConverter(objectMapper());

        // 第 2 步：插到链首。Spring MVC 按"谁能读/写"的顺序匹配，链首优先。
        // 这样 @RequestBody JsonNode / ResponseEntity<JsonNode> 会命中 Jackson 2 转换器，
        // 不会再用 Jackson 3 去解析 com.fasterxml.jackson 的类。
        converters.add(0, jackson2Converter);
    }

    /**
     * 注册全局 HttpMessageConverters Bean，让 RestClient 也用 Jackson 2（第 1 阶段新增）。
     *
     * 为什么需要这个 Bean（关键背景）：
     *   - 上面的 configureMessageConverters 只影响 Spring MVC（Controller 的 @RequestBody/@ResponseBody）
     *   - 但手写版 ChatService 用 RestClient 读模型响应：restClient...retrieve().body(JsonNode.class)
     *   - RestClient 构造时从 Spring 容器拿 HttpMessageConverters Bean（如果存在），
     *     否则用 Boot 默认的（含 Jackson 3 转换器）
     *   - 如果不注入这个 Bean，RestClient 会用 Jackson 3 去反序列化 com.fasterxml 的 JsonNode → 报错：
     *     InvalidDefinitionException: Cannot construct instance of JsonNode（手写版 /api/chat 的回归）
     *
     * 修复方式：
     *   注入 HttpMessageConverters Bean，把 Jackson 2 转换器放最前面。
     *   Boot 的 RestClientAutoConfiguration 会优先用它。
     *   这样 RestClient 和 MVC 都统一走 Jackson 2，彻底解决双轨下的序列化冲突。
     *
     * @return 把 Jackson 2 转换器置顶的全局转换器配置
     */
    @Bean
    public HttpMessageConverters httpMessageConverters() {
        // 第 1 步：构建 Jackson 2 转换器（和 MVC 层用的是同一个 ObjectMapper 单例）。
        MappingJackson2HttpMessageConverter jackson2Converter =
                new MappingJackson2HttpMessageConverter(objectMapper());

        // 第 2 步：用 additional() 把 Jackson 2 转换器加到链首。
        // HttpMessageConverters 的设计：existing（Boot 默认的）+ additional（我们补的），
        // additional 会被放到链首，优先匹配 application/json。
        return new HttpMessageConverters(jackson2Converter);
    }
}
