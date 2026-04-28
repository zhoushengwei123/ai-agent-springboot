package com.example.aiagent.dto;

import java.util.List;

/**
 * 意图识别结构化结果。
 *
 * 这个对象就是我们希望模型稳定输出的 JSON 结构。
 * 企业项目里不要只相信模型“看起来像 JSON”，后端必须解析成明确的对象。
 */
public record IntentAnalysisResponse(
        /**
         * 用户意图。
         *
         * 当前允许值：
         * CHAT：普通聊天
         * CODE_HELP：代码帮助
         * ERROR_ANALYSIS：错误日志分析
         * SQL_GENERATION：SQL 生成
         * KNOWLEDGE_QA：知识库问答
         * TOOL_REQUEST：需要调用工具
         * UNKNOWN：无法判断
         */
        String intent,

        /**
         * 用一句话总结用户需求。
         */
        String summary,

        /**
         * 是否需要后端工具参与。
         *
         * 例如查数据库、查当前时间、调用业务接口，通常就是 true。
         */
        Boolean needTool,

        /**
         * 从用户输入中提取关键词。
         */
        List<String> keywords,

        /**
         * 置信度，范围 0 到 1。
         *
         * 1 表示非常确定，0 表示完全不确定。
         */
        Double confidence
) {
}
