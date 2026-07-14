package com.example.aiagent.springai.rag.jtb.model;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.List;

/**
 * PaddleOCR-VL 版面块的内部模型。
 *
 * <p>一个 block 可以是标题、正文、表题、表格、图片或页码。切片策略的核心不是“文本长度”，
 * 而是 {@code label} 表示的版面语义：例如 {@code figure_title} 必须绑定后面的
 * {@code table}，{@code paragraph_title} 必须更新标题栈。</p>
 *
 * @param label      PaddleOCR 的 block_label，例如 text、paragraph_title、table
 * @param content    block_content，表格时通常是 HTML table
 * @param order      OCR 给出的阅读顺序；为空时由 bbox 兜底排序
 * @param bbox       block_bbox，格式通常是 [left, top, right, bottom]
 * @param raw        原始 block JSON，用于 content_raw 溯源
 */
public record OcrBlock(String label, String content, Integer order, List<Integer> bbox, JsonNode raw) {

    /**
     * 读取 bbox 的 top 坐标。
     *
     * <p>有些 PaddleOCR block 没有 block_order。为了恢复阅读顺序，需要用 y 坐标兜底。
     * bbox 缺失时返回一个大值，让这类异常 block 排在后面，避免打乱正常正文。</p>
     */
    public int top() {
        return bbox != null && bbox.size() > 1 ? bbox.get(1) : Integer.MAX_VALUE;
    }

    /**
     * 读取 bbox 的 left 坐标，用于同一行内从左到右排序。
     */
    public int left() {
        return bbox != null && !bbox.isEmpty() ? bbox.get(0) : Integer.MAX_VALUE;
    }
}
