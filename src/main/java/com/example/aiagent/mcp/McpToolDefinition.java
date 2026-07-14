package com.example.aiagent.mcp;

import java.util.Map;

/**
 * MCP 工具定义 DTO（第七阶段步骤 1 新增）。
 *
 * 作用：
 *   对应 MCP 规范里 tools/list 响应中的单个 tool 对象。
 *   把第三阶段的 AiTool 转成 MCP 标准格式。
 *
 * 结构（对应规范）：
 *   {
 *     "name": "getCurrentTime",
 *     "description": "...",
 *     "inputSchema": { "type": "object", "properties": {...} }
 *   }
 *
 * 注意 MCP 和 OpenAI 的字段名区别：
 *   OpenAI tools schema 用 "parameters"
 *   MCP 用 "inputSchema"
 *   这是协议适配层要做字段名转换的地方。
 *
 * @param name        工具名（模型调用时用）
 * @param description 工具描述（模型判断要不要调用时用）
 * @param inputSchema 输入参数 JSON Schema
 */
public record McpToolDefinition(
        String name,
        String description,
        Map<String, Object> inputSchema
) {
}
