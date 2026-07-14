package com.example.aiagent.springai.rag.jtb.model;

import java.util.List;

/**
 * PaddleOCR-VL 单页解析结果的内部模型。
 *
 * <p>为什么不直接在业务代码里传 Jackson 的 {@code JsonNode}：
 * {@code JsonNode} 适合读取原始 JSON，但不适合承载业务语义。切片阶段真正关心的是
 * 页码、版面块列表和 markdown 文本，而不是 PaddleOCR JSON 的所有细节。先转换成
 * 这个内部模型，可以把 OCR 格式变化控制在 Reader 一层。</p>
 *
 * @param pageNo       页码，从 1 开始，回答引用和 debug 展示都依赖它
 * @param blocks       当前页按阅读顺序排序后的版面块
 * @param markdownText PaddleOCR 输出的整页 markdown，可作为兜底排查材料
 */
public record OcrPage(int pageNo, List<OcrBlock> blocks, String markdownText) {
}
