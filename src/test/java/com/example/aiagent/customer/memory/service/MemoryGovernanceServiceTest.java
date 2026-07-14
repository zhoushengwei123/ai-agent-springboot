package com.example.aiagent.customer.memory.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.example.aiagent.customer.memory.entity.CsCustomerMemoryEventEntity;
import com.example.aiagent.customer.memory.mapper.CsCustomerMemoryEventMapper;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link MemoryGovernanceService} 自动化回归测试（阶段 J）。
 *
 * <p>治理服务的风险点不是算法复杂，而是“删错范围”。所以本测试重点固定 LambdaQueryWrapper
 * 的关键隔离条件：tenant/customer/PII/过期时间。只要未来重构误删这些条件，SQL 片段断言会失败。</p>
 */
@SuppressWarnings({"unchecked", "rawtypes"})
class MemoryGovernanceServiceTest {

    private CsCustomerMemoryEventMapper eventMapper;
    private MemoryGovernanceService service;

    @BeforeEach
    void setUp() {
        // MyBatis-Plus 的 LambdaQueryWrapper 会把 Entity getter 解析成真实列名。
        // 在 Spring/MyBatis 容器里这一步由 Mapper 初始化完成；纯 Mockito 单测没有容器，
        // 因此这里手动初始化 TableInfo 缓存，后续 getSqlSegment() 才能稳定断言列名。
        TableInfoHelper.initTableInfo(
                new MapperBuilderAssistant(new MybatisConfiguration(), ""),
                CsCustomerMemoryEventEntity.class);
        eventMapper = mock(CsCustomerMemoryEventMapper.class);
        service = new MemoryGovernanceService(eventMapper);
    }

    @Test
    @DisplayName("archiveOldMemories：只归档低 importance 且长期未访问的候选")
    void archiveOldMemoriesShouldArchiveOnlyStaleLowImportanceCandidates() {
        CsCustomerMemoryEventEntity stale = event(101L, new BigDecimal("0.2000"));
        when(eventMapper.selectList(any())).thenReturn(List.of(stale));

        int count = service.archiveOldMemories(1L);

        assertThat(count).isEqualTo(1);
        assertThat(stale.getArchivedAt()).isNotNull();
        assertThat(stale.getUpdatedAt()).isNotNull();

        ArgumentCaptor<LambdaQueryWrapper<CsCustomerMemoryEventEntity>> queryCaptor =
                ArgumentCaptor.forClass(LambdaQueryWrapper.class);
        verify(eventMapper).selectList(queryCaptor.capture());
        String sqlSegment = queryCaptor.getValue().getSqlSegment();
        assertThat(sqlSegment)
                .contains("tenant_id")
                .contains("importance")
                .contains("archived_at")
                .contains("last_accessed_at");
        verify(eventMapper).updateById(stale);
    }

    @Test
    @DisplayName("deleteCustomerMemories：物理删除必须同时限定 tenantId 和 customerId")
    void deleteCustomerMemoriesShouldFilterByTenantAndCustomer() {
        when(eventMapper.delete(any())).thenReturn(3);

        int count = service.deleteCustomerMemories(1L, 4996L);

        assertThat(count).isEqualTo(3);
        ArgumentCaptor<LambdaQueryWrapper<CsCustomerMemoryEventEntity>> queryCaptor =
                ArgumentCaptor.forClass(LambdaQueryWrapper.class);
        verify(eventMapper).delete(queryCaptor.capture());
        assertThat(queryCaptor.getValue().getSqlSegment())
                .contains("tenant_id")
                .contains("customer_id");
    }

    @Test
    @DisplayName("purgeExpiredHighPii：只删除当前租户已过期 HIGH PII")
    void purgeExpiredHighPiiShouldFilterByTenantPiiLevelAndExpiresAt() {
        when(eventMapper.delete(any())).thenReturn(2);

        int count = service.purgeExpiredHighPii(1L);

        assertThat(count).isEqualTo(2);
        ArgumentCaptor<LambdaQueryWrapper<CsCustomerMemoryEventEntity>> queryCaptor =
                ArgumentCaptor.forClass(LambdaQueryWrapper.class);
        verify(eventMapper).delete(queryCaptor.capture());
        assertThat(queryCaptor.getValue().getSqlSegment())
                .contains("tenant_id")
                .contains("pii_level")
                .contains("expires_at");
    }

    private CsCustomerMemoryEventEntity event(Long id, BigDecimal importance) {
        CsCustomerMemoryEventEntity event = new CsCustomerMemoryEventEntity();
        event.setId(id);
        event.setTenantId(1L);
        event.setCustomerId(4996L);
        event.setImportance(importance);
        event.setCreatedAt(LocalDateTime.now().minusDays(300));
        return event;
    }
}
