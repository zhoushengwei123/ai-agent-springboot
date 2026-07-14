package com.example.aiagent.controller;

import com.example.aiagent.dto.PageResponse;
import com.example.aiagent.dto.ToolCallLogResponse;
import com.example.aiagent.service.ToolCallLogService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 工具调用审计日志查询接口。
 *
 * 这是典型的企业后台列表接口：
 * - 支持分页。
 * - 支持按 conversationId / toolName / status 过滤。
 * - 返回 DTO，不直接返回数据库 Entity。
 */
@RestController
@RequestMapping("/api/tool-call-logs")
@RequiredArgsConstructor
public class ToolCallLogController {

    private final ToolCallLogService toolCallLogService;

    /**
     * 分页查询工具调用审计日志。
     *
     * Apifox 示例：
     *
     * GET http://localhost:8081/api/tool-call-logs?pageNo=1&pageSize=10&toolName=queryUserById&status=SUCCESS
     *
     * 参数说明：
     * - pageNo：第几页，从 1 开始。
     * - pageSize：每页多少条，当前最大限制为 100。
     * - conversationId：可选，按会话 ID 查询。
     * - toolName：可选，按工具名查询。
     * - status：可选，SUCCESS 或 FAILED。
     */
    @GetMapping(produces = MediaType.APPLICATION_JSON_VALUE + ";charset=UTF-8")
    public PageResponse<ToolCallLogResponse> pageToolCallLogs(
            @RequestParam(defaultValue = "1") long pageNo,
            @RequestParam(defaultValue = "10") long pageSize,
            @RequestParam(required = false) String conversationId,
            @RequestParam(required = false) String toolName,
            @RequestParam(required = false) String status
    ) {
        return toolCallLogService.pageToolCallLogs(
                pageNo,
                pageSize,
                conversationId,
                toolName,
                status
        );
    }
}
