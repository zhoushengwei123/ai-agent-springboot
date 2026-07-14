package com.example.aiagent.tool;

import com.example.aiagent.config.InternalApiProperties;
import com.example.aiagent.dto.InternalOrderResponse;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.client.RestClient;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * 查询订单状态工具。
 *
 * 这是“内部 REST API 调用型工具”。
 *
 * 和 queryUserById 的区别：
 * - queryUserById：工具直接通过 Mapper 查询本项目数据库。
 * - queryOrderStatus：工具通过 HTTP 调用模拟内部订单系统接口。
 *
 * 真实企业项目里，Agent 经常需要调用已有业务系统，而不是直接访问它们的数据库。
 */
@Component
@RequiredArgsConstructor
public class QueryOrderStatusTool implements AiTool {

    /**
     * 订单号白名单规则。
     *
     * 这里不允许斜杠、问号、空格等字符，避免模型生成的参数被拼进 URL 后造成路径污染。
     */
    private static final Pattern ORDER_NO_PATTERN = Pattern.compile("^[A-Za-z0-9_-]{3,40}$");

    private final RestClient.Builder restClientBuilder;
    private final InternalApiProperties internalApiProperties;
    private final ObjectMapper objectMapper;

    @Override
    public String name() {
        return "queryOrderStatus";
    }

    @Override
    public String description() {
        return "根据订单号查询订单状态。当用户明确提供订单号并询问订单进度、发货状态、签收状态时使用。";
    }

    @Override
    public Map<String, Object> parametersSchema() {
        return Map.of(
                "type", "object",
                "properties", Map.of(
                        "orderNo", Map.of(
                                "type", "string",
                                "description", "订单号，例如 SO202604300001。只允许字母、数字、下划线和中划线。"
                        )
                ),
                "required", List.of("orderNo"),
                "additionalProperties", false
        );
    }

    @Override
    public String execute(JsonNode arguments) {
        // 第 1 步：读取并校验模型生成的 orderNo。
        //
        // 注意：即使 tools schema 要求 orderNo 是 string，
        // 后端仍然必须重新校验，因为模型输出不能默认可信。
        String orderNo = readOrderNo(arguments);

        // 第 2 步：构造内部 API 客户端。
        //
        // baseUrl 来自 application.yml 的 internal-api.base-url。
        // 学习阶段它指向当前应用自己，真实项目里可以改成订单服务地址。
        RestClient restClient = restClientBuilder
                .baseUrl(internalApiProperties.baseUrl())
                .defaultHeader("Content-Type", MediaType.APPLICATION_JSON_VALUE)
                .build();

        // 第 3 步：调用模拟内部订单系统。
        //
        // uriBuilder.pathSegment(orderNo) 会把 orderNo 当作路径段处理，
        // 比字符串拼接 URL 更稳，能减少路径转义问题。
        InternalOrderResponse orderResponse = restClient.get()
                .uri(uriBuilder -> uriBuilder
                        .path("/internal/orders/{orderNo}")
                        .build(orderNo))
                .retrieve()
                .body(InternalOrderResponse.class);

        if (orderResponse == null) {
            throw new IllegalStateException("订单系统响应为空");
        }

        // 第 4 步：把内部 API 响应转换成工具结果。
        //
        // 这里仍然不把内部接口响应原样交给模型。
        // 工具结果应该是经过筛选、脱敏、稳定命名的结构。
        return writeJson(toToolResult(orderResponse));
    }

    private String readOrderNo(JsonNode arguments) {
        JsonNode orderNoNode = arguments.path("orderNo");
        if (!orderNoNode.isTextual() || !StringUtils.hasText(orderNoNode.asText())) {
            throw new IllegalArgumentException("queryOrderStatus 工具缺少必填参数 orderNo");
        }

        String orderNo = orderNoNode.asText().trim();
        if (!ORDER_NO_PATTERN.matcher(orderNo).matches()) {
            throw new IllegalArgumentException("queryOrderStatus 工具参数 orderNo 格式不合法");
        }

        return orderNo;
    }

    private Map<String, Object> toToolResult(InternalOrderResponse orderResponse) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("found", orderResponse.found());
        result.put("orderNo", orderResponse.orderNo());

        if (!orderResponse.found()) {
            result.put("message", "未查询到该订单");
            return result;
        }

        result.put("customerId", orderResponse.customerId());
        result.put("status", orderResponse.status());
        result.put("statusText", orderResponse.statusText());
        result.put("receiverMaskedName", orderResponse.receiverMaskedName());
        result.put("receiverMaskedPhone", orderResponse.receiverMaskedPhone());
        result.put("paidAt", orderResponse.paidAt());
        result.put("shippedAt", orderResponse.shippedAt());
        result.put("deliveredAt", orderResponse.deliveredAt());
        return result;
    }

    private String writeJson(Map<String, Object> result) {
        try {
            return objectMapper.writeValueAsString(result);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("订单状态工具结果序列化失败", exception);
        }
    }
}
