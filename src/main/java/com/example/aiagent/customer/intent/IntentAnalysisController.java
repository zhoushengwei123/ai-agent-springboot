package com.example.aiagent.customer.intent;

import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 意图识别与路由调试接口。
 *
 * <p>这个 Controller 负责阶段 2 的外部入口：
 * 一个接口用于直接分析文本，一个接口用于分析已入库消息并写回数据库。
 * 它不负责会话创建、不负责消息追加、不负责工单分配；这些由基础域和后续工单阶段负责。</p>
 *
 * <p>为什么独立放在 {@code /api/v1/cs/intent}：
 * 意图识别是后续电商售后、投诉升级、预约、保险、SaaS 排障的统一前置步骤。
 * 单独暴露调试接口，便于 Apifox 直接验证分类效果，而不用每次都走完整会话链路。</p>
 */
@RestController
@RequiredArgsConstructor
@RequestMapping(value = "/api/v1/cs/intent", produces = MediaType.APPLICATION_JSON_VALUE + ";charset=UTF-8")
public class IntentAnalysisController {

    private final IntentAnalysisService intentAnalysisService;

    /**
     * 直接分析一段文本，不写数据库。
     *
     * <p>Apifox 示例：
     * POST http://localhost:8081/api/v1/cs/intent/analyze-text</p>
     *
     * <pre>{@code
     * {
     *   "tenantId": 1,
     *   "messageText": "物流三天没更新了，再不处理我就投诉到 12315"
     * }
     * }</pre>
     *
     * <p>这个接口适合先验证规则效果，确认关键词、风险、路由建议是否符合预期。</p>
     */
    @PostMapping(value = "/analyze-text", consumes = MediaType.APPLICATION_JSON_VALUE)
    public IntentAnalysisResponse analyzeText(@Valid @RequestBody IntentAnalysisRequest request) {
        // 第 1 步：从请求 DTO 中取出租户 ID。
        // request 是 Spring 根据 HTTP body 反序列化出来的对象；
        // @Valid 已经保证 tenantId 不为空，所以这里可以直接读取。
        Long tenantId = request.tenantId();

        // 第 2 步：从请求 DTO 中取出待分析文本。
        // messageText 是用户原始表达，例如“物流三天没更新了，再不处理我就投诉到 12315”；
        // 后续 Service 会把它交给 IntentRouter 做规则优先 + LLM 补充的双路识别，
        // 不在 Controller 里写任何分类逻辑。
        String messageText = request.messageText();

        // 第 3 步：调用意图分析 Service。
        // analyzeText 只做“文本 -> 分类结果”，不会写 cs_message / cs_conversation / cs_ticket；
        // 这样 Apifox 可以先单独验证规则效果，不需要先造会话和消息数据。
        IntentAnalysisResponse response = intentAnalysisService.analyzeText(tenantId, messageText);

        // 第 4 步：把 Service 返回的结果直接作为 HTTP JSON 响应。
        // response 中包含 intentCode、businessType、sentiment、riskLevel、routeTarget、matchedKeywords 等字段；
        // 这些字段正好对应阶段 2 的核心概念，前端和 Apifox 都可以直接观察。
        return response;
    }

    /**
     * 分析已入库消息，并把结果写回消息、会话和关联工单。
     *
     * <p>Apifox 示例：
     * POST http://localhost:8081/api/v1/cs/intent/analyze-message</p>
     *
     * <pre>{@code
     * {
     *   "tenantId": 1,
     *   "messageId": 7002
     * }
     * }</pre>
     *
     * <p>断点建议打在 {@code IntentAnalysisService#analyzeMessageAndPersist}：
     * 重点观察 message.intentCode、conversation.currentIntent、conversation.riskLevel 是否被写回。</p>
     */
    @PostMapping(value = "/analyze-message", consumes = MediaType.APPLICATION_JSON_VALUE)
    public AnalyzeMessageResponse analyzeMessage(@Valid @RequestBody AnalyzeMessageRequest request) {
        // 第 1 步：从请求 DTO 中取出租户 ID。
        // tenantId 是多租户边界，后续 Service 会用它校验 messageId 是否属于当前租户；
        // 不能只传 messageId，否则不同租户之间可能通过全局 ID 越权写回分析结果。
        Long tenantId = request.tenantId();

        // 第 2 步：从请求 DTO 中取出已入库消息 ID。
        // messageId 指向 cs_message.id；这个接口不是分析临时文本，而是对数据库中的真实消息补跑或重跑分析。
        Long messageId = request.messageId();

        // 第 3 步：调用 Service 执行“分析 + 写回”。
        // analyzeMessageAndPersist 会读取 cs_message，校验会话归属，然后写回：
        // cs_message.intent_code / risk_level / metadata，
        // cs_conversation.current_intent / sentiment / risk_level / metadata，
        // 如果存在未关闭工单，还会同步 cs_ticket。
        AnalyzeMessageResponse response = intentAnalysisService.analyzeMessageAndPersist(tenantId, messageId);

        // 第 4 步：返回写回后的分析结果。
        // response 会告诉调用方：分析的是哪个 messageId、属于哪个 conversationId、最终 result 是什么；
        // 这样调试时能确认数据库写回链路和接口响应是一致的。
        return response;
    }
}
