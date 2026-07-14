package com.example.aiagent.tool;

import com.example.aiagent.dto.SearchResult;
import com.example.aiagent.service.HybridSearchService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 知识库查询工具（第六阶段步骤 3 新增）。
 *
 * 作用：
 *   让 RAG 知识库能被大模型当成一个普通工具来调用。这是"业务流程 Agent"的核心能力——
 *   大模型可以在多步任务里组合：查数据库（queryUserById）+ 查知识库（queryKnowledge）
 *   + 发通知（sendNotification）。
 *
 * ★ 判断主体澄清（避免概念混淆）：
 *   "要不要查知识库"这个判断，是大模型做的，不是 Agent 框架做的。
 *   Agent 框架（AgentExecutor）本身没有思考能力，它只是一个循环调度器：
 *     - 大模型在每一轮看完 messages + 工具 description，在 tool_calls 里返回决定
 *     - AgentExecutor 只是执行这个决定（调工具、拿结果、把结果塞回 messages）
 *     - 再进入下一轮，让大模型基于新结果重新判断"信息够不够"
 *   所以本工具的 description 写得好不好，直接决定大模型选得准不准——
 *   这就是"工具描述工程"的本质。
 *
 * 设计思路：
 *   和第五阶段的 RagChatService 区别：
 *     RagChatService 是"专用 RAG 接口"——用户问问题 → 直接检索 → 直接回答，
 *     模型只被调用一次，没有"先查别的再看要不要查知识库"的余地。
 *     KnowledgeQueryTool 是"通用工具"——大模型可以在 Agent 循环里多轮判断要不要查，
 *     也能先查数据库再查知识库，把两个结果整合起来回答。
 *
 *   好处：
 *     1. 大模型能在多步任务里"按需查知识库"，不是每次都查
 *     2. 大模型能把知识库结果和数据库结果组合起来回答
 *     3. 复用第五阶段的 HybridSearchService（向量 + BM25 + RRF + Rerank 全套）
 *
 * 协作：
 *   HybridSearchService：执行混合检索（向量 + 关键词 + RRF + Rerank）
 *   ObjectMapper：把检索结果格式化成 JSON 字符串返回给模型
 *
 * 安全边界：
 *   这是查询型工具（isActionTool=false），无副作用，可以直接执行。
 *   参数 query 必须做长度限制（防 Prompt 注入 + 防 token 爆炸）。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class KnowledgeQueryTool implements AiTool {

    /** 单次查询最大字符数（防超长输入）。 */
    private static final int MAX_QUERY_LENGTH = 500;

    /** 默认 topK（每次检索返回的 chunk 数量）。 */
    private static final int DEFAULT_TOP_K = 3;

    /** topK 上限（防模型生成超大 topK 拖垮检索）。 */
    private static final int MAX_TOP_K = 5;

    private final HybridSearchService hybridSearchService;
    private final ObjectMapper objectMapper;

    @Override
    public String name() {
        return "queryKnowledge";
    }

    @Override
    public String description() {
        // description 写得越具体，模型越能正确选择这个工具。
        // 明确告诉模型：这是查"企业知识库"，不是查数据库用户。
        return "查询企业知识库（员工手册、考勤制度、请假制度、报销制度、售后退款规则、客户通知模板等）。"
                + "当用户询问公司制度、年假天数、报销流程、考勤规则、薪酬福利、售后退款条件、客户通知措辞等问题时使用。"
                + "不要用本工具查询用户资料（用 queryUserById）或订单状态（用 queryOrderStatus）。";
    }

    @Override
    public Map<String, Object> parametersSchema() {
        return Map.of(
                "type", "object",
                "properties", Map.of(
                        "query", Map.of(
                                "type", "string",
                                "description", "要查询的问题，例如'年假有几天'或'报销审批流程'"
                        ),
                        "topK", Map.of(
                                "type", "integer",
                                "description", "返回的检索结果数量，默认 3，最大 5",
                                "default", DEFAULT_TOP_K
                        )
                ),
                "required", List.of("query"),
                "additionalProperties", false
        );
    }

    /**
     * 执行知识库查询。
     *
     * 流程：
     *   1. 读取并校验 query（非空、长度限制）
     *   2. 读取并校验 topK（默认 3，最大 5）
     *   3. 调用 HybridSearchService 做混合检索（向量 + BM25 + RRF + Rerank）
     *   4. 把结果格式化成 JSON 返回给模型
     *
     * 异常处理：
     *   校验失败抛 IllegalArgumentException（ToolRegistry 会转成错误 Observation 喂回模型）。
     *   检索失败抛运行时异常（Agent 会自愈，换策略或放弃）。
     */
    @Override
    public String execute(JsonNode arguments) {
        // 第 1 步：读取 query 并校验
        String query = arguments.path("query").asText("").trim();
        if (!StringUtils.hasText(query)) {
            throw new IllegalArgumentException("queryKnowledge 工具缺少必填参数 query");
        }
        if (query.length() > MAX_QUERY_LENGTH) {
            throw new IllegalArgumentException(
                    "queryKnowledge 工具参数 query 长度不能超过 " + MAX_QUERY_LENGTH);
        }

        // 第 2 步：读取 topK 并校验（不传用默认值，超过上限截断）
        int topK = arguments.path("topK").asInt(DEFAULT_TOP_K);
        if (topK < 1) {
            topK = DEFAULT_TOP_K;
        }
        if (topK > MAX_TOP_K) {
            topK = MAX_TOP_K;
        }

        // 第 3 步：调用混合检索（复用第五阶段的完整 RAG 检索链路）
        log.info("知识库查询 query='{}', topK={}", query, topK);
        List<SearchResult> results = hybridSearchService.search(query, topK);

        // 第 4 步：格式化结果
        return formatResults(query, results);
    }

    /**
     * 把检索结果格式化成模型可读的 JSON。
     *
     * 结构：
     *   {
     *     "query": "年假有几天",
     *     "found": true,
     *     "count": 3,
     *     "results": [
     *       {
     *         "source": "员工手册 - 请假制度 - 年假",
     *         "content": "工作满 1 年 5 天...",
     *         "similarity": 0.85
     *       }
     *     ]
     *   }
     *
     * 找不到结果时返回 found=false，让模型知道"知识库里没有"。
     */
    private String formatResults(String query, List<SearchResult> results) {
        Map<String, Object> output = new LinkedHashMap<>();
        output.put("query", query);
        output.put("found", results != null && !results.isEmpty());
        output.put("count", results == null ? 0 : results.size());

        if (results != null && !results.isEmpty()) {
            List<Map<String, Object>> items = new java.util.ArrayList<>();
            for (int i = 0; i < results.size(); i++) {
                SearchResult r = results.get(i);
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("rank", i + 1);
                item.put("source", r.getSource());
                item.put("content", r.getContent());
                item.put("similarity", Math.round(r.getSimilarity() * 10000) / 10000.0);
                items.add(item);
            }
            output.put("results", items);
        }

        try {
            return objectMapper.writeValueAsString(output);
        } catch (Exception e) {
            throw new IllegalStateException("知识库查询结果序列化失败", e);
        }
    }
}
