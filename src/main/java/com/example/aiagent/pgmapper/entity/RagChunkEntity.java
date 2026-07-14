package com.example.aiagent.pgmapper.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.example.aiagent.config.JsonbTypeHandler;

import java.time.LocalDateTime;

/**
 * RAG 补强阶段的 chunk 实体。
 *
 * <p>它对应 {@code rag_chunk} 表，保存“已经按版面和接口语义切好的知识单元”。
 * 这里的 chunk 不是简单固定长度文本，而是带类型的结构化单元，例如：</p>
 *
 * <ul>
 *   <li>{@code section_text}：正文说明类 chunk。</li>
 *   <li>{@code interface_spec}：一个接口的业务描述、URL、IPCType、字段表聚合。</li>
 *   <li>{@code table_schema}：单张请求报文字段表。</li>
 *   <li>{@code code_reference}：返回码、通用报文结构等公共引用表。</li>
 * </ul>
 *
 * <p>字段设计的重点是可过滤、可溯源。接口协议文档里大量字段名重复，
 * 例如 {@code CompanyId}、{@code UpdateTime}，如果没有 {@code sectionNo}、
 * {@code tableNo}、{@code interfaceCode} 这些 metadata，向量检索很容易把不同接口混在一起。</p>
 */
@TableName(value = "rag_chunk", autoResultMap = true)
public class RagChunkEntity {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long docId;
    private String chunkKey;
    private String chunkType;
    private String sectionNo;
    private String sectionTitle;
    private String sectionPath;
    private String tableNo;
    private String tableTitle;
    private String interfaceCode;
    private String url;
    private String httpMethod;
    private Integer pageStart;
    private Integer pageEnd;
    private String contentText;

    /**
     * 原始 OCR 结构化内容。
     *
     * <p>这个字段是 jsonb，不是给模型直接生成答案用的，而是给 debug 和溯源用的：
     * 例如保存原始 HTML table、OCR block label、bbox、pageNo。MyBatis 直接写 String
     * 到 jsonb 会类型不匹配，因此必须显式使用 {@link JsonbTypeHandler}。</p>
     */
    @TableField(typeHandler = JsonbTypeHandler.class)
    private String contentRaw;

    /**
     * 扩展 metadata。
     *
     * <p>这里保存不适合展开成独立列、但后续可能用于检索过滤或排查的信息，例如：
     * {@code parser_confidence}、{@code bbox}、{@code source_labels}、{@code heading_level}。
     * 常用过滤字段仍然要独立成列，避免把所有查询都写成 jsonb 表达式。</p>
     */
    @TableField(typeHandler = JsonbTypeHandler.class)
    private String metadata;

    private String contentHash;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;

    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
    }

    public Long getDocId() {
        return docId;
    }

    public void setDocId(Long docId) {
        this.docId = docId;
    }

    public String getChunkKey() {
        return chunkKey;
    }

    public void setChunkKey(String chunkKey) {
        this.chunkKey = chunkKey;
    }

    public String getChunkType() {
        return chunkType;
    }

    public void setChunkType(String chunkType) {
        this.chunkType = chunkType;
    }

    public String getSectionNo() {
        return sectionNo;
    }

    public void setSectionNo(String sectionNo) {
        this.sectionNo = sectionNo;
    }

    public String getSectionTitle() {
        return sectionTitle;
    }

    public void setSectionTitle(String sectionTitle) {
        this.sectionTitle = sectionTitle;
    }

    public String getSectionPath() {
        return sectionPath;
    }

    public void setSectionPath(String sectionPath) {
        this.sectionPath = sectionPath;
    }

    public String getTableNo() {
        return tableNo;
    }

    public void setTableNo(String tableNo) {
        this.tableNo = tableNo;
    }

    public String getTableTitle() {
        return tableTitle;
    }

    public void setTableTitle(String tableTitle) {
        this.tableTitle = tableTitle;
    }

    public String getInterfaceCode() {
        return interfaceCode;
    }

    public void setInterfaceCode(String interfaceCode) {
        this.interfaceCode = interfaceCode;
    }

    public String getUrl() {
        return url;
    }

    public void setUrl(String url) {
        this.url = url;
    }

    public String getHttpMethod() {
        return httpMethod;
    }

    public void setHttpMethod(String httpMethod) {
        this.httpMethod = httpMethod;
    }

    public Integer getPageStart() {
        return pageStart;
    }

    public void setPageStart(Integer pageStart) {
        this.pageStart = pageStart;
    }

    public Integer getPageEnd() {
        return pageEnd;
    }

    public void setPageEnd(Integer pageEnd) {
        this.pageEnd = pageEnd;
    }

    public String getContentText() {
        return contentText;
    }

    public void setContentText(String contentText) {
        this.contentText = contentText;
    }

    public String getContentRaw() {
        return contentRaw;
    }

    public void setContentRaw(String contentRaw) {
        this.contentRaw = contentRaw;
    }

    public String getMetadata() {
        return metadata;
    }

    public void setMetadata(String metadata) {
        this.metadata = metadata;
    }

    public String getContentHash() {
        return contentHash;
    }

    public void setContentHash(String contentHash) {
        this.contentHash = contentHash;
    }

    public LocalDateTime getCreatedAt() {
        return createdAt;
    }

    public void setCreatedAt(LocalDateTime createdAt) {
        this.createdAt = createdAt;
    }

    public LocalDateTime getUpdatedAt() {
        return updatedAt;
    }

    public void setUpdatedAt(LocalDateTime updatedAt) {
        this.updatedAt = updatedAt;
    }
}
