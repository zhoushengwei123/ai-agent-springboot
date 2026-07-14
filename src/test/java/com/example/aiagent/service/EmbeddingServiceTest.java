package com.example.aiagent.service;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@link EmbeddingService} 维度归一化协议测试。
 *
 * <p>这组测试只守一个关键约定：数据库列固定是 {@code halfvec(4000)} 时，
 * 不管上游 Embedding 模型返回 5120 维还是 2048 维，最终写入库和查询检索使用的向量维度都必须固定一致。</p>
 */
class EmbeddingServiceTest {

    @Test
    void fitToTargetDimensionShouldTruncateWhenRawVectorIsLongerThanTarget() {
        float[] normalized = EmbeddingService.fitToTargetDimension(
                new float[]{1f, 2f, 3f, 4f, 5f},
                3
        );

        assertThat(normalized).containsExactly(1f, 2f, 3f);
    }

    @Test
    void fitToTargetDimensionShouldPadZerosWhenRawVectorIsShorterThanTarget() {
        float[] normalized = EmbeddingService.fitToTargetDimension(
                new float[]{1f, 2f},
                5
        );

        assertThat(normalized).containsExactly(1f, 2f, 0f, 0f, 0f);
    }
}
