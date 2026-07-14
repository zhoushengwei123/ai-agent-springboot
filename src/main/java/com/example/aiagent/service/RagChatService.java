package com.example.aiagent.service;

import com.example.aiagent.config.ChatModelProperties;
import com.example.aiagent.dto.RagChatRequest;
import com.example.aiagent.dto.RagChatResponse;
import com.example.aiagent.dto.RagTrace;
import com.example.aiagent.dto.SearchResult;
import com.example.aiagent.model.ChatMessage;
import com.example.aiagent.token.TokenBudgetManager;
import com.example.aiagent.token.TokenBudgetSnapshot;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import org.springframework.web.client.RestClient;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * RAG 聊天服务——整个 RAG 链路的"总指挥"。
 *
 * <h3>它做什么</h3>
 * 把"混合检索"（{@link HybridSearchService}）和"大模型聊天"串在一起，
 * 实现"用户提问 → 检索知识库 → 注入 Prompt → 大模型基于资料回答"的完整流程。
 *
 * <h3>为什么不把这些逻辑写在 Controller 里</h3>
 * Controller 只管 HTTP，业务逻辑集中在 Service 有 3 个好处：
 *   1. 单一职责，Controller 简单清晰
 *   2. 方便单元测试（不依赖 HTTP 环境）
 *   3. Service 可以被其他地方复用（比如定时任务批量问答）
 *
 * <h3>完整链路（10 步）</h3>
 * <pre>
 *   1. 用户提问
 *   2. 把问题转成向量，在知识库中检索 topK 个相似 chunk
 *   3. 把检索到的 chunk 注入到 System Prompt
 *   4. 加上多轮对话历史 + 用户问题
 *   5. 调用大模型
 *   6. 返回回答 + 引用来源
 * </pre>
 */
@Slf4j                              // Lombok：自动生成 log 字段（log.info / log.warn 等）
                                    // 比手动写 private static final Logger logger = ... 简洁
@Service                            // 告诉 Spring：这是一个业务服务 Bean，启动时创建单例放进容器
@RequiredArgsConstructor            // 自动生成包含所有 final 字段的构造方法
                                    // Spring 通过构造方法把依赖注入进来
public class RagChatService {

    /**
     * 混合检索服务——负责执行向量检索 + 关键词检索 + RRF 融合。
     */
    private final HybridSearchService hybridSearchService;

    /**
     * 会话管理服务——负责多轮对话的会话 ID 生成、消息存储、历史加载。
     * 这是前几个阶段写的，RAG 复用它来支持"上下文连贯的多轮问答"。
     */
    private final ConversationService conversationService;

    /**
     * 大模型配置（base-url / model / api-key），从 application.yml 的 llm.chat 节点读进来。
     */
    private final ChatModelProperties chatModelProperties;

    /**
     * Spring 提供的 HTTP 客户端构建器（Spring 6 新增，替代 RestTemplate）。
     * 用它来发请求给 llama.cpp。
     */
    private final RestClient.Builder restClientBuilder;

    /**
     * Jackson 的 JSON 解析器，用来解析模型返回的 JSON 响应。
     */
    private final ObjectMapper objectMapper;
    /** 手写 RAG 链路的最终 Prompt 预算门禁；RAG 已做字符上限，这里再防历史消息撑爆窗口。 */
    private final TokenBudgetManager tokenBudgetManager;

    /**
     * RAG 专用 System Prompt 模板。
     *
     * <h3>设计要点</h3>
     * <ul>
     *   <li>用 Java 15+ 的文本块语法 {@code """..."""} 写多行字符串，不用拼接</li>
     *   <li>{@code %s} 是占位符，后面用 {@link String#formatted} 把检索到的资料填进去</li>
     *   <li>规则写在资料之前：模型先看到"应该怎么回答"，再看到"资料有哪些"，效果更好</li>
     * </ul>
     *
     * <h3>5 条规则各自的作用</h3>
     * <pre>
     *   规则 1：只根据资料回答         ← 防止模型"自由发挥"
     *   规则 2：没资料就说"未找到"     ← 让模型诚实承认不知道
     *   规则 3：不要编造              ← 防"幻觉"（Hallucination），这是 RAG 最大的风险
     *   规则 4：说明引用了哪部分       ← 让回答可追溯，企业合规要求
     *   规则 5：先结论后详情           ← 用户体验，先看结论再看细节
     * </pre>
     *
     * <h3>为什么 %s 放在中间而不是末尾</h3>
     * 资料后面还有一句"如果用户问的问题和资料无关，请明确告知"作为收尾强调。
     * 这样模型在看到资料后，还会再次被提醒"别瞎答"。
     */
    private static final String RAG_SYSTEM_PROMPT = """
            你是一个基于公司知识库的智能问答助手。
            请严格遵守以下规则：

            1. 只根据以下【参考资料】回答用户的问题。
            2. 如果参考资料中没有相关信息，请回答"根据现有资料，未找到与您问题相关的信息。"
            3. 不要编造任何信息。不要使用你自身的知识补充。
            4. 如果回答引用了参考资料，请说明引用了哪部分。
            5. 回答使用中文，先给结论，再给详细说明。

            【参考资料】：
            %s

            ---
            当前你只知道资料里的内容。如果用户问的问题和资料无关，请明确告知。
            """;

