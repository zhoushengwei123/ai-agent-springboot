package com.example.aiagent.mcp;

import java.util.Map;

/**
 * MCP 资源定义 DTO（第七阶段步骤 2 新增）。
 *
 * 作用：
 *   对应 MCP 规范里 resources/list 响应中的单个 resource 对象。
 *   表示服务端暴露的可读数据（文件、配置、静态文档等）。
 *
 * Resources 和 Tools 的本质区别（重要）：
 *   - Tools：模型"主动决定调用"的能力，有 inputSchema（参数）
 *   - Resources：应用层"提供"给模型读取的数据，类似"附件/参考材料"
 *   - 类比：Tools 是"动作"，Resources 是"资料"
 *
 * 结构（对应规范）：
 *   {
 *     "uri": "file:///config/readme.md",
 *     "name": "readme",
 *     "description": "项目说明文档",
 *     "mimeType": "text/markdown"
 *   }
 *
 * @param uri         资源唯一标识（规范要求是 URI 格式，如 file:// http:// 自定义 scheme）
 * @param name        人类可读的名字
 * @param description 描述
 * @param mimeType    MIME 类型（text/plain, text/markdown, application/json 等）
 */
public record McpResourceDefinition(
        String uri,
        String name,
        String description,
        String mimeType,
        Map<String, Object> annotations
) {
}
