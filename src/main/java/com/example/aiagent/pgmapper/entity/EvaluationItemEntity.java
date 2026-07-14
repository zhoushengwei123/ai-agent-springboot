package com.example.aiagent.pgmapper.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.example.aiagent.config.PgLongArrayTypeHandler;

import java.time.LocalDateTime;

/**
 * 评测条目实体（对应 evaluation_item 表）。
 *
 * <h3>核心字段</h3>
 * <ul>
 *   <li>{@code question} —— 评测问题</li>
 *   <li>{@code expectedChunkIds} —— 期望命中的 chunkId 数组（评测基准 ground truth）</li>
 *   <li>{@code expectedDocumentIds} —— 期望命中的 documentId 数组（文档级评测用）</li>
 * </ul>
 *
 * <h3>PG 数组类型处理</h3>
 * PostgreSQL 的 {@code BIGINT[]} 是原生数组类型，MyBatis-Plus 默认不支持，
 * 需要自定义 {@link PgLongArrayTypeHandler} 把 {@code Long[]} ↔ {@code PGobject(type=_int8)} 互转。
 * 参考 {@code JsonbTypeHandler} 处理 JSONB 的同类做法。
 */
@TableName(value = "evaluation_item", autoResultMap = true)
public class EvaluationItemEntity {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long datasetId;

    private String question;

    /** 期望命中的 chunkId 数组（评测基准）。用自定义 TypeHandler 处理 PG BIGINT[]。 */
    @TableField(typeHandler = PgLongArrayTypeHandler.class)
    private Long[] expectedChunkIds;

    /** 期望命中的 documentId 数组。 */
    @TableField(typeHandler = PgLongArrayTypeHandler.class)
    private Long[] expectedDocumentIds;

    private String note;

    private LocalDateTime createdAt;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public Long getDatasetId() { return datasetId; }
    public void setDatasetId(Long datasetId) { this.datasetId = datasetId; }
    public String getQuestion() { return question; }
    public void setQuestion(String question) { this.question = question; }
    public Long[] getExpectedChunkIds() { return expectedChunkIds; }
    public void setExpectedChunkIds(Long[] expectedChunkIds) { this.expectedChunkIds = expectedChunkIds; }
    public Long[] getExpectedDocumentIds() { return expectedDocumentIds; }
    public void setExpectedDocumentIds(Long[] expectedDocumentIds) { this.expectedDocumentIds = expectedDocumentIds; }
    public String getNote() { return note; }
    public void setNote(String note) { this.note = note; }
    public LocalDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(LocalDateTime createdAt) { this.createdAt = createdAt; }
}
