package com.example.aiagent.controller;

import com.example.aiagent.dto.AgentRequest;
import com.example.aiagent.dto.AgentResponse;
import com.example.aiagent.dto.AgentRunResponse;
import com.example.aiagent.entity.AgentRunEntity;
import com.example.aiagent.service.AgentRunService;
import com.example.aiagent.service.ReActAgentService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Agent 接口层（第六阶段步骤 1 + 步骤 2）。
 *
 * 职责：
 *   1. 接收 HTTP 请求
 *   2. 把请求参数交给 ReActAgentService / AgentRunService
 *   3. 把 Service 返回结果返回给调用方
 *
 * 三个接口：
 *   POST /api/agent/chat              发起 Agent 任务（步骤 1）
 *   GET  /api/agent/runs/{id}         查询 agent_run 状态（步骤 2）
 *   POST /api/agent/runs/{id}/resume  手动恢复 run（步骤 2，通常 confirm 会自动触发）
 */
@RestController
@RequestMapping("/api/agent")
@RequiredArgsConstructor
public class AgentController {

    private final ReActAgentService reactAgentService;
    private final AgentRunService agentRunService;

    /**
     * Agent 聊天接口：让模型通过多步工具调用完成复杂任务。
     *
     * 请求地址：
     *   POST http://localhost:8081/api/agent/chat
     *
     * 适用场景（和 /api/chat/tools 的区别）：
     *   /api/chat/tools  只能单步工具调用（最多两轮模型请求）
     *   /api/agent/chat  支持多步循环，能处理"查信息 → 判断 → 再调工具"这类任务
     *
     * 请求体示例：
     *   {
     *     "conversationId": "可选，第一次不传",
     *     "message": "查一下用户 1 的资料"
     *   }
     *
     * @param request 经过 @Valid 校验的请求体
     * @return AgentResponse，含最终回答和完整 trace
     */
    @PostMapping(value = "/chat", produces = MediaType.APPLICATION_JSON_VALUE + ";charset=UTF-8")
    public AgentResponse chat(@Valid @RequestBody AgentRequest request) {
        return reactAgentService.chat(request.conversationId(), request.message());
    }

    /**
     * ★ 步骤 2 新增：查询 agent_run 详情。
     *
     * 请求地址：
     *   GET http://localhost:8081/api/agent/runs/{id}
     *
     * 用途：
     *   - 前端轮询 run 状态（BLOCKED_ON_CONFIRM → DONE 流转）
     *   - 调试：查看某个 run 跑到哪一步了
     *   - 兜底：confirm 触发的恢复失败时手动查看
     *
     * 返回示例：
     *   {
     *     "id": 1,
     *     "conversationId": "...",
     *     "status": "DONE",
     *     "iterationOffset": 0,
     *     "finalAnswer": "用户 1 是张三...",
     *     "createdAt": "...",
     *     "updatedAt": "..."
     *   }
     */
    @GetMapping(value = "/runs/{id}", produces = MediaType.APPLICATION_JSON_VALUE + ";charset=UTF-8")
    public AgentRunResponse getRun(@PathVariable Long id) {
        AgentRunEntity entity = agentRunService.getById(id);
        return new AgentRunResponse(
                entity.getId(),
                entity.getConversationId(),
                entity.getStatus(),
                entity.getIterationOffset(),
                entity.getFinalAnswer(),
                entity.getErrorMessage(),
                entity.getCreatedAt(),
                entity.getUpdatedAt()
        );
    }

    /**
     * ★ 步骤 2 新增：手动恢复 agent_run。
     *
     * 请求地址：
     *   POST http://localhost:8081/api/agent/runs/{id}/resume
     *
     * 何时用：
     *   通常 confirm 会自动触发恢复，不需要手动调本接口。
     *   本接口主要用于：
     *     1. 调试：手动重试恢复
     *     2. 兜底：confirm 触发的恢复失败时手动重试
     *
     * 注意：只有 BLOCKED_ON_CONFIRM 状态的 run 才能恢复，否则抛异常。
     *
     * @return 恢复后的最新 run 状态
     */
    @PostMapping(value = "/runs/{id}/resume", produces = MediaType.APPLICATION_JSON_VALUE + ";charset=UTF-8")
    public AgentRunResponse resume(@PathVariable Long id) {
        reactAgentService.resume(id);
        // 恢复后再查一次，返回最新状态
        AgentRunEntity entity = agentRunService.getById(id);
        return new AgentRunResponse(
                entity.getId(),
                entity.getConversationId(),
                entity.getStatus(),
                entity.getIterationOffset(),
                entity.getFinalAnswer(),
                entity.getErrorMessage(),
                entity.getCreatedAt(),
                entity.getUpdatedAt()
        );
    }
}
