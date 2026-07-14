package com.example.aiagent.tool;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SendNotificationToolTest {

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final SendNotificationTool tool = new SendNotificationTool(objectMapper);

    @Test
    void shouldSimulateSendingNotification() throws Exception {
        JsonNode arguments = objectMapper.readTree("""
                {
                  "recipient": "user:1",
                  "channel": "IN_APP",
                  "templateCode": "ORDER_SHIPPED",
                  "message": "订单 SO202604300002 已发货，当前状态为运输中。"
                }
                """);

        String resultText = tool.execute(arguments);
        JsonNode result = objectMapper.readTree(resultText);

        assertThat(result.path("sent").asBoolean()).isTrue();
        assertThat(result.path("simulation").asBoolean()).isTrue();
        assertThat(result.path("notificationId").asText()).startsWith("mock_notify_");
        assertThat(result.path("recipient").asText()).isEqualTo("user:1");
        assertThat(result.path("channel").asText()).isEqualTo("IN_APP");
        assertThat(result.path("templateCode").asText()).isEqualTo("ORDER_SHIPPED");
    }

    @Test
    void shouldRejectUnsupportedChannel() throws Exception {
        JsonNode arguments = objectMapper.readTree("""
                {
                  "recipient": "user:1",
                  "channel": "WECHAT",
                  "templateCode": "ORDER_SHIPPED",
                  "message": "订单已发货。"
                }
                """);

        assertThatThrownBy(() -> tool.execute(arguments))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("channel 只能是");
    }

    @Test
    void shouldRejectMissingMessage() throws Exception {
        JsonNode arguments = objectMapper.readTree("""
                {
                  "recipient": "user:1",
                  "channel": "SMS",
                  "templateCode": "GENERAL_NOTICE"
                }
                """);

        assertThatThrownBy(() -> tool.execute(arguments))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("缺少必填参数 message");
    }
}
