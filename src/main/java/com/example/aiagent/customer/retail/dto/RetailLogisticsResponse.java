package com.example.aiagent.customer.retail.dto;

import com.fasterxml.jackson.annotation.JsonFormat;

import java.time.LocalDateTime;

/**
 * 电商物流响应。
 *
 * <p>用于订单详情和物流查询接口展示承运商、物流状态、最新节点、预计送达和延迟分钟数。</p>
 */
public record RetailLogisticsResponse(
        Long id,
        String logisticsNo,
        String carrierCode,
        String carrierName,
        String logisticsStatus,
        String latestNode,
        @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss", timezone = "Asia/Shanghai")
        LocalDateTime latestEventAt,
        @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss", timezone = "Asia/Shanghai")
        LocalDateTime estimatedArrivalAt,
        Integer delayMinutes
) {
}
