package com.example.aiagent.customer.dto;

/**
 * 客服产品化接口时间格式常量。
 *
 * <p>这个类只负责集中定义 JSON 时间格式，不承载业务逻辑。
 * 为什么需要它：当前项目处于 Spring Boot 4 + Jackson 2 兼容模式，{@code LocalDateTime}
 * 如果不显式指定格式，在部分配置下会序列化成数组，不利于 Apifox 调试和前后端联调。
 * 把格式常量集中放在这里，可以保证阶段 1 所有 DTO 输出一致。</p>
 */
public final class CustomerDateTimeFormat {

    public static final String DATE_TIME = "yyyy-MM-dd HH:mm:ss";
    public static final String TIME_ZONE = "Asia/Shanghai";

    private CustomerDateTimeFormat() {
    }
}
