package com.example.aiagent.customer.controller;

import com.example.aiagent.customer.dto.AddMessageRequest;
import com.example.aiagent.customer.dto.ConversationDetailResponse;
import com.example.aiagent.customer.dto.CreateConversationRequest;
import com.example.aiagent.customer.dto.CsConversationResponse;
import com.example.aiagent.customer.dto.CsCustomerResponse;
import com.example.aiagent.customer.dto.CsMessageResponse;
import com.example.aiagent.customer.dto.CsTenantResponse;
import com.example.aiagent.customer.dto.CsTicketResponse;
import com.example.aiagent.customer.service.CustomerFoundationService;
import com.example.aiagent.dto.PageResponse;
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

import java.util.List;

/**
 * 智能客服产品化基础域接口。
 *
 * <p>这个 Controller 负责阶段 1 的基础接口：租户、客户、会话、消息、工单。
 * 它不负责电商售后、工单分流、RAG 问答或 Workflow 办理；这些能力会在后续阶段复用本阶段的基础数据。
 * Controller 与 {@link CustomerFoundationService} 协作，自己只做 HTTP 参数接收和响应返回，业务规则放在 Service。</p>
 *
 * <p>为什么统一放在 {@code /api/v1/cs/foundation}：
 * 这是产品化 API 前缀，和旧学习接口 {@code /api/chat}、{@code /api/agent} 区分开。
 * 后续行业接口会继续使用 {@code /api/v1/cs/retail}、{@code /api/v1/cs/tickets} 等路径。</p>
 */
@RestController
@RequiredArgsConstructor
@RequestMapping(value = "/api/v1/cs/foundation", produces = MediaType.APPLICATION_JSON_VALUE + ";charset=UTF-8")
public class CustomerFoundationController {

    private final CustomerFoundationService customerFoundationService;

    /**
     * 查询启用租户列表。
     *
     * <p>Apifox 示例：
     * GET http://localhost:8081/api/v1/cs/foundation/tenants</p>
     *
     * <p>这个接口通常作为后续调试入口：先拿到 tenantId，再调用客户、会话、工单接口。
     * 它没有请求体，返回值里的 {@code id} 就是其它接口要传的 {@code tenantId}。</p>
     */
    @GetMapping("/tenants")
    public List<CsTenantResponse> listActiveTenants() {
        return customerFoundationService.listActiveTenants();
    }

    /**
     * 分页查询客户。
     *
     * <p>Apifox 示例：
     * GET http://localhost:8081/api/v1/cs/foundation/customers?tenantId=1&pageNo=1&pageSize=10&keyword=CUST</p>
     *
     * <p>参数说明：
     * tenantId 是强制租户边界；keyword 可按客户编号或客户名称模糊搜索。
     * 这里不允许不传 tenantId 查询全库，因为跨租户裸查是 SaaS 客服平台的高风险行为。</p>
     */
    @GetMapping("/customers")
    public PageResponse<CsCustomerResponse> pageCustomers(@RequestParam Long tenantId,
                                                          @RequestParam(defaultValue = "1") long pageNo,
                                                          @RequestParam(defaultValue = "20") long pageSize,
                                                          @RequestParam(required = false) String keyword) {
        return customerFoundationService.pageCustomers(tenantId, pageNo, pageSize, keyword);
    }

    /**
     * 分页查询会话。
     *
     * <p>Apifox 示例：
     * GET http://localhost:8081/api/v1/cs/foundation/conversations?tenantId=1&pageNo=1&pageSize=10&status=OPEN&riskLevel=HIGH</p>
     *
     * <p>status、riskLevel、currentIntent 都是可选过滤条件。
     * 阶段 1 只查询现有状态，不做自动识别；意图和风险识别会在后续阶段写入这些字段。</p>
     */
    @GetMapping("/conversations")
    public PageResponse<CsConversationResponse> pageConversations(@RequestParam Long tenantId,
                                                                  @RequestParam(defaultValue = "1") long pageNo,
                                                                  @RequestParam(defaultValue = "20") long pageSize,
                                                                  @RequestParam(required = false) String status,
                                                                  @RequestParam(required = false) String riskLevel,
                                                                  @RequestParam(required = false) String currentIntent) {
        return customerFoundationService.pageConversations(
                tenantId,
                pageNo,
                pageSize,
                status,
                riskLevel,
                currentIntent
        );
    }

