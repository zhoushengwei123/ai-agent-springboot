package com.example.aiagent.customer.ticket.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.example.aiagent.customer.ticket.entity.CsUserEntity;

/**
 * {@code cs_user} 的 MyBatis-Plus Mapper。
 *
 * <p>阶段 5 只用它读取可分配客服和主管，不处理登录、密码或权限认证。
 * 自动分配时必须由 Service 显式过滤 tenantId、userStatus、userType。</p>
 */
public interface CsUserMapper extends BaseMapper<CsUserEntity> {
}
