package com.example.aiagent.springai.rag.jtb;

import com.example.aiagent.pgmapper.RagChunkMapper;
import com.example.aiagent.pgmapper.entity.RagChunkEntity;
import com.example.aiagent.springai.rag.jtb.dto.JtbRagChunkDetailResponse;
import com.example.aiagent.springai.rag.jtb.dto.JtbRagImportRequest;
import com.example.aiagent.springai.rag.jtb.dto.JtbRagImportResponse;
import com.example.aiagent.springai.rag.jtb.dto.JtbRagSearchRequest;
import com.example.aiagent.springai.rag.jtb.dto.JtbRagSearchResponse;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * JTB RAG 补强调试接口。
 *
 * <p>这个 Controller 专门用于学习和排查，不是正式业务入口。它暴露三个能力：</p>
 *
 * <ol>
 *   <li>{@code /import}：把 PaddleOCR-VL JSON 入库并生成向量。</li>
 *   <li>{@code /search}：带 metadata filter 做 debug 检索，观察召回 chunk。</li>
 *   <li>{@code /chunks/{chunkId}}：查看单个 chunk 的标准化文本和原始 OCR 内容。</li>
 * </ol>
 *
 * <p>为什么放在 {@code /api/debug}：这类接口会暴露本地文件路径、原始 OCR 内容和检索细节，
 * 生产环境应加权限控制或只在内网/开发环境开放。</p>
 */
@RestController
@RequestMapping("/api/debug/rag/jtb")
@RequiredArgsConstructor
public class JtbRagDebugController {

    private final JtbRagImportService importService;
    private final JtbRagSearchService searchService;
    private final RagChunkMapper chunkMapper;

    /**
     * 导入 PaddleOCR-VL JSON。
     *
     * @param request 导入配置，包含 docKey、sourcePath、parserVersion 和切片开关
     * @return 导入统计结果
     * @throws Exception 导入链路失败时交给全局异常处理
     */
    @PostMapping("/import")
    public JtbRagImportResponse importJson(@Valid @RequestBody JtbRagImportRequest request) throws Exception {
        return importService.importJson(request);
    }

    /**
     * 搜索 JTB 接口协议知识。
     *
     * @param request 查询问题、docKey、topK 和 metadata filter
     * @return debug 摘要、引用和召回 chunk 列表
     * @throws Exception embedding 或数据库检索失败时抛出
     */
    @PostMapping("/search")
    public JtbRagSearchResponse search(@Valid @RequestBody JtbRagSearchRequest request) throws Exception {
        return searchService.search(request);
    }

    /**
     * 查看单个 chunk 详情。
     *
     * @param chunkId chunk 主键
     * @return chunk 标准化文本、原始 OCR JSON 和 metadata
     */
    @GetMapping("/chunks/{chunkId}")
    public JtbRagChunkDetailResponse chunkDetail(@PathVariable Long chunkId) {
        RagChunkEntity chunk = chunkMapper.selectById(chunkId);
        if (chunk == null) {
            throw new IllegalArgumentException("chunk 不存在: " + chunkId);
        }
        return new JtbRagChunkDetailResponse(
                chunk.getId(),
                chunk.getChunkType(),
                chunk.getSectionNo(),
                chunk.getSectionTitle(),
                chunk.getTableNo(),
                chunk.getTableTitle(),
                chunk.getInterfaceCode(),
                chunk.getUrl(),
                chunk.getHttpMethod(),
                chunk.getPageStart(),
                chunk.getPageEnd(),
                chunk.getContentText(),
                chunk.getContentRaw(),
                chunk.getMetadata()
        );
    }
}
