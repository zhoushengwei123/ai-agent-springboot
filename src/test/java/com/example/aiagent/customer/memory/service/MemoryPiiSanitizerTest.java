package com.example.aiagent.customer.memory.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MemoryPiiSanitizerTest {

    private final MemoryPiiSanitizer sanitizer = new MemoryPiiSanitizer();
    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void sanitizeShouldMaskHighPiiAndSetExpiry() throws Exception {
        LocalDateTime now = LocalDateTime.of(2026, 7, 4, 10, 30);
        Map<String, Object> contentJson = new LinkedHashMap<>();
        contentJson.put("phone", "13812345678");
        contentJson.put("idCard", "11010119900307451X");
        contentJson.put("bankCardNo", "6222 0202 0000 1234 567");
        contentJson.put("shippingAddress", "北京市朝阳区望京街道100号1单元101室");
        contentJson.put("summary", "客户联系电话 13812345678，要求改到地址：北京市朝阳区望京街道100号1单元101室。");

        MemoryPiiSanitizer.SanitizedMemory result = sanitizer.sanitize(
                "客户手机号 13812345678，地址：北京市朝阳区望京街道100号1单元101室。",
                contentJson,
                now);

        assertEquals(MemoryPiiSanitizer.PII_HIGH, result.piiLevel());
        assertEquals(now.plusDays(30), result.expiresAt());
        assertTrue(result.content().contains("138****5678"));
        assertTrue(result.content().contains("[地址已脱敏]"));
        assertFalse(result.content().contains("13812345678"));
        assertFalse(result.content().contains("望京街道100号"));

        String json = objectMapper.writeValueAsString(result.contentJson());
        assertTrue(json.contains("sha256"));
        assertTrue(json.contains("masked"));
        assertTrue(json.contains("_pii"));
        assertFalse(json.contains("13812345678"));
        assertFalse(json.contains("11010119900307451X"));
        assertFalse(json.contains("6222 0202 0000 1234 567"));
        assertFalse(json.contains("望京街道100号"));
        assertFalse(result.findings().isEmpty());
    }

    @Test
    void sanitizeShouldKeepBusinessIdsAsLowPii() throws Exception {
        LocalDateTime now = LocalDateTime.of(2026, 7, 4, 10, 30);
        Map<String, Object> contentJson = new LinkedHashMap<>();
        contentJson.put("orderNo", "RO-000001");
        contentJson.put("ticketNo", "TK-20260704-001");
        contentJson.put("summary", "客户查询订单 RO-000001 的退款进度。");

        MemoryPiiSanitizer.SanitizedMemory result = sanitizer.sanitize(
                "客户查询了订单 RO-000001。",
                contentJson,
                now);

        assertEquals(MemoryPiiSanitizer.PII_LOW, result.piiLevel());
        assertNull(result.expiresAt());
        assertEquals("客户查询了订单 RO-000001。", result.content());
        assertTrue(result.findings().isEmpty());

        String json = objectMapper.writeValueAsString(result.contentJson());
        assertTrue(json.contains("RO-000001"));
        assertTrue(json.contains("TK-20260704-001"));
        assertFalse(json.contains("_pii"));
    }
}
