package com.example.aiagent.customer.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.example.aiagent.customer.dto.AddMessageRequest;
import com.example.aiagent.customer.dto.ConversationDetailResponse;
import com.example.aiagent.customer.dto.CreateConversationRequest;
import com.example.aiagent.customer.dto.CsConversationResponse;
import com.example.aiagent.customer.dto.CsCustomerResponse;
import com.example.aiagent.customer.dto.CsMessageResponse;
import com.example.aiagent.customer.dto.CsTenantResponse;
import com.example.aiagent.customer.dto.CsTicketResponse;
import com.example.aiagent.customer.entity.CsConversationEntity;
import com.example.aiagent.customer.entity.CsCustomerEntity;
import com.example.aiagent.customer.entity.CsMessageEntity;
import com.example.aiagent.customer.entity.CsTenantEntity;
import com.example.aiagent.customer.entity.CsTicketEntity;
import com.example.aiagent.customer.intent.IntentAnalysisService;
import com.example.aiagent.customer.mapper.CsConversationMapper;
import com.example.aiagent.customer.mapper.CsCustomerMapper;
import com.example.aiagent.customer.mapper.CsMessageMapper;
import com.example.aiagent.customer.mapper.CsTenantMapper;
import com.example.aiagent.customer.mapper.CsTicketMapper;
import com.example.aiagent.dto.PageResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;

/**
 * 客服平台基础域 Service。
 *
 * <p>这个类负责阶段 1 的“客户 + 会话 + 消息 + 工单”基础闭环：
 * 查询租户、分页查询客户、分页查询会话、查看会话详情、创建会话、追加消息、分页查询工单。
 * 它不负责调用大模型、不负责工单自动分流，也不负责行业 Workflow。
 * 阶段 2 开始，它会在客户消息入库后协作调用 {@link IntentAnalysisService} 写回意图、情绪和风险；
 * 但具体分类规则仍由 intent 子包负责，避免基础域 Service 变成策略大杂烩。</p>
 *
 * <p>协作关系：
 * {@code CsTenantMapper} / {@code CsCustomerMapper} / {@code CsConversationMapper} /
 * {@code CsMessageMapper} / {@code CsTicketMapper} 负责数据库访问；
 * Controller 负责 HTTP 参数接收；本 Service 负责业务校验、租户边界和事务。</p>
 *
 * <p>为什么不直接把 BaseMapper 暴露给 Controller：
 * 生产代码必须把多租户条件、分页上限、状态默认值、会话编号生成这些规则集中在 Service。
 * 如果 Controller 到处直接拼 Mapper 查询，很容易漏掉 {@code tenantId}，造成跨租户数据泄漏。</p>
 */
@Service
@RequiredArgsConstructor
public class CustomerFoundationService {

    private static final long DEFAULT_PAGE_SIZE = 20;
    private static final long MAX_PAGE_SIZE = 100;
    private static final int DEFAULT_RECENT_MESSAGE_LIMIT = 20;
    private static final int MAX_RECENT_MESSAGE_LIMIT = 100;
    private static final String STATUS_ACTIVE = "ACTIVE";
    private static final String CONVERSATION_STATUS_OPEN = "OPEN";
    private static final String DEFAULT_SENTIMENT = "NEUTRAL";
    private static final String DEFAULT_RISK_LEVEL = "NONE";
    private static final String MESSAGE_TYPE_TEXT = "TEXT";
    private static final String SENDER_TYPE_CUSTOMER = "CUSTOMER";
    private static final String EMPTY_JSON = "{}";
    private static final DateTimeFormatter CONVERSATION_NO_TIME_FORMAT =
            DateTimeFormatter.ofPattern("yyyyMMddHHmmssSSS");

    private final CsTenantMapper tenantMapper;
    private final CsCustomerMapper customerMapper;
    private final CsConversationMapper conversationMapper;
    private final CsMessageMapper messageMapper;
    private final CsTicketMapper ticketMapper;
    private final IntentAnalysisService intentAnalysisService;

