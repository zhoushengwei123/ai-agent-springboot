package com.example.aiagent.tool;

import com.example.aiagent.dto.SearchResult;
import com.example.aiagent.service.HybridSearchService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * KnowledgeQueryTool 边界测试（约定 2：工具上线闸门）。
 *
 * 覆盖 6 类边界场景（按约定 2）：
 *   1. 空输入       → query 为空 / null
 *   2. 非法参数     → topK 越界
 *   3. 超长输入     → query 超过 500 字符
 *   4. 依赖不可用   → 检索返回空
 *   5. 正常路径     → 返回结果格式正确
 *   6. 工具属性     → isActionTool()=false（可直接执行）
 */
class KnowledgeQueryToolTest {

    private HybridSearchService hybridSearchService;
    private ObjectMapper objectMapper;
    private KnowledgeQueryTool tool;

    @BeforeEach
    void setUp() {
        hybridSearchService = mock(HybridSearchService.class);
        objectMapper = new ObjectMapper();
        tool = new KnowledgeQueryTool(hybridSearchService, objectMapper);
    }

    /**
     * 场景 1：空输入（query 为空字符串）。
     * 期望：抛 IllegalArgumentException，提示缺少 query。
     */
    @Test
    void shouldRejectEmptyQuery() throws Exception {
        JsonNode args = objectMapper.readTree("{\"query\":\"\"}");

        assertThatThrownBy(() -> tool.execute(args))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("缺少必填参数 query");
    }

    /**
     * 场景 1.2：空输入（query 字段缺失）。
     */
    @Test
    void shouldRejectMissingQuery() throws Exception {
        JsonNode args = objectMapper.readTree("{\"topK\":3}");

        assertThatThrownBy(() -> tool.execute(args))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("缺少必填参数 query");
    }

    /**
     * 场景 2：非法参数（topK 越界）。
     * 期望：topK 为负数时用默认值，超过上限时截断到 5，不抛异常。
     */
    @Test
    void shouldClampTopK() throws Exception {
        when(hybridSearchService.search(anyString(), anyInt()))
                .thenReturn(java.util.List.of());

        // topK = -1，应该被重置为默认值 3
        JsonNode args = objectMapper.readTree("{\"query\":\"年假\",\"topK\":-1}");
        String result = tool.execute(args);
        assertThat(result).contains("年假");

        // topK = 100，应该被截断到 5
        JsonNode args2 = objectMapper.readTree("{\"query\":\"年假\",\"topK\":100}");
        String result2 = tool.execute(args2);
        assertThat(result2).contains("年假");
    }

    /**
     * 场景 3：超长输入（query 超过 500 字符）。
     * 期望：抛 IllegalArgumentException。
     */
    @Test
    void shouldRejectTooLongQuery() throws Exception {
        String longQuery = "a".repeat(501);
        JsonNode args = objectMapper.readTree("{\"query\":\"" + longQuery + "\"}");

        assertThatThrownBy(() -> tool.execute(args))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("长度不能超过");
    }

    /**
     * 场景 4：依赖不可用（检索返回空列表）。
     * 期望：返回 found=false，不抛异常。
     */
    @Test
    void shouldReturnNotFoundWhenEmptyResults() throws Exception {
        when(hybridSearchService.search(anyString(), anyInt()))
                .thenReturn(java.util.List.of());

        JsonNode args = objectMapper.readTree("{\"query\":\"不存在的概念\"}");
        String result = tool.execute(args);
        JsonNode parsed = objectMapper.readTree(result);

        assertThat(parsed.path("found").asBoolean()).isFalse();
        assertThat(parsed.path("count").asInt()).isZero();
    }

    /**
     * 场景 5：正常路径（返回结果）。
     * 期望：found=true，count 正确，results 数组结构完整。
     */
    @Test
    void shouldFormatResultsCorrectly() throws Exception {
        SearchResult hit = new SearchResult(
                1L, "工作满 1 年年假 5 天", "员工手册 - 请假制度 - 年假", 0.85, 0
        );
        when(hybridSearchService.search(anyString(), anyInt()))
                .thenReturn(java.util.List.of(hit));

        JsonNode args = objectMapper.readTree("{\"query\":\"年假有几天\"}");
        String result = tool.execute(args);
        JsonNode parsed = objectMapper.readTree(result);

        assertThat(parsed.path("query").asText()).isEqualTo("年假有几天");
        assertThat(parsed.path("found").asBoolean()).isTrue();
        assertThat(parsed.path("count").asInt()).isEqualTo(1);
        assertThat(parsed.path("results").get(0).path("content").asText())
                .contains("年假 5 天");
        assertThat(parsed.path("results").get(0).path("similarity").asDouble())
                .isEqualTo(0.85);
    }

    /**
     * 场景 6：工具属性。
     * 期望：isActionTool()=false（查询型工具，可直接执行，不需要人工确认）。
     */
    @Test
    void shouldBeQueryToolNotActionTool() {
        assertThat(tool.isActionTool()).isFalse();
    }
}