    /**
     * RAG 聊天主流程。
     *
     * <p>这是整个第四阶段的"心脏方法"，所有逻辑都从这里出发。
     *
     * <h3>完整 10 步链路（每一步都会收集耗时，最终塞进 trace 返回给前端）</h3>
     * <pre>
     *   步骤 1: 向量检索（含问题 Embedding）         ← 找相关资料
     *   步骤 2: 处理会话 ID                          ← 新建或复用会话
     *   步骤 3: 检索无结果 → 短路返回                ← 省钱优化
     *   步骤 4: 拼接上下文文本                       ← 把 chunk 拼成【参考资料】
     *   步骤 5: 注入 RAG System Prompt               ← 资料塞进 Prompt 模板
     *   步骤 6: 保存用户消息                         ← 写入会话历史
     *   步骤 7: 组装 messages 数组                   ← system + 历史对话
     *   步骤 8: 调用大模型                           ← 让模型生成回答
     *   步骤 9: 保存 assistant 回答                  ← 写入会话历史
     *   步骤 10: 构造响应 + trace                    ← 返回给前端
     * </pre>
     *
     * @param request 包含 question（必填）、conversationId（可选）、topK（可选）
     * @return RagChatResponse 包含模型回答、引用来源、链路追踪数据
     */
    public RagChatResponse chat(RagChatRequest request) {
        // ------------------------------------------------------------
        // 初始化：计时器 + 链路追踪对象
        // ------------------------------------------------------------
        // totalStart 记录整个方法的起始时间，最后算总耗时。
        // 每个步骤都会用 stepStart 重新打点，单独算这一步的耗时。
        long totalStart = System.currentTimeMillis();

        // stepTimings 收集每一步的耗时，最后塞进 trace.stepTimings 返回给前端。
        // 前端教学页面用它画时间线（"检索 1874ms → 调模型 2626ms → ..."）。
        List<RagTrace.StepTiming> stepTimings = new ArrayList<>();

        // trace 对象贯穿整个方法，每个步骤往里面塞数据。
        // 最后赋值给 response.trace 返回给前端。
        RagTrace trace = new RagTrace();
        trace.setTopK(request.getTopK());

        String question = request.getQuestion();

        // ============================================================
        // ===== 步骤 1: 混合检索 =====
        // ============================================================
        // 这一步会做两件事：
        //   a. 把用户问题转成 5120 维向量（调 Embedding API）
        //   b. 拿这个向量和知识库里 14 个 chunk 的向量逐个算余弦相似度
        //   c. 过滤掉相似度 < 0.4 的，按相似度排序，取前 topK 个
        //
        // 为什么调 searchWithTrace 而不是 search：
        //   search 只返回 topK 结果，searchWithTrace 额外返回所有 chunk 的相似度明细，
        //   前端可以画出"14 个 chunk 的相似度排行榜"。教学/调试时很有用。
        long stepStart = System.currentTimeMillis();
        HybridSearchService.SearchWithTrace searchWithTrace =
                hybridSearchService.searchWithTrace(question, request.getTopK());
        List<SearchResult> searchResults = searchWithTrace.getResults();
        long searchCost = System.currentTimeMillis() - stepStart;
        stepTimings.add(new RagTrace.StepTiming("混合检索", searchCost));

        // 把检索服务收集到的明细数据拷到本次 trace，统一返回给前端。
        // 注意：这里是"拷贝"，不是引用——因为 searchTrace 是检索服务内部的对象，
        // 我们要用它的数据填充本次响应的 trace。
        RagTrace searchTrace = searchWithTrace.getTrace();
        trace.setQueryVectorDimension(searchTrace.getQueryVectorDimension());  // 5120
        trace.setTotalChunksCompared(searchTrace.getTotalChunksCompared());    // 14
        trace.setMinSimilarity(searchTrace.getMinSimilarity());                // 0.4
        trace.setAllChunkScores(searchTrace.getAllChunkScores());              // 14 个 chunk 的相似度排行
        trace.setVectorScores(searchTrace.getVectorScores());                  // 向量召回明细
        trace.setKeywordScores(searchTrace.getKeywordScores());                // 关键词召回明细
        trace.setHybridScores(searchTrace.getHybridScores());                  // RRF 融合明细
        trace.setRecallLimit(searchTrace.getRecallLimit());                    // HNSW 召回候选数
        trace.setHnswEfSearch(searchTrace.getHnswEfSearch());                  // HNSW ef_search

        // ============================================================
        // ===== 步骤 2: 处理会话 ID =====
        // ============================================================
        // 这一步决定：是新建会话，还是复用已有会话？
        //
        // 三种情况：
        //   1. 前端没传 conversationId（首次提问）→ 创建新会话
        //   2. 前端传了有效 ID（后续提问）     → 复用，实现多轮对话
        //   3. 前端传了无效 ID（脏数据/过期）   → 也创建新会话（容错）
        //
        // 为什么要做容错（try-catch）：
        //   如果不做，前端误传一个不存在的 ID 就会抛异常导致 500 错误。
        //   用户视角看就是"突然崩了"，体验很差。容错让它优雅降级。
        stepStart = System.currentTimeMillis();
        String convIdParam = StringUtils.hasText(request.getConversationId())
                ? request.getConversationId() : null;
        String conversationId;
        try {
            // resolveConversationId 的逻辑：
            //   传 null → 生成新 UUID 并创建会话记录
            //   传存在的 ID → 校验通过，返回原 ID
            //   传不存在的 ID → 抛 IllegalStateException
            conversationId = conversationService.resolveConversationId(convIdParam, question);
        } catch (IllegalStateException e) {
            // 兜底：传了不存在的 ID，降级为新建会话
            log.warn("会话 ID 无效，将创建新会话: {}", e.getMessage());
            conversationId = conversationService.resolveConversationId(null, question);
        }
        stepTimings.add(new RagTrace.StepTiming("处理会话", System.currentTimeMillis() - stepStart));

        // ============================================================
        // ===== 步骤 3: 检索无结果 → 短路返回（不调大模型）=====
        // ============================================================
        // 这是整个 RAG 中一个很重要的"省钱优化"。
        //
        // 什么是短路：
        //   如果向量检索结果是空（所有 chunk 的相似度都低于 0.4 阈值），
        //   说明知识库里压根没有相关资料。这时候调大模型也没用——
        //   模型要么编造（违反规则 3），要么说"未找到"（我们自己就能说）。
        //
        // 为什么不调模型反而更好：
        //   1. 省钱：模型调用是按 token 计费的，没必要花的钱不花
        //   2. 省时：模型调用要几秒，短路只要几百毫秒
        //   3. 防幻觉：即使 System Prompt 说"不要编造"，模型偶尔还是会编，短路彻底杜绝
        //
        // 实测对比（你可以去教学页面验证）：
        //   正常流程：4876ms（含模型调用 2626ms）
        //   短路流程：1992ms（没调模型）
        if (searchResults.isEmpty()) {
            log.info("RAG 检索无结果，直接返回未找到信息");

            // 即使短路，也要把这次问答写进会话历史。
            // 为什么：保持对话完整性，下一轮加载历史能看到"之前问过这个，AI 说不知道"。
            conversationService.addMessage(conversationId, "user", question);
            conversationService.addMessage(conversationId, "assistant",
                    "根据现有资料，未找到与您问题相关的信息。");

            // 填充 trace 字段，让前端知道发生了"短路"
            trace.setShortCircuited(true);       // 标记本次走了短路分支
            trace.setModelCallCostMs(0);         // 没调模型，耗时 0
            trace.setAnswerLength("根据现有资料，未找到与您问题相关的信息。".length());
            trace.setInjectedContext("(无 - 没有检索到任何相关资料)");
            trace.setMessagesSent(List.of());    // 没发任何消息给模型
            trace.setStepTimings(stepTimings);
            trace.setTotalCostMs(System.currentTimeMillis() - totalStart);

            // 构造一个"未找到"的响应并返回（提前 return，不走后面的步骤 4-10）
            RagChatResponse resp = RagChatResponse.noResult(
                    "根据现有资料，未找到与您问题相关的信息。", conversationId);
            resp.setTrace(trace);
            return resp;
        }

        // ============================================================
        // ===== 步骤 4: 拼接检索结果为上下文文本 =====
        // ============================================================
        // 把 topK 个 SearchResult 拼成一段格式化文本，准备塞进 Prompt。
        //
        // 拼接后的格式长这样：
        //   [资料 1] (来源: 公司员工手册 - 请假制度-年假, 相关度: 0.87)
        //   正式员工入职满一年后可享受带薪年假...
        //
        //   [资料 2] (来源: 公司员工手册 - 请假制度-病假, 相关度: 0.73)
        //   病假工资按当地最低工资标准的 80% 发放...
        //
        // 为什么带上"来源"和"相关度"：
        //   - 来源：让模型知道每段资料来自哪里，方便回答时引用（满足规则 4）
        //   - 相关度：让模型知道哪些资料更可信，相关度高的优先采纳
        stepStart = System.currentTimeMillis();
        String context = searchResults.stream()
                .map(r -> String.format("[资料 %d] (来源: %s, 相关度: %.2f)\n%s",
                        searchResults.indexOf(r) + 1,   // 编号从 1 开始（用户友好）
                        r.getSource(),                   // 来源描述
                        r.getSimilarity(),               // 相似度，%.2f 保留两位小数
                        r.getContent()))                 // chunk 原文
                .collect(Collectors.joining("\n\n"));    // 多段资料之间空一行，便于模型区分
        stepTimings.add(new RagTrace.StepTiming("拼接上下文", System.currentTimeMillis() - stepStart));
        trace.setInjectedContext(context);  // 记录注入的上下文，前端可以预览

        // ============================================================
        // ===== 步骤 5: 组装 RAG System Prompt =====
        // ============================================================
        // 这是 RAG 的"灵魂步骤"！
        //
        // 把上一步拼好的 context 塞进 RAG_SYSTEM_PROMPT 模板的 %s 位置。
        // 塞进去之后，模型就能"看到"这些资料了——这就是 RAG 的本质：
        //   给模型看它本来不知道的资料，让它基于资料回答。
        //
        // String.format 的 %s 会把第二个参数 context 的内容填进去。
        String ragSystemPrompt = String.format(RAG_SYSTEM_PROMPT, context);

        // ============================================================
        // ===== 步骤 6: 保存用户消息 =====
        // ============================================================
        // 把用户的问题写进会话历史表。
        //
        // 为什么现在才保存（而不是方法一开始）：
        //   因为短路分支（步骤 3）也会保存，如果这里在前面保存了一次，
        //   短路时又会再保存一次，导致重复。所以放到短路分支之后。
        //
        // 保存的目的：
        //   1. 下一轮对话加载历史时，模型能看到"用户上一轮问了什么"
        //   2. 审计：谁问了什么，什么时候问的，都能查到
        stepStart = System.currentTimeMillis();
        conversationService.addMessage(conversationId, "user", question);
        stepTimings.add(new RagTrace.StepTiming("保存用户消息", System.currentTimeMillis() - stepStart));

        // ============================================================
        // ===== 步骤 7: 组装 messages（system + 历史）=====
        // ============================================================
        // 这里组装最终发给大模型的 messages 数组。
        //
        // OpenAI 兼容协议要求 messages 是这样的结构：
        //   [
        //     { "role": "system",    "content": "你是..." },   ← 系统指令（RAG Prompt 在这）
        //     { "role": "user",      "content": "第一轮问题" }, ← 历史对话
        //     { "role": "assistant", "content": "第一轮回答" }, ← 历史对话
        //     { "role": "user",      "content": "第二轮问题" }, ← 历史对话
        //     ...
        //   ]
        //
        // 注意：当前用户问题已经在步骤 6 保存进历史了，
        //       所以这里加载历史就包含了当前问题，不用单独再加一次。
        stepStart = System.currentTimeMillis();
        List<Map<String, String>> messages = new ArrayList<>();

        // messages[0] 永远是 system——这是 OpenAI 协议的约定。
        // content 就是上面拼好的 RAG System Prompt（含资料 + 规则）。
        messages.add(Map.of("role", "system", "content", ragSystemPrompt));

        // 加载最近的历史对话（getRecentMessages 一般限制 20 条，防止 token 超限）
        List<ChatMessage> history = conversationService.getRecentMessages(conversationId);
        for (ChatMessage msg : history) {
            messages.add(Map.of("role", msg.role(), "content", msg.content()));
        }
        stepTimings.add(new RagTrace.StepTiming("组装 messages", System.currentTimeMillis() - stepStart));

        // 给前端展示 messages（content 截断到 200 字，避免太长）
        // 前端教学页面用这个数据展示"实际发给大模型的完整输入"。
        // 截断只是展示用的，真正发给模型的是完整内容。
        List<RagTrace.MessageView> messageViews = new ArrayList<>();
        for (Map<String, String> msg : messages) {
            String c = msg.get("content");
            messageViews.add(new RagTrace.MessageView(
                    msg.get("role"),
                    c.length() > 200 ? c.substring(0, 200) + "...(" + c.length() + " 字)" : c,
                    c.length()
            ));
        }
        trace.setMessagesSent(messageViews);

        // ============================================================
        // ===== 步骤 8: 调用大模型 =====
        // ============================================================
        // 真正让模型生成回答的地方。
        //
        // 这一步通常是整个 RAG 中耗时最长的（几秒钟），
        // 因为模型要"读"完所有资料 + 历史对话，再逐 token 生成回答。
        //
        // 模型拿到 messages 后会怎么做：
        //   1. 读 system 消息，理解"我应该只根据资料回答"等规则
        //   2. 读历史对话，理解上下文
        //   3. 基于规则 + 资料 + 上下文，生成最合理的回答
        stepStart = System.currentTimeMillis();
        String answer = callChatModel(messages);
        long modelCost = System.currentTimeMillis() - stepStart;
        stepTimings.add(new RagTrace.StepTiming("调用大模型", modelCost));
        trace.setModelCallCostMs(modelCost);  // 单独记录模型耗时，前端重点展示

        // ============================================================
        // ===== 步骤 9: 保存 assistant 回答 =====
        // ============================================================
        // 把模型的回答也写进会话历史。
        //
        // 为什么必须保存：
        //   下一轮对话时，模型需要看到"上一轮它自己说了什么"，
        //   才能保持上下文连贯。比如：
        //     第一轮：用户问"年假几天" → 模型答"5 天/10 天/15 天"
        //     第二轮：用户问"那病假呢" → 模型能理解"那"指的是假期话题
        //   这种连贯性就靠保存历史实现。
        stepStart = System.currentTimeMillis();
        conversationService.addMessage(conversationId, "assistant", answer);
        stepTimings.add(new RagTrace.StepTiming("保存回答", System.currentTimeMillis() - stepStart));

        // ============================================================
        // ===== 步骤 10: 构造响应 =====
        // ============================================================
        // 把所有结果打包成 RagChatResponse 返回给前端。
        RagChatResponse response = new RagChatResponse();

        // 模型的回答（核心内容）
        response.setAnswer(answer);

        // 会话 ID——前端要保存这个 ID，下一轮提问带上它就能多轮对话
        response.setConversationId(conversationId);

        // 标记"本次回答引用了资料"（前端据此决定是否展示引用来源区块）
        response.setHasReference(true);

        // 把检索到的 chunk 转成 Reference 对象列表。
        // 每个 Reference 包含：chunkId、内容（截断到 100 字）、来源、相似度。
        //
        // 为什么要返回引用来源：
        //   1. 企业合规：AI 的回答必须可追溯，能查到"依据是哪段资料"
        //   2. 用户信任：用户看到"引用自《员工手册》"会更信服
        //   3. 调试：发现回答错误时，可以查引用的资料是否对
        //
        // 为什么 content 截断到 100 字：
        //   完整 chunk 可能几百字，前端展示太占地方。
        //   截断后只显示摘要，用户想看完整可以点 chunkId 查详情。
        response.setReferences(
                searchResults.stream()
                        .map(r -> new RagChatResponse.Reference(
                                r.getChunkId(),
                                r.getContent().length() > 100
                                        ? r.getContent().substring(0, 100) + "..."
                                        : r.getContent(),
                                r.getSource(),
                                r.getSimilarity()))
                        .collect(Collectors.toList())
        );

        // 填充 trace 剩余字段
        trace.setShortCircuited(false);                            // 走了完整流程，没短路
        trace.setAnswerLength(answer.length());                    // 回答字符数
        trace.setStepTimings(stepTimings);                         // 各步骤耗时明细
        trace.setTotalCostMs(System.currentTimeMillis() - totalStart);  // 总耗时
        response.setTrace(trace);

        // 打一条 info 日志，方便排查问题
        log.info("RAG 聊天完成，会话: {}, 引用: {} 个 chunk, 总耗时: {}ms",
                conversationId, searchResults.size(), trace.getTotalCostMs());

        return response;
    }

