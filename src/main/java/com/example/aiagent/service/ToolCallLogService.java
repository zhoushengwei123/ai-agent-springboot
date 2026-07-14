package com.example.aiagent.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.example.aiagent.dto.PageResponse;
import com.example.aiagent.dto.ToolCallLogResponse;
import com.example.aiagent.entity.ToolCallLogEntity;
import com.example.aiagent.mapper.ToolCallLogMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.util.Locale;

/**
 * 工具调用审计日志服务。
 *
 * 企业项目里不要只依赖 app.log 排查工具调用：
 * - app.log 适合看运行时错误。
 * - tool_call_log 适合按会话、工具、状态、耗时做结构化查询和审计。
 *
 * 这个 Service 的方法内部会吞掉日志写入异常。
 * 原因：审计日志是辅助能力，不能因为日志表偶发写入失败，影响用户本次正常问答。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ToolCallLogService {

    private static final String STATUS_SUCCESS = "SUCCESS";
    private static final String STATUS_FAILED = "FAILED";
    private static final long MAX_PAGE_SIZE = 100;

    private final ToolCallLogMapper toolCallLogMapper;

    /**
     * 分页查询工具调用审计日志。
     *
     * 这是后台管理类接口的常见写法：
     * 1. 先校验分页参数，防止一次查太多数据。
     * 2. 再按可选条件拼接查询条件。
     * 3. 最后把 Entity 转成 DTO 返回。
     */
    @Transactional(readOnly = true)
    public PageResponse<ToolCallLogResponse> pageToolCallLogs(long pageNo,
                                                              long pageSize,
                                                              String conversationId,
                                                              String toolName,
                                                              String status) {
        long safePageNo = normalizePageNo(pageNo);
        long safePageSize = normalizePageSize(pageSize);
        String normalizedStatus = normalizeStatus(status);

        LambdaQueryWrapper<ToolCallLogEntity> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(StringUtils.hasText(conversationId), ToolCallLogEntity::getConversationId, conversationId);
        wrapper.eq(StringUtils.hasText(toolName), ToolCallLogEntity::getToolName, toolName);
        wrapper.eq(StringUtils.hasText(normalizedStatus), ToolCallLogEntity::getStatus, normalizedStatus);
        wrapper.orderByDesc(ToolCallLogEntity::getId);

        Page<ToolCallLogEntity> page = toolCallLogMapper.selectPage(
                Page.of(safePageNo, safePageSize),
                wrapper
        );

        return new PageResponse<>(
                page.getCurrent(),
                page.getSize(),
                page.getTotal(),
                page.getRecords()
                        .stream()
                        .map(this::toResponse)
                        .toList()
        );
    }

    @Transactional
    public void recordSuccess(String conversationId,
                              String toolCallId,
                              String toolName,
                              String argumentsJson,
                              String resultJson,
                              long costMs) {
        try {
            ToolCallLogEntity logEntity = buildBaseLog(conversationId, toolCallId, toolName, argumentsJson, costMs);
            logEntity.setStatus(STATUS_SUCCESS);
            logEntity.setResultJson(resultJson);
            toolCallLogMapper.insert(logEntity);
        } catch (Exception exception) {
            log.warn("工具调用审计日志写入失败，不影响主流程 conversationId={}, toolName={}",
                    conversationId, toolName, exception);
        }
    }

    @Transactional
    public void recordFailed(String conversationId,
                             String toolCallId,
                             String toolName,
                             String argumentsJson,
                             String errorMessage,
                             long costMs) {
        try {
            ToolCallLogEntity logEntity = buildBaseLog(conversationId, toolCallId, toolName, argumentsJson, costMs);
            logEntity.setStatus(STATUS_FAILED);
            logEntity.setErrorMessage(errorMessage);
            toolCallLogMapper.insert(logEntity);
        } catch (Exception exception) {
            log.warn("工具调用审计日志写入失败，不影响主流程 conversationId={}, toolName={}",
                    conversationId, toolName, exception);
        }
    }

    private ToolCallLogEntity buildBaseLog(String conversationId,
                                           String toolCallId,
                                           String toolName,
                                           String argumentsJson,
                                           long costMs) {
        ToolCallLogEntity logEntity = new ToolCallLogEntity();
        logEntity.setConversationId(conversationId);
        logEntity.setToolCallId(toolCallId);
        logEntity.setToolName(toolName);
        logEntity.setArgumentsJson(argumentsJson);
        logEntity.setCostMs(costMs);
        logEntity.setCreatedAt(LocalDateTime.now());
        return logEntity;
    }

    private long normalizePageNo(long pageNo) {
        if (pageNo < 1) {
            return 1;
        }
        return pageNo;
    }

    private long normalizePageSize(long pageSize) {
        if (pageSize < 1) {
            return 10;
        }
        return Math.min(pageSize, MAX_PAGE_SIZE);
    }

    private String normalizeStatus(String status) {
        if (!StringUtils.hasText(status)) {
            return null;
        }

        String normalizedStatus = status.trim().toUpperCase(Locale.ROOT);
        if (!STATUS_SUCCESS.equals(normalizedStatus) && !STATUS_FAILED.equals(normalizedStatus)) {
            throw new IllegalStateException("status 只能是 SUCCESS 或 FAILED");
        }
        return normalizedStatus;
    }

    private ToolCallLogResponse toResponse(ToolCallLogEntity entity) {
        return new ToolCallLogResponse(
                entity.getId(),
                entity.getConversationId(),
                entity.getToolCallId(),
                entity.getToolName(),
                entity.getArgumentsJson(),
                entity.getResultJson(),
                entity.getStatus(),
                entity.getErrorMessage(),
                entity.getCostMs(),
                entity.getCreatedAt()
        );
    }
}
