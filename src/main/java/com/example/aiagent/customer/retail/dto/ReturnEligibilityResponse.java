package com.example.aiagent.customer.retail.dto;

import java.math.BigDecimal;
import java.util.List;

/**
 * 退货/退款资格判断响应。
 *
 * <p>用于在创建售后单前告诉调用方当前订单是否允许申请。
 * 即使不允许，也必须返回阻断原因，方便客服向用户解释。</p>
 */
public record ReturnEligibilityResponse(
        boolean eligible,
        String decision,
        List<String> reasons,
        BigDecimal maxRefundAmount,
        Integer totalRefundableQty
) {
}
