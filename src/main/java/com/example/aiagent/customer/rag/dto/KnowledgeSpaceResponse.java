package com.example.aiagent.customer.rag.dto;

import com.fasterxml.jackson.annotation.JsonFormat;

import java.time.LocalDateTime;

/**
 * 知识空间响应 DTO。
 *
 * <p>用于空间创建和查询结果返回，只暴露接口调试需要的字段。
 * 不返回 metadata 原文，避免后续权限策略或内部召回配置直接暴露给调用方。</p>
 */
public record KnowledgeSpaceResponse(
        Long id,
        Long tenantId,
        String spaceCode,
        String spaceName,
        String spaceType,
        String spaceStatus,
        String defaultLocale,
        @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss", timezone = "Asia/Shanghai")
        LocalDateTime createdAt
) {
}