    /**
     * 查询会话详情和最近消息。
     *
     * <p>Apifox 示例：
     * GET http://localhost:8081/api/v1/cs/foundation/conversations/1?tenantId=1&recentMessageLimit=20</p>
     *
     * <p>断点建议打在 {@code CustomerFoundationService#getConversationDetail}：
     * 重点看 tenantId 和 conversation.tenantId 是否一致，确认多租户边界没有被绕过。</p>
     */
    @GetMapping("/conversations/{conversationId}")
    public ConversationDetailResponse getConversationDetail(@RequestParam Long tenantId,
                                                            @PathVariable Long conversationId,
                                                            @RequestParam(required = false) Integer recentMessageLimit) {
        return customerFoundationService.getConversationDetail(
                tenantId,
                conversationId,
                recentMessageLimit
        );
    }

    /**
     * 创建客服会话并写入首条用户消息。
     *
     * <p>Apifox 示例：
     * POST http://localhost:8081/api/v1/cs/foundation/conversations</p>
     *
     * <pre>{@code
     * {
     *   "tenantId": 1,
     *   "customerId": 1,
     *   "channelType": "WEB",
     *   "firstMessage": "我想查询订单物流进度"
     * }
     * }</pre>
     *
     * <p>这个接口有两个副作用：插入 {@code cs_conversation}，插入首条 {@code cs_message}。
     * 阶段 1 不调用 LLM，所以响应只是会话创建结果，不会返回智能回复。</p>
     */
    @PostMapping(value = "/conversations", consumes = MediaType.APPLICATION_JSON_VALUE)
    public CsConversationResponse createConversation(@Valid @RequestBody CreateConversationRequest request) {
        return customerFoundationService.createConversation(request);
    }

    /**
     * 给已有会话追加消息。
     *
     * <p>Apifox 示例：
     * POST http://localhost:8081/api/v1/cs/foundation/messages</p>
     *
     * <pre>{@code
     * {
     *   "tenantId": 1,
     *   "conversationId": 1,
     *   "senderType": "CUSTOMER",
     *   "senderId": 1,
     *   "contentText": "我还想补充一下，物流已经三天没更新了"
     * }
     * }</pre>
     *
     * <p>这个接口会同步更新会话 {@code lastMessageAt}，用于客服工作台按最近消息排序。</p>
     */
    @PostMapping(value = "/messages", consumes = MediaType.APPLICATION_JSON_VALUE)
    public CsMessageResponse addMessage(@Valid @RequestBody AddMessageRequest request) {
        return customerFoundationService.addMessage(request);
    }

    /**
     * 分页查询工单。
     *
     * <p>Apifox 示例：
     * GET http://localhost:8081/api/v1/cs/foundation/tickets?tenantId=1&pageNo=1&pageSize=10&status=OPEN&riskLevel=HIGH</p>
     *
     * <p>阶段 1 只做工单只读查询，目的是验证 3000 条种子工单和多租户过滤。
     * 工单创建、自动分流、SLA 推进会在后续阶段单独实现。</p>
     */
    @GetMapping("/tickets")
    public PageResponse<CsTicketResponse> pageTickets(@RequestParam Long tenantId,
                                                      @RequestParam(defaultValue = "1") long pageNo,
                                                      @RequestParam(defaultValue = "20") long pageSize,
                                                      @RequestParam(required = false) String status,
                                                      @RequestParam(required = false) String ticketType,
                                                      @RequestParam(required = false) String riskLevel) {
        return customerFoundationService.pageTickets(
                tenantId,
                pageNo,
                pageSize,
                status,
                ticketType,
                riskLevel
        );
    }
}