    /**
     * 查询所有启用租户。
     *
     * <p>调用时机：Apifox 或前端进入客服平台调试页时，先调用这个接口拿到可用租户。
     * 参数：无。
     * 返回值：启用租户列表。
     * 副作用：无，只读查询。</p>
     */
    @Transactional(readOnly = true)
    public List<CsTenantResponse> listActiveTenants() {
        LambdaQueryWrapper<CsTenantEntity> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(CsTenantEntity::getTenantStatus, STATUS_ACTIVE);
        wrapper.orderByAsc(CsTenantEntity::getId);

        return tenantMapper.selectList(wrapper)
                .stream()
                .map(this::toTenantResponse)
                .toList();
    }

    /**
     * 按租户分页查询客户。
     *
     * <p>调用时机：客服选择租户后，用这个接口查客户列表或按客户编号/名称搜索。
     * tenantId 表示所属租户；pageNo/pageSize 表示分页；keyword 可匹配 customerNo/customerName。
     * 返回值是分页客户 DTO。
     * 副作用：无，只读查询。</p>
     */
    @Transactional(readOnly = true)
    public PageResponse<CsCustomerResponse> pageCustomers(Long tenantId,
                                                          long pageNo,
                                                          long pageSize,
                                                          String keyword) {
        requireTenantExists(tenantId);

        LambdaQueryWrapper<CsCustomerEntity> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(CsCustomerEntity::getTenantId, tenantId);
        wrapper.and(StringUtils.hasText(keyword), nested -> nested
                .like(CsCustomerEntity::getCustomerNo, keyword)
                .or()
                .like(CsCustomerEntity::getCustomerName, keyword));
        wrapper.orderByDesc(CsCustomerEntity::getId);

        Page<CsCustomerEntity> page = customerMapper.selectPage(
                Page.of(normalizePageNo(pageNo), normalizePageSize(pageSize)),
                wrapper
        );

        return new PageResponse<>(
                page.getCurrent(),
                page.getSize(),
                page.getTotal(),
                page.getRecords().stream().map(this::toCustomerResponse).toList()
        );
    }

    /**
     * 按租户分页查询客服会话。
     *
     * <p>调用时机：客服工作台打开会话列表时调用。
     * tenantId 是租户边界；status/riskLevel/currentIntent 是可选筛选条件。
     * 返回值是分页会话 DTO。
     * 副作用：无，只读查询。</p>
     */
    @Transactional(readOnly = true)
    public PageResponse<CsConversationResponse> pageConversations(Long tenantId,
                                                                  long pageNo,
                                                                  long pageSize,
                                                                  String status,
                                                                  String riskLevel,
                                                                  String currentIntent) {
        requireTenantExists(tenantId);

        LambdaQueryWrapper<CsConversationEntity> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(CsConversationEntity::getTenantId, tenantId);
        wrapper.eq(StringUtils.hasText(status), CsConversationEntity::getConversationStatus, normalizeUpper(status));
        wrapper.eq(StringUtils.hasText(riskLevel), CsConversationEntity::getRiskLevel, normalizeUpper(riskLevel));
        wrapper.eq(StringUtils.hasText(currentIntent), CsConversationEntity::getCurrentIntent, currentIntent);
        wrapper.orderByDesc(CsConversationEntity::getLastMessageAt);
        wrapper.orderByDesc(CsConversationEntity::getId);

        Page<CsConversationEntity> page = conversationMapper.selectPage(
                Page.of(normalizePageNo(pageNo), normalizePageSize(pageSize)),
                wrapper
        );

        return new PageResponse<>(
                page.getCurrent(),
                page.getSize(),
                page.getTotal(),
                page.getRecords().stream().map(this::toConversationResponse).toList()
        );
    }

