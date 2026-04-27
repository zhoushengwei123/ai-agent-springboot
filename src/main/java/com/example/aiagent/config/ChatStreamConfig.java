package com.example.aiagent.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

import java.util.concurrent.Executor;

/**
 * 流式聊天线程池配置。
 *
 * 为什么要单独配置线程池：
 * 流式接口不是短请求。一个用户请求可能持续几十秒。
 * 如果直接占用 Tomcat 请求线程做模型流读取，用户多了以后容易把请求线程占满。
 *
 * 这里用 ThreadPoolTaskExecutor 给流式任务单独分配线程。
 */
@Configuration
public class ChatStreamConfig {

    /**
     * 创建一个名为 chatStreamExecutor 的 Bean。
     *
     * @Bean 的作用：
     * 把方法返回值交给 Spring 容器管理。
     * 其他类需要 Executor 时，Spring 就可以自动注入这个对象。
     */
    @Bean
    public Executor chatStreamExecutor() {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();

        // 线程名前缀。以后看日志时，能快速判断线程来自流式聊天。
        executor.setThreadNamePrefix("chat-stream-");

        // 核心线程数。即使没有任务，也会保留的基础线程数量。
        executor.setCorePoolSize(4);

        // 最大线程数。并发流式请求增多时，线程池最多扩展到 16 个线程。
        executor.setMaxPoolSize(16);

        // 等待队列容量。线程都忙时，新任务先进入队列排队。
        executor.setQueueCapacity(100);

        // 初始化线程池。配置完成后必须调用。
        executor.initialize();
        return executor;
    }
}
