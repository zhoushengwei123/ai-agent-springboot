package com.example.aiagent.customer.memory.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.example.aiagent.customer.memory.entity.CsConversationMemoryEntity;

/**
 * 会话记忆槽位 Mapper，映射 {@code cs_conversation_memory}。
 *
 * <p>纯 BaseMapper 接口，无自定义 XML、无注解 SQL。
 * 所有查询用 {@code LambdaQueryWrapper} 在 Service 层拼条件（对齐项目其它 Mapper 风格）。</p>
 *
 * <p><b>包路径约定</b>：放在 {@code customer.copilot.mapper} 下，
 * 因为 {@code cs_conversation_summary}（语义最相近的表）也在 copilot 子域，
 * 且本包已在 {@code AiAgentApplication.@MapperScan} 注册，无需改启动类。</p>
 */
public interface CsConversationMemoryMapper extends BaseMapper<CsConversationMemoryEntity> {
}