    /**
     * 调用大模型（非流式）。
     *
     * <h3>为什么单独抽成一个 private 方法</h3>
     * <ul>
     *   <li>chat() 方法已经很长了，抽出来让 chat() 更聚焦于"流程编排"</li>
     *   <li>以后如果想改成流式（SSE）或换模型，只改这一个方法</li>
     * </ul>
     *
     * <h3>和 EmbeddingService.embed() 的对比</h3>
     * 两者结构几乎一样（都是 RestClient 发 POST），区别在：
     * <ul>
     *   <li>请求体：embedding 用 {@code input}，chat 用 {@code messages}</li>
     *   <li>URL：embedding 是 {@code /embeddings}，chat 是 {@code /chat/completions}</li>
     *   <li>响应路径：embedding 是 {@code data[0].embedding}，chat 是 {@code choices[0].message.content}</li>
     * </ul>
     *
     * @param messages 完整的对话消息数组（system + 历史对话）
     * @return 模型生成的回答文本
     * @throws IllegalStateException 如果模型返回的格式异常
     */
    private String callChatModel(List<Map<String, String>> messages) {
        // 构造 RestClient，设置 base-url 和默认请求头。
        // 这里的 baseUrl 是 yml 里 llm.chat.base-url 的值（http://127.0.0.1:8080/v1）。
        RestClient restClient = restClientBuilder
                .baseUrl(chatModelProperties.baseUrl())
                .defaultHeader("Authorization", "Bearer " + chatModelProperties.apiKey())
                .defaultHeader("Content-Type", MediaType.APPLICATION_JSON_VALUE)
                .build();

        // 构造请求体（遵循 OpenAI Chat Completions API 规范）
        TokenBudgetSnapshot budgetSnapshot = tokenBudgetManager.requireMapMessages("handwritten-rag", messages, 0);
        Map<String, Object> requestBody = Map.of(
                "model", chatModelProperties.model(),
                // temperature 是 RAG 的关键参数！
                //   普通 chat 用 0.7（要创造性、灵活）
                //   RAG 用 0.1（要精确、稳定，不要创造性）
                //   为什么：RAG 的目标是"基于资料准确回答"，
                //          temperature 高了模型会"自由发挥"，可能编造资料里没有的内容
                "temperature", 0.1,
                "max_tokens", chatModelProperties.maxOutputTokens(),
                // stream=false 表示非流式：等模型一次性生成完再返回
                // 流式（stream=true）会逐 token 返回，适合做"打字机效果"
                // 当前接口是同步的，用非流式更简单
                "stream", false,
                "messages", messages
        );

        // 发送 POST 请求，拿到响应并解析成 JsonNode
        // 最终请求 URL = baseUrl + "/chat/completions"
        //            = http://127.0.0.1:8080/v1/chat/completions
        JsonNode response = restClient.post()
                .uri("/chat/completions")
                .body(requestBody)
                .retrieve()                    // 执行请求
                .body(JsonNode.class);          // 把响应体解析成 JsonNode（通用 JSON 树）

        tokenBudgetManager.recordOpenAiCompatibleUsage("handwritten-rag", response, budgetSnapshot);

        // 从响应里提取模型回答。
        //
        // OpenAI Chat Completions 响应结构：
        //   {
        //     "choices": [
        //       {
        //         "message": {
        //           "role": "assistant",
        //           "content": "年假天数根据工龄..."    ← 我们要的就是这个
        //         },
        //         "finish_reason": "stop"
        //       }
        //     ],
        //     ...
        //   }
        //
        // path("choices").path(0).path("message").path("content")
        // 就是逐层下钻：choices 数组 → 第 0 个 → message 对象 → content 字段
        JsonNode content = response
                .path("choices")
                .path(0)
                .path("message")
                .path("content");

        // 容错：如果模型返回的格式不对（比如 choices 是空数组），
        // content 会是 missing node，这时抛异常而不是返回 null。
        //
        // 为什么抛异常而不是返回空字符串：
        //   返回空字符串会让上层以为"模型回答了空内容"，问题被掩盖。
        //   抛异常会被 GlobalExceptionHandler 捕获，返回明确的 500 错误，
        //   方便排查（说明模型或网络出问题了）。
        if (content.isMissingNode() || !content.isTextual()) {
            throw new IllegalStateException("大模型响应格式异常：" + response);
        }

        return content.asText();
    }
}