    /**
     * 查询会话详情和最近消息。
     *
     * <p>调用时机：客服点击某条会话进入详情页时调用。
     * tenantId 是租户边界；conversationId 是会话主键；recentMessageLimit 控制返回最近多少条消息。
     * 返回值包含会话主状态和最近消息列表。
     * 副作用：无，只读查询。</p>
     */
    @Transactional(readOnly = true)
    public ConversationDetailResponse getConversationDetail(Long tenantId,
                                                            Long conversationId,
                                                            Integer recentMessageLimit) {
        requireTenantExists(tenantId);
        CsConversationEntity conversation = requireConversationInTenant(tenantId, conversationId);

        LambdaQueryWrapper<CsMessageEntity> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(CsMessageEntity::getTenantId, tenantId);
        wrapper.eq(CsMessageEntity::getConversationId, conversationId);
        wrapper.orderByDesc(CsMessageEntity::getCreatedAt);
        wrapper.orderByDesc(CsMessageEntity::getId);

        Page<CsMessageEntity> page = messageMapper.selectPage(
                Page.of(1, normalizeRecentMessageLimit(recentMessageLimit)),
                wrapper
        );

        List<CsMessageResponse> messages = page.getRecords()
                .stream()
                .map(this::toMessageResponse)
                .toList();

        return new ConversationDetailResponse(
                toConversationResponse(conversation),
                messages
        );
    }

    /**
     * 创建客服会话并写入首条用户消息。
     *
     * <p>调用时机：终端客户第一次发起客服咨询时调用。
     * request.tenantId 表示租户；request.customerId 表示客户；channelType 表示渠道；firstMessage 表示首条用户消息。
     * 返回值是新建会话主状态。
     * 关键副作用：会插入 {@code cs_conversation} 和 {@code cs_message}，
     * 把会话 lastMessageAt 指向首条消息时间，并触发阶段 2 的意图识别写回。</p>
     */
    @Transactional
    public CsConversationResponse createConversation(CreateConversationRequest request) {
        requireTenantExists(request.tenantId());
        requireCustomerInTenant(request.tenantId(), request.customerId());

        LocalDateTime now = LocalDateTime.now();
        String conversationNo = generateConversationNo(request.tenantId(), now);

        CsConversationEntity conversation = new CsConversationEntity();
        conversation.setTenantId(request.tenantId());
        conversation.setConversationNo(conversationNo);
        conversation.setCustomerId(request.customerId());
        conversation.setChannelType(normalizeUpper(request.channelType()));
        conversation.setConversationStatus(CONVERSATION_STATUS_OPEN);
        conversation.setSentiment(DEFAULT_SENTIMENT);
        conversation.setRiskLevel(DEFAULT_RISK_LEVEL);
        conversation.setLastMessageAt(now);
        conversation.setMetadata(EMPTY_JSON);
        conversation.setCreatedAt(now);
        conversation.setUpdatedAt(now);

        // 第 1 步：先创建会话主记录。
        // 这里不能先写消息，因为消息表强依赖 conversation_id；先有会话才能保证外键和审计链路成立。
        conversationMapper.insert(conversation);

        // 第 2 步：写入首条用户消息。
        // 阶段 1 不调用 LLM，所以首条消息只作为事实记录入库；意图识别、风险识别留到后续阶段更新。
        CsMessageEntity message = buildMessage(
                request.tenantId(),
                conversation.getId(),
                SENDER_TYPE_CUSTOMER,
                request.customerId(),
                request.firstMessage(),
                false,
                now
        );
        messageMapper.insert(message);

        // 第 3 步：对首条客户消息执行意图识别并写回。
        // 这样创建会话后立即能在会话列表看到 currentIntent/riskLevel，而不需要额外手工补跑分析接口。
        intentAnalysisService.analyzeMessageAndPersist(request.tenantId(), message.getId());

        CsConversationEntity analyzedConversation = conversationMapper.selectById(conversation.getId());
        return toConversationResponse(analyzedConversation == null ? conversation : analyzedConversation);
    }

