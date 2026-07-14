package com.example.aiagent.mcp;

import java.util.List;
import java.util.Map;

/**
 * MCP 提示模板定义 DTO（第七阶段步骤 2 新增）。
 *
 * 作用：
 *   对应 MCP 规范里 prompts/list 响应中的单个 prompt 对象。
 *   表示服务端预定义的、可复用的提示词模板。
 *
 * Prompts 和 Tools / Resources 的区别（重要）：
 *   - Tools：模型主动调用的"动作"
 *   - Resources：应用层提供的"资料"
 *   - Prompts：服务端预定义的"提示词模板"，用户/AI 应用层主动选取
 *
 * 典型场景：
 *   服务端预置一个"代码审查"提示模板，客户端一键插入，省去用户重复写 prompt。
 *
 * 结构（对应规范）：
 *   {
 *     "name": "code-review",
 *     "description": "审查 Java 代码的提示模板",
 *     "arguments": [ {"name":"code","description":"要审查的代码","required":true} ]
 *   }
 *
 * @param name        模板名（客户端 prompts/get 时用）
 * @param description 模板描述
 * @param arguments   模板参数列表（每个参数有 name/description/required）
 */
public record McpPromptDefinition(
        String name,
        String description,
        List<Map<String, Object>> arguments
) {
}
