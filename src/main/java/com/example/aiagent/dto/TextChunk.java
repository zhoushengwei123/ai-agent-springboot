package com.example.aiagent.dto;

import java.util.Map;

/**
 * 切分后的单个 chunk。
 *
 * 不直接存数据库，是切分器（TextSplitter）的输出，
 * 后续由 KnowledgeUploadService 持久化到 knowledge_chunk 表。
 *
 * 字段说明：
 *   content    chunk 的文本内容
 *   index      在原文中的位置（从 0 开始）
 *   charCount  字符数
 *   metadata   额外信息（如章节路径，MarkdownHeaderSplitter 会填）
 */
public class TextChunk {

    private String content;
    private int index;
    private int charCount;
    private Map<String, String> metadata;

    public TextChunk() {}

    public TextChunk(String content, int index) {
        this.content = content;
        this.index = index;
        this.charCount = content != null ? content.length() : 0;
    }

    public TextChunk(String content, int index, Map<String, String> metadata) {
        this(content, index);
        this.metadata = metadata;
    }

    public String getContent() { return content; }
    public void setContent(String content) { this.content = content; }
    public int getIndex() { return index; }
    public void setIndex(int index) { this.index = index; }
    public int getCharCount() { return charCount; }
    public void setCharCount(int charCount) { this.charCount = charCount; }
    public Map<String, String> getMetadata() { return metadata; }
    public void setMetadata(Map<String, String> metadata) { this.metadata = metadata; }

    @Override
    public String toString() {
        return "TextChunk{index=" + index + ", chars=" + charCount +
                ", preview='" + (content != null && content.length() > 50 ?
                content.substring(0, 50) + "..." : content) + "'}";
    }
}