    /**
     * 给已有会话追加一条消息。
     *
     * <p>调用时机：客户继续发送消息、人工客服回复、系统写入事件时调用。
     * request.tenantId 表示租户边界；conversationId 表示目标会话；senderType/senderId 表示发送方；contentText 表示消息文本。
     * 返回值是新插入的消息。
     * 关键副作用：插入 {@code cs_message}，更新 {@code cs_conversation.last_message_at}，
     * 并在客户消息或 AI 消息入库后触发意图识别写回。</p>
     */
    @Transactional
    public CsMessageResponse addMessage(AddMessageRequest request) {
        requireTenantExists(request.tenantId());
        CsConversationEntity conversation = requireConversationInTenant(request.tenantId(), request.conversationId());

        LocalDateTime now = LocalDateTime.now();
        String senderType = normalizeUpper(request.senderType());

        // 第 1 步：先插入消息事实记录。
        // 消息表是后续 RAG、质检、Copilot 的输入来源，不能只更新会话摘要而丢掉原始消息。
        CsMessageEntity message = buildMessage(
                request.tenantId(),
                conversation.getId(),
                senderType,
                request.senderId(),
                request.contentText(),
                "AI".equals(senderType),
                now
        );
        messageMapper.insert(message);

        // 第 2 步：同步会话最后消息时间。
        // 会话列表按 lastMessageAt 排序，如果不更新，最新会话不会浮到工作台顶部。
        conversation.setLastMessageAt(now);
        conversation.setUpdatedAt(now);
        conversationMapper.updateById(conversation);

        // 第 3 步：对新消息执行意图识别并写回。
        // 阶段 2 的识别结果会更新 message.intentCode、message.riskLevel 和 conversation.currentIntent。
        // 这里选择同步执行，是为了让接口响应后立刻能通过会话详情看到分类结果；后续生产化可改成异步事件。
        intentAnalysisService.analyzeMessageAndPersist(request.tenantId(), message.getId());

        CsMessageEntity analyzedMessage = messageMapper.selectById(message.getId());
        if (analyzedMessage != null) {
            message = analyzedMessage;
        }

        return toMessageResponse(message);
    }

    /**
     * 按租户分页查询工单。
     *
     * <p>调用时机：客服工作台或主管队列查看工单列表时调用。
     * tenantId 是租户边界；status/type/riskLevel 是可选过滤条件。
     * 返回值是分页工单 DTO。
     * 副作用：无，只读查询。</p>
     */
    @Transactional(readOnly = true)
    public PageResponse<CsTicketResponse> pageTickets(Long tenantId,
                                                      long pageNo,
                                                      long pageSize,
                                                      String status,
                                                      String ticketType,
                                                      String riskLevel) {
        requireTenantExists(tenantId);

        LambdaQueryWrapper<CsTicketEntity> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(CsTicketEntity::getTenantId, tenantId);
        wrapper.eq(StringUtils.hasText(status), CsTicketEntity::getTicketStatus, normalizeUpper(status));
        wrapper.eq(StringUtils.hasText(ticketType), CsTicketEntity::getTicketType, normalizeUpper(ticketType));
        wrapper.eq(StringUtils.hasText(riskLevel), CsTicketEntity::getRiskLevel, normalizeUpper(riskLevel));
        wrapper.orderByDesc(CsTicketEntity::getId);

        Page<CsTicketEntity> page = ticketMapper.selectPage(
                Page.of(normalizePageNo(pageNo), normalizePageSize(pageSize)),
                wrapper
        );

        return new PageResponse<>(
                page.getCurrent(),
                page.getSize(),
                page.getTotal(),
                page.getRecords().stream().map(this::toTicketResponse).toList()
        );
    }

