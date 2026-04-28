package com.example.aiagent.dto;

import java.util.List;

/**
 * 基于上下文问答的响应。
 *
 * 这里返回 answer 和 references，是为了让你提前理解 RAG 项目的常见结构：
 * 1. answer：模型回答。
 * 2. references：回答依据来自哪些资料。
 */
public record ContextQaResponse(
        /**
         * 模型基于资料生成的答案。
         *
         * 如果资料中没有答案，必须是：
         * "资料中未提供。"
         */
        String answer,

        /**
         * 引用来源。
         *
         * 当前阶段是写死资料编号。
         * 后续接 RAG 时，这里会变成文档 ID、文件名、页码、chunkId 等。
         */
        List<String> references
) {
}
