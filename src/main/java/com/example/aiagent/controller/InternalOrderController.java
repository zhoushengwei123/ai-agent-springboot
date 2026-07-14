package com.example.aiagent.controller;

import com.example.aiagent.dto.InternalOrderResponse;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDateTime;
import java.util.Map;

/**
 * 模拟内部订单系统接口。
 *
 * 注意：这个 Controller 不是给最终用户直接调用的公开接口。
 * 它模拟企业内部已有系统，例如订单中心：
 * - Agent 工具通过 HTTP 调用它。
 * - 它返回结构化订单状态。
 *
 * 学习阶段把它写在同一个 Spring Boot 项目里，是为了降低联调成本。
 * 真实项目里它通常会是另一个服务，例如 order-service。
 */
@RestController
@RequestMapping("/internal/orders")
public class InternalOrderController {

    private static final Map<String, InternalOrderResponse> ORDER_DATA = Map.of(
            "O1001",
            new InternalOrderResponse(
                    true,
                    "O1001",
                    1L,
                    "DELIVERED",
                    "已签收，仍在 7 天无理由退款窗口内",
                    "张*",
                    "138****5678",
                    LocalDateTime.of(2026, 6, 20, 10, 15),
                    LocalDateTime.of(2026, 6, 21, 8, 40),
                    LocalDateTime.of(2026, 6, 25, 16, 30)
            ),
            "O1002",
            new InternalOrderResponse(
                    true,
                    "O1002",
                    2L,
                    "DELIVERED",
                    "已签收，超过 7 天无理由退款窗口",
                    "李*",
                    "139****4321",
                    LocalDateTime.of(2026, 6, 5, 11, 0),
                    LocalDateTime.of(2026, 6, 6, 9, 30),
                    LocalDateTime.of(2026, 6, 10, 18, 5)
            ),
            "SO202604300001",
            new InternalOrderResponse(
                    true,
                    "SO202604300001",
                    1L,
                    "PAID",
                    "已支付，等待发货",
                    "张*",
                    "138****5678",
                    LocalDateTime.of(2026, 4, 30, 9, 30),
                    null,
                    null
            ),
            "SO202604300002",
            new InternalOrderResponse(
                    true,
                    "SO202604300002",
                    2L,
                    "SHIPPED",
                    "已发货，运输中",
                    "李*",
                    "139****4321",
                    LocalDateTime.of(2026, 4, 29, 15, 20),
                    LocalDateTime.of(2026, 4, 30, 10, 5),
                    null
            ),
            "SO202604300003",
            new InternalOrderResponse(
                    true,
                    "SO202604300003",
                    3L,
                    "DELIVERED",
                    "已签收",
                    "王*",
                    "137****1111",
                    LocalDateTime.of(2026, 4, 28, 11, 10),
                    LocalDateTime.of(2026, 4, 28, 18, 40),
                    LocalDateTime.of(2026, 4, 30, 14, 15)
            )
    );

    /**
     * 按订单号查询订单状态。
     *
     * 为什么查不到订单也返回 200：
     * - “订单不存在”是正常业务结果。
     * - 工具拿到 found=false 后，可以让模型回答“未查询到该订单”。
     * - 如果直接返回 404，RestClient 默认会抛异常，反而不利于学习业务结果处理。
     */
    @GetMapping(value = "/{orderNo}", produces = MediaType.APPLICATION_JSON_VALUE + ";charset=UTF-8")
    public InternalOrderResponse getOrderByOrderNo(@PathVariable String orderNo) {
        InternalOrderResponse existingOrder = ORDER_DATA.get(orderNo);
        if (existingOrder != null) {
            return existingOrder;
        }

        return new InternalOrderResponse(
                false,
                orderNo,
                null,
                null,
                "未查询到该订单",
                null,
                null,
                null,
                null,
                null
        );
    }
}