    /**
     * 构造消息实体。
     *
     * <p>调用时机：创建会话写入首条消息、追加会话消息时调用。
     * tenantId 表示消息所属租户；conversationId 表示消息归属会话；senderType 表示发送方类型；
     * senderId 表示发送方业务 ID；contentText 表示消息文本；llmGenerated 表示是否由 AI 生成；
     * now 表示本次写入使用的统一业务时间。
     * 返回值是尚未入库的 {@code CsMessageEntity}。
     * 副作用：无；真正的落库由调用方完成，这样创建会话和追加消息可以复用同一套消息默认值。</p>
     */
    private CsMessageEntity buildMessage(Long tenantId,
                                         Long conversationId,
                                         String senderType,
                                         Long senderId,
                                         String contentText,
                                         boolean llmGenerated,
                                         LocalDateTime now) {
        CsMessageEntity message = new CsMessageEntity();
        message.setTenantId(tenantId);
        message.setConversationId(conversationId);
        message.setSenderType(senderType);
        message.setSenderId(senderId);
        message.setMessageType(MESSAGE_TYPE_TEXT);
        message.setContentText(contentText);
        message.setContentJson(EMPTY_JSON);
        message.setLlmGenerated(llmGenerated);
        message.setRiskLevel(DEFAULT_RISK_LEVEL);
        message.setMetadata(EMPTY_JSON);
        message.setCreatedAt(now);
        return message;
    }

    /**
     * 校验租户是否存在。
     *
     * <p>调用时机：所有带 {@code tenantId} 的基础域接口进入业务查询或写入前都会先调用。
     * tenantId 表示调用方声明的租户边界。
     * 返回值是数据库中的租户实体，当前调用方只需要确认存在，后续可扩展套餐、状态、权限校验。
     * 副作用：无，只读查询；如果租户不存在会抛出 {@link IllegalArgumentException} 并由全局异常处理器转成 400。</p>
     */
    private CsTenantEntity requireTenantExists(Long tenantId) {
        if (tenantId == null) {
            throw new IllegalArgumentException("tenantId 不能为空");
        }
        CsTenantEntity tenant = tenantMapper.selectById(tenantId);
        if (tenant == null) {
            throw new IllegalArgumentException("租户不存在 tenantId=" + tenantId);
        }
        return tenant;
    }

    /**
     * 校验客户是否存在且属于当前租户。
     *
     * <p>调用时机：创建会话前必须调用，因为会话不能绑定到其它租户的客户。
     * tenantId 表示接口请求声明的租户；customerId 表示目标客户主键。
     * 返回值是通过校验的客户实体。
     * 副作用：无，只读查询；校验失败会中断创建会话事务，避免跨租户写入脏数据。</p>
     */
    private CsCustomerEntity requireCustomerInTenant(Long tenantId, Long customerId) {
        if (customerId == null) {
            throw new IllegalArgumentException("customerId 不能为空");
        }
        CsCustomerEntity customer = customerMapper.selectById(customerId);
        if (customer == null || !tenantId.equals(customer.getTenantId())) {
            throw new IllegalArgumentException("客户不存在或不属于当前租户 customerId=" + customerId);
        }
        return customer;
    }

    /**
     * 校验会话是否存在且属于当前租户。
     *
     * <p>调用时机：查询会话详情、追加消息前必须调用。
     * tenantId 表示接口请求声明的租户；conversationId 表示目标会话主键。
     * 返回值是通过校验的会话实体。
     * 副作用：无，只读查询；校验失败会阻断消息写入和详情返回，这是阶段 1 多租户隔离的核心保护点。</p>
     */
    private CsConversationEntity requireConversationInTenant(Long tenantId, Long conversationId) {
        if (conversationId == null) {
            throw new IllegalArgumentException("conversationId 不能为空");
        }
        CsConversationEntity conversation = conversationMapper.selectById(conversationId);
        if (conversation == null || !tenantId.equals(conversation.getTenantId())) {
            throw new IllegalArgumentException("会话不存在或不属于当前租户 conversationId=" + conversationId);
        }
        return conversation;
    }

