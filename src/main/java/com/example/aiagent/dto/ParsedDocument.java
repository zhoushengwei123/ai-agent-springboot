package com.example.aiagent.dto;

import java.util.Map;

/**
 * 文档解析结果。
 *
 * DocumentParserService.parse() 返回这个对象。
 * 包含：解析出的纯文本 + 文档元数据。
 *
 * 为什么把元数据单独拎出来：
 *   Tika 不只能提取文本，还能提取"作者""创建时间""页数"等信息。
 *   这些元数据要存到 knowledge_document 表的 metadata 字段（JSONB），
 *   后续检索时可以按元数据过滤（"只搜张三写的文档"）。
 */
public class ParsedDocument {

    /** 解析出的纯文本（已清洗） */
    private String text;

    /** 文档内容类型（如 application/pdf、text/markdown） */
    private String contentType;

    /** 文档标题（来自文件名或文档内部元数据） */
    private String title;

    /** 元数据（作者、创建时间、页数等，Tika 提取的） */
    private Map<String, String> metadata;

    /** 解析出的字符数（清洗后） */
    private int charCount;

    public ParsedDocument() {}

    public ParsedDocument(String text, String contentType, String title,
                          Map<String, String> metadata) {
        this.text = text;
        this.contentType = contentType;
        this.title = title;
        this.metadata = metadata;
        this.charCount = text != null ? text.length() : 0;
    }

    public String getText() { return text; }
    public void setText(String text) { this.text = text; }
    public String getContentType() { return contentType; }
    public void setContentType(String contentType) { this.contentType = contentType; }
    public String getTitle() { return title; }
    public void setTitle(String title) { this.title = title; }
    public Map<String, String> getMetadata() { return metadata; }
    public void setMetadata(Map<String, String> metadata) { this.metadata = metadata; }
    public int getCharCount() { return charCount; }
    public void setCharCount(int charCount) { this.charCount = charCount; }
}
