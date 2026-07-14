package com.example.aiagent.controller;

import com.example.aiagent.dto.PendingActionResponse;
import com.example.aiagent.entity.PendingActionEntity;
import com.example.aiagent.service.PendingActionService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

/**
 * 待确认动作 REST 接口。
 *
 * ============ 这个 Controller 在整条链路里的位置 ============
 *
 * 前半段（对话 + 拦截）：
 *   用户发消息 → ChatController → ToolCallingChatService → 识别到动作型工具 → 创建 pending_action → 返回确认提示
 *
 * 后半段（确认/取消）——就是这个 Controller：
 *   用户看到确认提示 → 调用本 Controller 的接口 → PendingActionService.confirm() 或 cancel()
 *
 * ============ 为什么用独立的 Controller 而不是放在 ChatController 里 ============
 *
 * 1. 职责分离：ChatController 管"对话"，PendingActionController 管"确认/取消"。
 * 2. URL 语义清晰：/api/pending-actions/{id}/confirm 比 /api/chat/confirm-action 更 RESTful。
 * 3. 后续扩展方便：比如加一个"查询某个会话的所有待确认动作"接口，放在这里更自然。
 *
 * ============ 三个接口 ============
 *
 * GET  /api/pending-actions/{id}         查询详情
 * POST /api/pending-actions/{id}/confirm  确认执行
 * POST /api/pending-actions/{id}/cancel   取消执行
 */
@RestController
@RequestMapping("/api/pending-actions")
@RequiredArgsConstructor
public class PendingActionController {

    private final PendingActionService pendingActionService;

    /**
     * 查询待确认动作详情。
     *
     * 用户在看到确认提示后，可以随时查看这条待确认动作的完整信息：
     * - 什么工具
     * - 什么参数
     * - 当前状态
     * - 什么时候创建的
     *
     * Apifox 测试：
     *   GET http://localhost:8081/api/pending-actions/1
     *
     * @param id 待确认动作的 ID，从 URL 路径中获取
     * @return 200 + PendingActionResponse JSON
     */
    @GetMapping(value = "/{id}", produces = MediaType.APPLICATION_JSON_VALUE + ";charset=UTF-8")
    public ResponseEntity<PendingActionResponse> getById(@PathVariable Long id) {
        // 调用 Service 查询，如果 id 不存在，Service 会抛 IllegalArgumentException，
        // GlobalExceptionHandler 会把它转成 400 Bad Request。
        PendingActionEntity entity = pendingActionService.getById(id);

        // Entity → DTO 转换。
        // 为什么不直接返回 Entity：
        // 1. Entity 的字段结构可能随数据库变化，直接暴露给前端会导致耦合。
        // 2. DTO 可以控制返回哪些字段，比如以后不想返回 argumentsJson 就可以在 DTO 里删掉。
        return ResponseEntity.ok(toResponse(entity));
    }

    /**
     * 确认执行待确认动作。
     *
     * 调用后后端会真正执行工具，并返回执行结果。
     *
     * Apifox 测试：
     *   POST http://localhost:8081/api/pending-actions/1/confirm
     *   无需 Request Body。
     *
     * 返回示例（执行成功）：
     *   {
     *     "id": 1,
     *     "status": "EXECUTED",
     *     "resultJson": "{\"sent\":true,\"simulation\":true,...}",
     *     "confirmedAt": "2026-06-11T10:30:00",
     *     "executedAt": "2026-06-11T10:30:01"
     *   }
     *
     * 返回示例（执行失败）：
     *   {
     *     "id": 1,
     *     "status": "FAILED",
     *     "errorMessage": "通知渠道不可用",
     *     "confirmedAt": "2026-06-11T10:30:00",
     *     "executedAt": "2026-06-11T10:30:01"
     *   }
     *
     * 返回示例（重复确认）：
     *   400 Bad Request
     *   "当前状态为 EXECUTED，只有 PENDING 状态才能确认"
     *
     * @param id 待确认动作的 ID
     * @return 200 + 更新后的 PendingActionResponse
     */
    @PostMapping(value = "/{id}/confirm",
                 produces = MediaType.APPLICATION_JSON_VALUE + ";charset=UTF-8")
    public ResponseEntity<PendingActionResponse> confirm(@PathVariable Long id) {
        PendingActionEntity entity = pendingActionService.confirm(id);
        return ResponseEntity.ok(toResponse(entity));
    }

    /**
     * 取消待确认动作。
     *
     * 取消后不会执行工具。状态变为 CANCELLED。
     *
     * Apifox 测试：
     *   POST http://localhost:8081/api/pending-actions/1/cancel
     *   无需 Request Body。
     *
     * 返回示例：
     *   {
     *     "id": 1,
     *     "status": "CANCELLED",
     *     "cancelledAt": "2026-06-11T10:35:00"
     *   }
     *
     * @param id 待确认动作的 ID
     * @return 200 + 更新后的 PendingActionResponse
     */
    @PostMapping(value = "/{id}/cancel",
                 produces = MediaType.APPLICATION_JSON_VALUE + ";charset=UTF-8")
    public ResponseEntity<PendingActionResponse> cancel(@PathVariable Long id) {
        PendingActionEntity entity = pendingActionService.cancel(id);
        return ResponseEntity.ok(toResponse(entity));
    }

    /**
     * Entity → DTO 转换方法。
     *
     * 为什么用 private 方法而不是用 MapStruct / BeanUtils.copy：
     * 1. 字段一一对应，手写转换更直观。
     * 2. 学习阶段不想引入额外依赖。
     * 3. 以后如果字段有差异（比如 DTO 不想暴露某个字段），手写更容易控制。
     */
    private PendingActionResponse toResponse(PendingActionEntity entity) {
        return new PendingActionResponse(
                entity.getId(),
                entity.getConversationId(),
                entity.getToolCallId(),
                entity.getToolName(),
                entity.getArgumentsJson(),
                entity.getStatus(),
                entity.getConfirmMessage(),
                entity.getResultJson(),
                entity.getErrorMessage(),
                entity.getConfirmedAt(),
                entity.getCancelledAt(),
                entity.getExecutedAt(),
                entity.getCreatedAt(),
                entity.getAgentRunId()
        );
    }
}
