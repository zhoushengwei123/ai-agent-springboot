package com.example.aiagent.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.example.aiagent.entity.DemoUserEntity;

/**
 * 演示用户 Mapper。
 *
 * BaseMapper 已经提供常用 CRUD：
 * - selectById
 * - selectList
 * - insert
 * - updateById
 * - deleteById
 *
 * 当前 queryUserById 工具只需要 selectById。
 */
public interface DemoUserMapper extends BaseMapper<DemoUserEntity> {
}
