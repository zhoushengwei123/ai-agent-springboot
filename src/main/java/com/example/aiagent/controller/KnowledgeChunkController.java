package com.example.aiagent.controller;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.example.aiagent.pgmapper.PgKnowledgeChunkMapper;
import com.example.aiagent.pgmapper.entity.PgKnowledgeChunkEntity;
import com.example.aiagent.pgmapper.PgKnowledgeDocumentMapper;
import com.example.aiagent.pgmapper.entity.PgKnowledgeDocumentEntity;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.*;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 知识库切分查询接口（步骤 3）。
 *
 * 用于查看某份文档被切分成多少 chunk、每个 chunk 的内容。
 * 调优 chunk_size / overlap 时看这个接口。
 */
@Slf4j
@RestController
@RequestMapping("/api/knowledge")
@RequiredArgsConstructor
public class KnowledgeChunkController {

    private final PgKnowledgeDocumentMapper documentMapper;
    private final PgKnowledgeChunkMapper chunkMapper;

    /**
     * 查询某份文档的所有 chunk。
     *
     * GET /api/knowledge/documents/{documentId}/chunks
     */
    @GetMapping("/documents/{documentId}/chunks")
    public Map<String, Object> listChunks(@PathVariable Long documentId) {
        Map<String, Object> result = new LinkedHashMap<>();

        // 查文档信息
        PgKnowledgeDocumentEntity doc = documentMapper.selectById(documentId);
        if (doc == null) {
            result.put("success", false);
            result.put("error", "文档不存在: documentId=" + documentId);
            return result;
        }

        // 查所有 chunk
        LambdaQueryWrapper<PgKnowledgeChunkEntity> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(PgKnowledgeChunkEntity::getDocumentId, documentId)
               .orderByAsc(PgKnowledgeChunkEntity::getChunkIndex);
        List<PgKnowledgeChunkEntity> chunks = chunkMapper.selectList(wrapper);

        // 统计信息
        int minLen = chunks.stream().mapToInt(PgKnowledgeChunkEntity::getCharCount).min().orElse(0);
        int maxLen = chunks.stream().mapToInt(PgKnowledgeChunkEntity::getCharCount).max().orElse(0);
        double avgLen = chunks.stream().mapToInt(PgKnowledgeChunkEntity::getCharCount).average().orElse(0);
        long withEmbedding = chunks.stream().filter(c -> c.getEmbedding() != null).count();

        result.put("success", true);
        result.put("document", Map.of(
                "id", doc.getId(),
                "title", doc.getTitle(),
                "status", doc.getStatus(),
                "sourceType", doc.getSourceType(),
                "chunkCount", doc.getChunkCount()
        ));
        result.put("stats", Map.of(
                "totalChunks", chunks.size(),
                "minLen", minLen,
                "maxLen", maxLen,
                "avgLen", Math.round(avgLen),
                "withEmbedding", withEmbedding,
                "pendingEmbedding", chunks.size() - withEmbedding
        ));
        // chunk 内容（content 可能很长，前端按需展示）
        result.put("chunks", chunks.stream().map(c -> Map.of(
                "id", c.getId(),
                "index", c.getChunkIndex(),
                "charCount", c.getCharCount(),
                "hasEmbedding", c.getEmbedding() != null,
                "preview", truncate(c.getContent(), 200)
        )).toList());

        return result;
    }

    private String truncate(String text, int maxLen) {
        if (text == null) return "";
        return text.length() > maxLen ? text.substring(0, maxLen) + "..." : text;
    }
}
