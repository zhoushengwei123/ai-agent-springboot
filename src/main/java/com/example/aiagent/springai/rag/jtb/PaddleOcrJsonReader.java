package com.example.aiagent.springai.rag.jtb;

import com.example.aiagent.springai.rag.jtb.model.OcrBlock;
import com.example.aiagent.springai.rag.jtb.model.OcrPage;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * 读取 PaddleOCR-VL 导出的 JSON，并转换成本项目内部的页面版面块模型。
 *
 * <p>这个类只负责“读文件 + 基础字段映射 + 阅读顺序排序”，不负责切片、不负责
 * embedding、不负责写数据库。这样拆分的原因是：OCR JSON 的字段结构可能随
 * PaddleOCR 版本变化，而切片策略属于业务规则；二者分开后，后续替换 OCR 引擎
 * 时只需要改 Reader，不影响 chunk 生成逻辑。</p>
 */
@Component
@RequiredArgsConstructor
public class PaddleOcrJsonReader {

    private final ObjectMapper objectMapper;

    /**
     * 从本地路径读取 PaddleOCR-VL JSON。
     *
     * @param sourcePath JSON 文件路径，例如 {@code C:/Users/dev/Downloads/JTB.pdf_by_PaddleOCR-VL-1.6.json}
     * @return 按页码升序排列的 OCR 页面列表
     * @throws IOException 文件不存在、读取失败或 JSON 结构非法时抛出
     */
    public List<OcrPage> read(String sourcePath) throws IOException {
        JsonNode root = objectMapper.readTree(Files.readString(Path.of(sourcePath)));
        if (!root.isArray()) {
            throw new IllegalArgumentException("PaddleOCR JSON 顶层必须是数组，每个元素对应一页");
        }

        List<OcrPage> pages = new ArrayList<>();
        for (int i = 0; i < root.size(); i++) {
            JsonNode pageNode = root.get(i);
            JsonNode listNode = pageNode.path("prunedResult").path("parsing_res_list");

            List<OcrBlock> blocks = new ArrayList<>();
            if (listNode.isArray()) {
                for (JsonNode blockNode : listNode) {
                    blocks.add(toBlock(blockNode));
                }
            }

            // 第 1 步：优先按 PaddleOCR 的 block_order 排序。
            // 第 2 步：部分 figure_title/table 没有稳定 block_order，再用 bbox 的 top/left 兜底。
            // 这样做的目标是尽量恢复“人阅读 PDF 时的顺序”，后续标题栈和表题绑定都依赖这个顺序。
            blocks.sort(Comparator
                    .comparing((OcrBlock block) -> block.order() == null ? Integer.MAX_VALUE : block.order())
                    .thenComparing(OcrBlock::top)
                    .thenComparing(OcrBlock::left));

            String markdownText = pageNode.path("markdown").path("text").asText("");
            pages.add(new OcrPage(i + 1, List.copyOf(blocks), markdownText));
        }
        return pages;
    }

    private OcrBlock toBlock(JsonNode blockNode) {
        String label = blockNode.path("block_label").asText("");
        String content = blockNode.path("block_content").asText("");
        Integer order = blockNode.hasNonNull("block_order") ? blockNode.path("block_order").asInt() : null;
        List<Integer> bbox = new ArrayList<>();
        JsonNode bboxNode = blockNode.path("block_bbox");
        if (bboxNode.isArray()) {
            for (JsonNode value : bboxNode) {
                bbox.add(value.asInt());
            }
        }
        return new OcrBlock(label, content, order, bbox, blockNode);
    }
}
