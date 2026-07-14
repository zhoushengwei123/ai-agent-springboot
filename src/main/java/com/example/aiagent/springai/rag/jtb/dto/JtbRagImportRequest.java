package com.example.aiagent.springai.rag.jtb.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;

/**
 * JTB OCR JSON 导入请求。
 *
 * <p>字段和开发文档里的 Apifox 示例保持一致。这里不直接使用 MultipartFile，
 * 是因为当前 OCR JSON 已经由 PaddleOCR-VL 生成在本地磁盘；debug 阶段传路径更利于
 * 反复导入、断点调试和对比切片结果。</p>
 */
public class JtbRagImportRequest {

    @NotBlank(message = "docKey 不能为空")
    private String docKey;

    @NotBlank(message = "title 不能为空")
    private String title;

    @NotBlank(message = "sourceType 不能为空")
    private String sourceType;

    @NotBlank(message = "sourcePath 不能为空")
    private String sourcePath;

    @NotBlank(message = "parserName 不能为空")
    private String parserName;

    @NotBlank(message = "parserVersion 不能为空")
    private String parserVersion;

    private String embeddingModel;

    @Valid
    private ChunkOptions chunkOptions = new ChunkOptions();

    public String getDocKey() {
        return docKey;
    }

    public void setDocKey(String docKey) {
        this.docKey = docKey;
    }

    public String getTitle() {
        return title;
    }

    public void setTitle(String title) {
        this.title = title;
    }

    public String getSourceType() {
        return sourceType;
    }

    public void setSourceType(String sourceType) {
        this.sourceType = sourceType;
    }

    public String getSourcePath() {
        return sourcePath;
    }

    public void setSourcePath(String sourcePath) {
        this.sourcePath = sourcePath;
    }

    public String getParserName() {
        return parserName;
    }

    public void setParserName(String parserName) {
        this.parserName = parserName;
    }

    public String getParserVersion() {
        return parserVersion;
    }

    public void setParserVersion(String parserVersion) {
        this.parserVersion = parserVersion;
    }

    public String getEmbeddingModel() {
        return embeddingModel;
    }

    public void setEmbeddingModel(String embeddingModel) {
        this.embeddingModel = embeddingModel;
    }

    public ChunkOptions getChunkOptions() {
        return chunkOptions;
    }

    public void setChunkOptions(ChunkOptions chunkOptions) {
        this.chunkOptions = chunkOptions;
    }

    /**
     * 切片开关。
     *
     * <p>这些选项暴露到 debug API，是为了学习阶段能快速比较不同策略的效果；
     * 真正生产环境通常会把它们固定成服务端配置，避免调用方随意改变入库策略。</p>
     */
    public static class ChunkOptions {
        private boolean enableInterfaceAggregation = true;
        private boolean enableTableSchemaChunk = true;
        private boolean ignoreDirectoryPages = true;
        private int maxSectionTextChars = 1200;

        public boolean isEnableInterfaceAggregation() {
            return enableInterfaceAggregation;
        }

        public void setEnableInterfaceAggregation(boolean enableInterfaceAggregation) {
            this.enableInterfaceAggregation = enableInterfaceAggregation;
        }

        public boolean isEnableTableSchemaChunk() {
            return enableTableSchemaChunk;
        }

        public void setEnableTableSchemaChunk(boolean enableTableSchemaChunk) {
            this.enableTableSchemaChunk = enableTableSchemaChunk;
        }

        public boolean isIgnoreDirectoryPages() {
            return ignoreDirectoryPages;
        }

        public void setIgnoreDirectoryPages(boolean ignoreDirectoryPages) {
            this.ignoreDirectoryPages = ignoreDirectoryPages;
        }

        public int getMaxSectionTextChars() {
            return maxSectionTextChars;
        }

        public void setMaxSectionTextChars(int maxSectionTextChars) {
            this.maxSectionTextChars = maxSectionTextChars;
        }
    }
}
