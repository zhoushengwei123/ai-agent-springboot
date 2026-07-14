package com.example.aiagent.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.example.aiagent.entity.PendingActionEntity;

/**
 * 待确认动作表 Mapper。
 *
 * ============ 为什么这个接口是空的 ============
 *
 * 因为继承了 MyBatis-Plus 的 BaseMapper<PendingActionEntity>，
 * 它已经自动提供了以下常用方法：
 *
 *   insert(entity)                  插入一条记录
 *   deleteById(id)                  根据 ID 删除
 *   updateById(entity)              根据 ID 更新
 *   selectById(id)                  根据 ID 查询
 *   selectList(wrapper)             条件查询列表
 *   selectPage(page, wrapper)       分页查询
 *
 * 当前业务只需要 insert、updateById、selectById，所以不需要额外写任何方法。
 *
 * 如果以后需要复杂查询（比如"查询某个会话下所有 PENDING 状态的动作"），
 * 可以在这里加 default 方法，或者用 MyBatis XML 映射文件。
 *
 * ============ BaseMapper 的泛型参数 ============
 *
 * BaseMapper<PendingActionEntity> 告诉 MyBatis-Plus：
 * - 这个 Mapper 操作的实体类是 PendingActionEntity。
 * - 实体类上的 @TableName("pending_action") 告诉它对应的表名。
 * - 字段名通过 MyBatis-Plus 的驼峰转下划线映射到列名。
 *   例如 conversationId → conversation_id。
 *
 * ============ Spring 是怎么发现这个 Mapper 的 ============
 *
 * 在 MybatisPlusConfig 里用了 @MapperScan("com.example.aiagent.mapper")，
 * Spring 启动时会扫描这个包下所有接口，自动为它们生成实现类并注册为 Bean。
 * 所以 PendingActionService 里可以直接 @RequiredArgsConstructor 注入。
 */
public interface PendingActionMapper extends BaseMapper<PendingActionEntity> {
}
