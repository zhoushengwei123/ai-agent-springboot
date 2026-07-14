package com.example.aiagent.controller;

import com.example.aiagent.service.KnowledgeUploadService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 知识库文档上传接口（第五阶段步骤 2）。
 *
 * <h3>接口说明</h3>
 * 用户通过 multipart/form-data 上传一个文档文件，
 * 后端调用 Apache Tika 解析成纯文本，存入 PostgreSQL。
 *
 * 返回 documentId，后续步骤用它来切分 + 向量化。
 *
 * <h3>测试方法</h3>
 * <pre>
 * curl -X POST http://localhost:8081/api/knowledge/upload \
 *      -F "file=@员工手册.md"
 * </pre>
 * 或用 Postman/Apifox 的 form-data 上传。
 *
 * <h3>支持的格式</h3>
 * PDF / Word(.doc/.docx) / Excel / PPT / Markdown / HTML / TXT
 * 由 Apache Tika 的 AutoDetectParser 自动识别。
 */
@Slf4j
@RestController
@RequestMapping("/api/knowledge")
@RequiredArgsConstructor
public class KnowledgeUploadController {

    private final KnowledgeUploadService knowledgeUploadService;

    /**
     * 上传文档接口。
     *
     * @param file multipart 文件
     * @return 包含 documentId 的响应
     */
    @PostMapping("/upload")
    public Map<String, Object> upload(@RequestParam("file") MultipartFile file) {
        Map<String, Object> result = new LinkedHashMap<>();

        try {
            Long documentId = knowledgeUploadService.uploadAndParse(file);

            result.put("success", true);
            result.put("documentId", documentId);
            result.put("fileName", file.getOriginalFilename());
            result.put("fileSize", file.getSize());
            result.put("message", "文档上传并解析成功，下一步将进行切分（步骤 3）");

            log.info("文档上传成功: fileName={}, documentId={}",
                    file.getOriginalFilename(), documentId);

        } catch (IllegalArgumentException | IllegalStateException e) {
            // 业务校验失败（如文件为空、文件已存在）
            result.put("success", false);
            result.put("error", e.getMessage());
            log.warn("文档上传被拒绝: {}", e.getMessage());

        } catch (Exception e) {
            // 解析失败（如文件损坏、不支持的格式）
            result.put("success", false);
            result.put("error", "文档解析失败: " + e.getMessage());
            log.error("文档上传异常", e);
        }

        return result;
    }
}
