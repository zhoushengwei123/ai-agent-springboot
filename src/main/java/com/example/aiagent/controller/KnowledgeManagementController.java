package com.example.aiagent.controller;

import com.example.aiagent.service.KnowledgeManagementService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * 知识库管理接口（第五阶段步骤 7 新增）。
 *
 * <h3>接口清单</h3>
 * <pre>
 *   GET    /api/knowledge/documents                文档列表（含 chunk 数、状态、文件大小）
 *   DELETE /api/knowledge/documents/{id}           删除文档（级联删 chunk）
 *   POST   /api/knowledge/documents/{id}/revectorize  重新向量化
 *   GET    /api/knowledge/stats                    知识库统计
 * </pre>
 *
 * <h3>和现有 Controller 的分工</h3>
 * <pre>
 *   KnowledgeBaseController      —— 初始化 + 检索调试
 *   KnowledgeUploadController    —— 上传
 *   KnowledgeChunkController     —— 查 chunk 明细
 *   KnowledgeManagementController —— 本类，CRUD + 统计 + 重建（步骤 7 新增）
 * </pre>
 * 统一挂在 /api/knowledge 前缀下，路径不冲突。
 */
@Slf4j
@RestController
@RequestMapping("/api/knowledge")
@RequiredArgsConstructor
public class KnowledgeManagementController {

    private final KnowledgeManagementService knowledgeManagementService;

    /**
     * 文档列表。
     *
     * <p>测试：GET /api/knowledge/documents
     */
    @GetMapping("/documents")
    public List<Map<String, Object>> listDocuments() {
        return knowledgeManagementService.listDocuments();
    }

    /**
     * 删除文档（级联删除其所有 chunk）。
     *
     * <p>测试：DELETE /api/knowledge/documents/2
     */
    @DeleteMapping("/documents/{id}")
    public Map<String, Object> deleteDocument(@PathVariable("id") Long id) {
        return knowledgeManagementService.deleteDocument(id);
    }

    /**
     * 重新向量化一个文档的所有 chunk。
     *
     * <p>使用场景：换 Embedding 模型、补做失败的向量化。
     *
     * <p>测试：POST /api/knowledge/documents/1/revectorize
     */
    @PostMapping("/documents/{id}/revectorize")
    public Map<String, Object> revectorize(@PathVariable("id") Long id) {
        return knowledgeManagementService.revectorize(id);
    }

    /**
     * 知识库整体统计。
     *
     * <p>测试：GET /api/knowledge/stats
     */
    @GetMapping("/stats")
    public Map<String, Object> stats() {
        return knowledgeManagementService.getStats();
    }
}
