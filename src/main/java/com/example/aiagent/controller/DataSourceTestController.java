package com.example.aiagent.controller;

import com.example.aiagent.mapper.ChatSessionMapper;
import com.example.aiagent.pgmapper.PgKnowledgeDocumentMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 多数据源连通性测试接口。
 *
 * 同时查 MySQL 和 PostgreSQL，验证两个数据源都能正常工作。
 * 这是步骤 1 的"验收接口"——能查到两边的数据，说明配置没问题。
 *
 * 测试方法：
 *   GET http://localhost:8081/api/test/datasource
 */
@RestController
@RequestMapping("/api/test")
@RequiredArgsConstructor
public class DataSourceTestController {

    private final ChatSessionMapper chatSessionMapper;          // MySQL
    private final PgKnowledgeDocumentMapper pgDocumentMapper;   // PostgreSQL

    @GetMapping("/datasource")
    public Map<String, Object> test() {
        Map<String, Object> result = new LinkedHashMap<>();

        // 测 MySQL：查会话表行数
        try {
            long mysqlCount = chatSessionMapper.selectCount(null);
            result.put("mysql", Map.of(
                    "status", "OK",
                    "table", "chat_session",
                    "rowCount", mysqlCount
            ));
        } catch (Exception e) {
            result.put("mysql", Map.of("status", "FAIL", "error", e.getMessage()));
        }

        // 测 PostgreSQL：查文档表行数
        try {
            long pgCount = pgDocumentMapper.selectCount(null);
            result.put("postgresql", Map.of(
                    "status", "OK",
                    "table", "knowledge_document",
                    "rowCount", pgCount
            ));
        } catch (Exception e) {
            result.put("postgresql", Map.of("status", "FAIL", "error", e.getMessage()));
        }

        return result;
    }
}
