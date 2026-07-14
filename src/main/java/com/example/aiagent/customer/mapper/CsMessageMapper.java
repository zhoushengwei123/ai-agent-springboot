package com.example.aiagent.customer.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.example.aiagent.customer.entity.CsMessageEntity;

/**
 * {@code cs_message} 的 MyBatis-Plus Mapper。
 *
 * <p>消息表是会话链路的事实记录。当前通过 BaseMapper 插入和分页查询；
 * 后续接入流式回复、附件、引用来源时，可以继续扩展专用查询方法。</p>
 */
public interface CsMessageMapper extends BaseMapper<CsMessageEntity> {
}