    /**
     * 规范化页码。
     *
     * <p>调用时机：所有分页查询构造 MyBatis-Plus {@code Page} 前调用。
     * pageNo 表示调用方传入的页码。
     * 返回值保证最小为 1。
     * 副作用：无；这样做是为了避免客户端传 0 或负数导致分页语义不稳定。</p>
     */
    private long normalizePageNo(long pageNo) {
        return Math.max(pageNo, 1);
    }

    /**
     * 规范化分页大小。
     *
     * <p>调用时机：所有分页查询构造 MyBatis-Plus {@code Page} 前调用。
     * pageSize 表示调用方希望返回的每页数量。
     * 返回值会在默认值和最大值之间收敛，最大不超过 {@value #MAX_PAGE_SIZE}。
     * 副作用：无；限制上限是为了防止一次请求拉取过多客服数据拖垮接口和数据库。</p>
     */
    private long normalizePageSize(long pageSize) {
        if (pageSize < 1) {
            return DEFAULT_PAGE_SIZE;
        }
        return Math.min(pageSize, MAX_PAGE_SIZE);
    }

    /**
     * 规范化会话详情返回的最近消息数量。
     *
     * <p>调用时机：查询会话详情时构造消息分页前调用。
     * limit 表示调用方希望返回的最近消息条数。
     * 返回值会在默认值和最大值之间收敛，最大不超过 {@value #MAX_RECENT_MESSAGE_LIMIT}。
     * 副作用：无；这样能避免一个长会话一次性把全部历史消息返回给前端。</p>
     */
    private int normalizeRecentMessageLimit(Integer limit) {
        if (limit == null || limit < 1) {
            return DEFAULT_RECENT_MESSAGE_LIMIT;
        }
        return Math.min(limit, MAX_RECENT_MESSAGE_LIMIT);
    }

    /**
     * 将枚举类请求参数统一转成大写。
     *
     * <p>调用时机：写入渠道类型、发送方类型，以及查询状态、风险、工单类型前调用。
     * value 表示客户端传入的枚举字符串。
     * 返回值是去掉首尾空格后的大写字符串；空字符串返回 null。
     * 副作用：无；统一大小写可以让 Apifox、前端、脚本调用不用严格区分大小写。</p>
     */
    private String normalizeUpper(String value) {
        if (!StringUtils.hasText(value)) {
            return null;
        }
        return value.trim().toUpperCase(Locale.ROOT);
    }

    /**
     * 生成接口创建会话的业务编号。
     *
     * <p>调用时机：创建会话写入 {@code cs_conversation} 前调用。
     * tenantId 表示当前租户；now 表示当前业务时间。
     * 返回值形如 {@code CV-API-1-20260701053642924}，用于接口调试和业务排查。
     * 副作用：无；阶段 1 使用时间戳编号足够支撑本地学习和验收，生产高并发场景后续应替换为号段或雪花 ID。</p>
     */
    private String generateConversationNo(Long tenantId, LocalDateTime now) {
        return "CV-API-" + tenantId + "-" + CONVERSATION_NO_TIME_FORMAT.format(now);
    }

    /**
     * 将租户实体转换为接口响应 DTO。
     *
     * <p>调用时机：租户列表查询返回前调用。
     * entity 表示数据库查询出的租户实体。
     * 返回值是对外响应对象，只暴露调试和业务需要的字段。
     * 副作用：无；DTO 隔离能避免后续实体新增内部字段时直接泄露给接口调用方。</p>
     */
    private CsTenantResponse toTenantResponse(CsTenantEntity entity) {
        return new CsTenantResponse(
                entity.getId(),
                entity.getTenantCode(),
                entity.getTenantName(),
                entity.getTenantStatus(),
                entity.getIndustryType(),
                entity.getContactName(),
                entity.getContactEmail(),
                entity.getCreatedAt()
        );
    }

