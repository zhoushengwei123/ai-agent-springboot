package com.example.aiagent.springai.rag.jtb.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Positive;

import java.util.List;

/**
 * JTB RAG debug 搜索请求。
 *
 * <p>它不是最终用户聊天接口，而是“看召回质量”的调试接口。字段设计刻意暴露
 * {@code retrievalStrategy} 和 {@code filters}，方便在 Apifox 中观察不同过滤条件
 * 对结果的影响。</p>
 */
public class JtbRagSearchRequest {

    @NotBlank(message = "query 不能为空")
    private String query;

    @NotBlank(message = "docKey 不能为空")
    private String docKey;

    @Positive(message = "topK 必须大于 0")
    private int topK = 5;

    private String retrievalStrategy = "vector_with_filter";

    @Valid
    private Filters filters = new Filters();

    private boolean includeRawContent;

    public String getQuery() {
        return query;
    }

    public void setQuery(String query) {
        this.query = query;
    }

    public String getDocKey() {
        return docKey;
    }

    public void setDocKey(String docKey) {
        this.docKey = docKey;
    }

    public int getTopK() {
        return topK;
    }

    public void setTopK(int topK) {
        this.topK = topK;
    }

    public String getRetrievalStrategy() {
        return retrievalStrategy;
    }

    public void setRetrievalStrategy(String retrievalStrategy) {
        this.retrievalStrategy = retrievalStrategy;
    }

    public Filters getFilters() {
        return filters;
    }

    public void setFilters(Filters filters) {
        this.filters = filters;
    }

    public boolean isIncludeRawContent() {
        return includeRawContent;
    }

    public void setIncludeRawContent(boolean includeRawContent) {
        this.includeRawContent = includeRawContent;
    }

    public static class Filters {
        private List<String> chunkTypes;
        private String interfaceCode;
        private String sectionNo;

        public List<String> getChunkTypes() {
            return chunkTypes;
        }

        public void setChunkTypes(List<String> chunkTypes) {
            this.chunkTypes = chunkTypes;
        }

        public String getInterfaceCode() {
            return interfaceCode;
        }

        public void setInterfaceCode(String interfaceCode) {
            this.interfaceCode = interfaceCode;
        }

        public String getSectionNo() {
            return sectionNo;
        }

        public void setSectionNo(String sectionNo) {
            this.sectionNo = sectionNo;
        }
    }
}
