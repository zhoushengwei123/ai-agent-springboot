package com.example.aiagent.dto;

import java.util.List;

/**
 * 通用分页响应。
 *
 * 企业后台列表接口通常不要只返回 records，
 * 还要返回 total/pageNo/pageSize，前端才能渲染分页器。
 */
public record PageResponse<T>(
        long pageNo,
        long pageSize,
        long total,
        List<T> records
) {
}
