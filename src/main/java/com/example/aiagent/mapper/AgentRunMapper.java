package com.example.aiagent.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.example.aiagent.entity.AgentRunEntity;
import org.apache.ibatis.annotations.Mapper;

/**
 * agent_run 表 Mapper（第六阶段步骤 2 新增）。
 *
 * 继承 BaseMapper 自动获得 selectById / insert / updateById 等基础方法。
 * 当前不需要自定义 SQL，所有操作都靠 BaseMapper 就够了。
 */
@Mapper
public interface AgentRunMapper extends BaseMapper<AgentRunEntity> {
}
