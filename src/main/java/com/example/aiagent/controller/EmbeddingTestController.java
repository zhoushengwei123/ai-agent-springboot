package com.example.aiagent.controller;

import com.example.aiagent.service.EmbeddingService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Arrays;
import java.util.Map;

/**
 * Embedding 测试接口。
 *
 * 仅供学习阶段验证 EmbeddingService 是否能正常工作。
 * 验证完成后，这个接口可以保留作为调试工具，也可以删掉。
 *
 * 测试方法（Apifox）：
 *   POST http://127.0.0.1:8081/api/embedding/test
 *   Body: { "text": "今天天气很好" }
 *   预期：返回向量维度和前 5 个值
 */
@RestController
@RequestMapping("/api/embedding")
@RequiredArgsConstructor
public class EmbeddingTestController {

    private final EmbeddingService embeddingService;

    /**
     * 测试 Embedding 接口。
     *
     * 传入一段文字，返回向量的维度和前 5 个值。
     * 不返回完整向量，因为 5120 个浮点数太多了。
     *
     * @param request 包含 text 字段的请求体
     * @return 向量维度和前 5 个值
     */
    @PostMapping("/test")
    public Map<String, Object> testEmbedding(@RequestBody Map<String, String> request) {
        String text = request.getOrDefault("text", "hello");

        float[] vector = embeddingService.embed(text);

        // 只取前 5 个值展示，完整向量太长了
        float[] first5 = Arrays.copyOf(vector, Math.min(5, vector.length));

        return Map.of(
                "dimension", vector.length,
                "first5", first5,
                "message", "Embedding 成功"
        );
    }
}