    /**
     * 将客户实体转换为接口响应 DTO。
     *
     * <p>调用时机：客户分页查询返回前调用。
     * entity 表示数据库查询出的客户实体。
     * 返回值包含客户编号、等级、状态和脱敏联系方式。
     * 副作用：无；这里刻意返回 phoneMasked/emailMasked，不返回真实联系方式，符合客服系统最小暴露原则。</p>
     */
    private CsCustomerResponse toCustomerResponse(CsCustomerEntity entity) {
        return new CsCustomerResponse(
                entity.getId(),
                entity.getTenantId(),
                entity.getCustomerNo(),
                entity.getCustomerName(),
                entity.getCustomerLevel(),
                entity.getCustomerStatus(),
                entity.getPhoneMasked(),
                entity.getEmailMasked(),
                entity.getCreatedAt()
        );
    }

    /**
     * 将会话实体转换为接口响应 DTO。
     *
     * <p>调用时机：会话分页、会话详情、创建会话返回前调用。
     * entity 表示数据库中的会话主记录。
     * 返回值包含会话状态、当前意图、情绪、风险、分配队列和最近消息时间。
     * 副作用：无；后续阶段写入意图识别和风险识别后，不需要改接口结构即可展示新状态。</p>
     */
    private CsConversationResponse toConversationResponse(CsConversationEntity entity) {
        return new CsConversationResponse(
                entity.getId(),
                entity.getTenantId(),
                entity.getConversationNo(),
                entity.getCustomerId(),
                entity.getChannelType(),
                entity.getConversationStatus(),
                entity.getCurrentIntent(),
                entity.getSentiment(),
                entity.getRiskLevel(),
                entity.getAssignedQueueId(),
                entity.getAssignedAgentId(),
                entity.getLastMessageAt(),
                entity.getCreatedAt()
        );
    }

    /**
     * 将消息实体转换为接口响应 DTO。
     *
     * <p>调用时机：追加消息返回、会话详情返回最近消息时调用。
     * entity 表示数据库中的消息事实记录。
     * 返回值包含发送方、文本、是否 AI 生成、风险等级和意图编码。
     * 副作用：无；保留 llmGenerated/riskLevel/intentCode 是为了后续 Agent 回复、质检、RAG 引用能复用同一消息响应结构。</p>
     */
    private CsMessageResponse toMessageResponse(CsMessageEntity entity) {
        return new CsMessageResponse(
                entity.getId(),
                entity.getTenantId(),
                entity.getConversationId(),
                entity.getSenderType(),
                entity.getSenderId(),
                entity.getMessageType(),
                entity.getContentText(),
                entity.getLlmGenerated(),
                entity.getRiskLevel(),
                entity.getIntentCode(),
                entity.getCreatedAt()
        );
    }

    /**
     * 将工单实体转换为接口响应 DTO。
     *
     * <p>调用时机：工单分页查询返回前调用。
     * entity 表示数据库中的工单主记录。
     * 返回值包含工单类型、状态、优先级、风险、分配队列和升级标记。
     * 副作用：无；阶段 1 只读展示工单，后续自动分流和 SLA 状态机继续复用该响应对象。</p>
     */
    private CsTicketResponse toTicketResponse(CsTicketEntity entity) {
        return new CsTicketResponse(
                entity.getId(),
                entity.getTenantId(),
                entity.getTicketNo(),
                entity.getCustomerId(),
                entity.getConversationId(),
                entity.getTicketType(),
                entity.getTicketStatus(),
                entity.getPriority(),
                entity.getRiskLevel(),
                entity.getSentiment(),
                entity.getAssignedQueueId(),
                entity.getAssignedAgentId(),
                entity.getTitle(),
                entity.getEscalated(),
                entity.getCreatedAt()
        );
    }
}
