package com.example.aiagent.customer.rag;

import com.example.aiagent.customer.rag.config.CustomerRagElasticsearchProperties;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Exact Recall 查询测试：精确通道也必须携带租户/知识空间/状态过滤。 */
class CustomerKnowledgeElasticKeywordSearchServiceTest {

    @Test
    void shouldKeepIsolationFiltersWhenSearchingExactToken() throws Exception {
        CustomerRagElasticsearchProperties properties = new CustomerRagElasticsearchProperties();
        properties.setEnabled(true);
        properties.setIndexName("cs_knowledge_chunk_v1");
        CustomerKnowledgeElasticsearchClient client = mock(CustomerKnowledgeElasticsearchClient.class);
        ObjectMapper objectMapper = new ObjectMapper();
        when(client.search(anyString(), anyString()))
                .thenReturn(objectMapper.readTree("{\"hits\":{\"hits\":[]}}"));
        CustomerKnowledgeElasticKeywordSearchService service =
                new CustomerKnowledgeElasticKeywordSearchService(properties, client, objectMapper);

        service.searchExact(1L, 12L, "AF-2026", List.of("policy_clause"), 10);

        ArgumentCaptor<String> jsonCaptor = ArgumentCaptor.forClass(String.class);
        verify(client).search(org.mockito.ArgumentMatchers.eq("cs_knowledge_chunk_v1"), jsonCaptor.capture());
        JsonNode query = objectMapper.readTree(jsonCaptor.getValue());
        String serialized = query.toString();
        assertThat(serialized).contains("tenantId", "knowledgeSpaceId", "chunkStatus", "AF-2026");
        assertThat(serialized).contains("stableChunkKey.keyword");
        assertThat(serialized).doesNotContain("multi_match");
    }
}
