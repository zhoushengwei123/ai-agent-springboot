package com.example.aiagent.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.example.aiagent.entity.AgentStepEntity;
import org.apache.ibatis.annotations.Mapper;

/**
 * agent_step 表 Mapper。
 *
 * <p>职责：
 * 只提供 MyBatis-Plus 的基础 CRUD 能力。第 5 阶段的查询需求很简单：
 * 按 agent_run_id + step_index 回放步骤，所以不需要手写 XML SQL。</p>
 */
@Mapper
public interface AgentStepMapper extends BaseMapper<AgentStepEntity> {
}
