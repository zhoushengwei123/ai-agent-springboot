package com.example.aiagent.customer.ticket.controller;

import com.example.aiagent.customer.ticket.dto.TicketBatchRouteRequest;
import com.example.aiagent.customer.ticket.dto.TicketBatchRouteResponse;
import com.example.aiagent.customer.ticket.dto.TicketDetailResponse;
import com.example.aiagent.customer.ticket.dto.TicketRouteRequest;
import com.example.aiagent.customer.ticket.dto.TicketRouteResponse;
import com.example.aiagent.customer.ticket.service.TicketRoutingService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 阶段 5 工单自动分流 HTTP 入口。
 *
 * <p>这个 Controller 负责暴露工单自动分流调试接口：
 * 单个工单分流、批量 OPEN 工单分流、工单详情查询。
 * 它不直接操作 Mapper，不写分流规则，也不计算 SLA；这些都由 {@link TicketRoutingService} 完成。</p>
 *
 * <p>为什么接口使用 {@code /api/v1/cs/tickets}：
 * 阶段 1 的 {@code /foundation/tickets} 只是基础只读查询；
 * 阶段 5 开始，工单成为可处理、可分配、可审计的业务对象，因此使用独立 tickets 前缀。</p>
 */
@RestController
@RequiredArgsConstructor
@RequestMapping(value = "/api/v1/cs/tickets", produces = MediaType.APPLICATION_JSON_VALUE + ";charset=UTF-8")
public class TicketRoutingController {

    private final TicketRoutingService ticketRoutingService;

    /**
     * 自动分流单个工单。
     *
     * <p>接口：http://localhost:18081/api/v1/cs/tickets/route</p>
     *
     * <p>body：</p>
     *
     * <pre>{@code
     * {
     *   "tenantId": 1,
     *   "ticketId": 3001,
     *   "forceReroute": false,
     *   "operatorId": null
     * }
     * }</pre>
     *
     * <p>这个接口会真实更新工单主表，并写入分配历史、事件流、SLA 和分流日志。</p>
     */
    @PostMapping(value = "/route", consumes = MediaType.APPLICATION_JSON_VALUE)
    public TicketRouteResponse routeTicket(@Valid @RequestBody TicketRouteRequest request) {
        // 第 1 步：接收并校验 HTTP body。
        // @Valid 会确保 tenantId 和 ticketId 不为空；forceReroute/operatorId 是可选调试参数。
        TicketRouteRequest command = request;

        // 第 2 步：调用分流服务。
        // Service 会按固定顺序完成规则匹配、队列选择、客服选择、主表更新和审计表落库。
        TicketRouteResponse response = ticketRoutingService.routeTicket(command);

        // 第 3 步：返回分流结果。
        // response 里能看到 routingStatus、matchedRuleCode、queueCode、agentId、SLA 截止时间和 trace。
        return response;
    }

    /**
     * 批量分流 OPEN 工单。
     *
     * <p>接口：http://localhost:18081/api/v1/cs/tickets/route-open</p>
     *
     * <p>body：</p>
     *
     * <pre>{@code
     * {
     *   "tenantId": 1,
     *   "status": "OPEN",
     *   "limit": 10,
     *   "operatorId": null
     * }
     * }</pre>
     *
     * <p>这个接口适合模拟后续定时任务：扫描 OPEN 工单并自动分配到队列和客服。</p>
     */
    @PostMapping(value = "/route-open", consumes = MediaType.APPLICATION_JSON_VALUE)
    public TicketBatchRouteResponse routeOpenTickets(@Valid @RequestBody TicketBatchRouteRequest request) {
        // 第 1 步：接收批量任务请求。
        // limit 会在 Service 中做上限保护，避免一次批量处理过多工单。
        TicketBatchRouteRequest command = request;

        // 第 2 步：执行批量分流。
        // Service 内部逐条调用单工单分流逻辑，保证单条和批量的业务规则完全一致。
        TicketBatchRouteResponse response = ticketRoutingService.routeOpenTickets(command);

        // 第 3 步：返回批量统计。
        // response 中的 routedCount/skippedCount/failedCount 可以直接作为验收指标。
        return response;
    }

    /**
     * 查询工单详情。
     *
     * <p>接口：http://localhost:18081/api/v1/cs/tickets/3001?tenantId=1</p>
     *
     * <p>body：无</p>
     *
     * <p>这个接口用于验证阶段 5 是否真正写入了 assignment、event、sla，而不是只改了 cs_ticket。</p>
     */
    @GetMapping("/{ticketId}")
    public TicketDetailResponse getTicketDetail(@RequestParam Long tenantId,
                                                @PathVariable Long ticketId) {
        // 第 1 步：读取 query 参数 tenantId。
        // tenantId 是多租户隔离条件；Service 会校验工单必须属于当前租户。
        Long currentTenantId = tenantId;

        // 第 2 步：读取 path 参数 ticketId。
        // ticketId 是工单主键，只能和 tenantId 一起使用，不能单独裸查。
        Long currentTicketId = ticketId;

        // 第 3 步：查询工单聚合详情。
        // 返回主表、分配历史、事件流、SLA，适合 Apifox 和断点调试。
        TicketDetailResponse response = ticketRoutingService.getTicketDetail(currentTenantId, currentTicketId);

        // 第 4 步：返回详情响应。
        return response;
    }
}
