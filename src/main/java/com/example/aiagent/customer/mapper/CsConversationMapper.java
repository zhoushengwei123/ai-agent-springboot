package com.example.aiagent.customer.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.example.aiagent.customer.entity.CsConversationEntity;

/**
 * {@code cs_conversation} 的 MyBatis-Plus Mapper。
 *
 * <p>阶段 1 使用 BaseMapper 完成会话创建、分页查询和按 ID 更新。
 * 后续如果要做会话全文检索、复杂统计或跨表聚合，再增加 XML/注解 SQL。</p>
 */
public interface CsConversationMapper extends BaseMapper<CsConversationEntity> {
}
