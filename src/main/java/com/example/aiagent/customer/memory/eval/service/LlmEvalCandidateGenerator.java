package com.example.aiagent.customer.memory.eval.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.example.aiagent.config.ChatModelProperties;
import com.example.aiagent.customer.memory.entity.CsCustomerMemoryEventEntity;
import com.example.aiagent.customer.memory.eval.entity.CsMemoryEvalDatasetEntity;
import com.example.aiagent.customer.memory.eval.entity.CsMemoryEvalItemEntity;
import com.example.aiagent.customer.memory.eval.mapper.CsMemoryEvalDatasetMapper;
import com.example.aiagent.customer.memory.eval.mapper.CsMemoryEvalItemMapper;
import com.example.aiagent.customer.memory.mapper.CsCustomerMemoryEventMapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * LLM 评测候选生成器（阶段 I）。
 *
 * <p><b>职责</b>：读取已沉淀的记忆事件（seed 或生产数据），用 LLM 为每条事件生成一条
 * 「客户可能怎么问」的自然语言 query，落 {@code cs_memory_eval_item}，作为评测数据集。</p>
 *
 * <h3>为什么用 LLM 生成而不是手写</h3>
 * <ul>
 *   <li>手写 20+ 条 query 耗时，且容易陷入"程序员视角"（用关键词而非自然语言）；</li>
 *   <li>LLM 基于"事件 content"生成 query，语义上天然对应——事件就是该 query 的 ground truth；</li>
 *   <li>LLM 能生成多样的表达（"我之前那个退货""上周说的售后单""我之前问过的订单"），覆盖召回的语义盲区。</li>
 * </ul>
 *
 * <h3>为什么 expected_event_ids = 该事件 id</h3>
 * <p>query 是基于事件 content 生成的，语义上该事件就是 ground truth。人工抽检环节修正
 * LLM 偏差（如 query 太宽泛导致多事件都算正确时，补充 expectedEventIds）。</p>
 *
 * <h3>失败处理</h3>
 * <p>单条事件生成失败不中断整批（continue），最后返回成功条数。LLM 整体不可用时返回 0，
 * 调用方（Controller）提示用户检查 llama-server 是否启动。</p>
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class LlmEvalCandidateGenerator {

    private final ChatClient.Builder chatClientBuilder;
    private final ChatModelProperties chatModelProperties;
    private final ObjectMapper objectMapper;
    private final CsCustomerMemoryEventMapper eventMapper;
    private final CsMemoryEvalDatasetMapper datasetMapper;
    private final CsMemoryEvalItemMapper itemMapper;

    /**
     * 生成评测数据集。
     *
     * @param tenantId   租户 ID
     * @param customerId 限定客户 ID（可空：null 表示取该租户所有有 customerId 的事件）
     * @param limit      最多基于多少条事件生成（避免事件过多拖慢）
     * @param datasetName 数据集名称
     * @return 生成并落库的 item 条数
     */
    public int generateDataset(Long tenantId, Long customerId, int limit, String datasetName) {
        // 第 1 步：创建数据集记录。
        CsMemoryEvalDatasetEntity dataset = new CsMemoryEvalDatasetEntity();
        dataset.setTenantId(tenantId);
        dataset.setName(StringUtils.hasText(datasetName) ? datasetName : "LLM 生成数据集 " + LocalDateTime.now());
        dataset.setDescription("基于已沉淀记忆事件，由 LLM 自动生成的评测 query");
        dataset.setSourceType("llm-generated");
        dataset.setItemCount(0);
        dataset.setCreatedAt(LocalDateTime.now());
        dataset.setUpdatedAt(LocalDateTime.now());
        datasetMapper.insert(dataset);
        Long datasetId = dataset.getId();

        // 第 2 步：读取事件素材（按时间倒序，取最近 limit 条）。
        LambdaQueryWrapper<CsCustomerMemoryEventEntity> wrapper = new LambdaQueryWrapper<CsCustomerMemoryEventEntity>()
                .eq(CsCustomerMemoryEventEntity::getTenantId, tenantId)
                .isNull(CsCustomerMemoryEventEntity::getArchivedAt)
                .orderByDesc(CsCustomerMemoryEventEntity::getCreatedAt)
                .last("LIMIT " + Math.max(1, Math.min(limit, 100)));
        if (customerId != null) {
            wrapper.eq(CsCustomerMemoryEventEntity::getCustomerId, customerId);
        }
        List<CsCustomerMemoryEventEntity> events = eventMapper.selectList(wrapper);

        if (events.isEmpty()) {
            log.warn("没有可用的事件素材：tenantId={}, customerId={}", tenantId, customerId);
            return 0;
        }

        // 第 3 步：逐条事件生成 query 并落 item。
        int success = 0;
        for (CsCustomerMemoryEventEntity event : events) {
            try {
                String query = generateQueryForEvent(event);
                if (!StringUtils.hasText(query)) {
                    continue;
                }
                CsMemoryEvalItemEntity item = new CsMemoryEvalItemEntity();
                item.setDatasetId(datasetId);
                item.setTenantId(tenantId);
                item.setCustomerId(event.getCustomerId());
                item.setQueryText(query);
                item.setExpectedEventIds(new Long[]{event.getId()});  // 该事件就是 ground truth
                item.setScenario(mapScenario(event.getEventType()));
                item.setNote("auto-generated from eventId=" + event.getId());
                item.setCreatedAt(LocalDateTime.now());
                itemMapper.insert(item);
                success++;
            } catch (Exception e) {
                log.warn("事件 {} 的 query 生成失败，跳过", event.getId(), e);
            }
        }

        // 第 4 步：回填 dataset 的 itemCount。
        dataset.setItemCount(success);
        dataset.setUpdatedAt(LocalDateTime.now());
        datasetMapper.updateById(dataset);

        log.info("评测数据集生成完成：datasetId={}, 事件素材={}, 成功生成={}",
                datasetId, events.size(), success);
        return success;
    }

    /**
     * 调 LLM 为单条事件生成自然语言 query。
     *
     * <p>prompt 设计要点：
     * <ul>
     *   <li>给 LLM 事件 content + event_type，让它"扮演客户"提问；</li>
     *   <li>强调用"模糊表达"（我之前那个 / 上次说的），覆盖跨会话语义召回场景；</li>
     *   <li>输出严格 JSON：{"query":"..."}，便于解析。</li>
     * </ul>
     */
    private String generateQueryForEvent(CsCustomerMemoryEventEntity event) {
        String prompt = """
                你是一个客服系统的用户。系统里记录了这样一个历史事件：
                ---
                事件类型：%s
                事件内容：%s
                ---
                请你"扮演这个用户"，在<b>新的一次对话里</b>用自然语言向客服提起这件事。
                要求：
                1. 用第一人称，像真实客户那样说话（可以用"我之前那个""上次说的""我之前问过的"等模糊表达）。
                2. 不要直接复述事件内容，而是用你的话<bf>提及</bf>这件事（例如事件是"创建了售后单 AS-001"，
                   你可以说"我上次申请的那个退换货后来怎么样了"）。
                3. 只输出严格 JSON：{"query":"你的提问"}，不要任何其它文字。

                """.formatted(event.getEventType(), event.getContent());

        String result = chatClientBuilder.build()
                .prompt()
                .system("你是测试数据生成助手。" + chatModelProperties.systemPrompt())
                .user(prompt)
                .call()
                .content();
        return parseQuery(result);
    }

    /** 从 LLM 输出里提取 query 字段（容错 markdown / 多余文本）。 */
    private String parseQuery(String content) {
        if (!StringUtils.hasText(content)) {
            return null;
        }
        try {
            String trimmed = content.trim();
            // 去 markdown 代码块。
            if (trimmed.startsWith("```")) {
                trimmed = trimmed.replaceAll("^```\\w*\\n?", "").replaceAll("\\n?```$", "").trim();
            }
            int start = trimmed.indexOf('{');
            int end = trimmed.lastIndexOf('}');
            if (start >= 0 && end > start) {
                trimmed = trimmed.substring(start, end + 1);
            }
            JsonNode node = objectMapper.readTree(trimmed);
            String query = node.path("query").asText("").trim();
            // 过滤明显异常输出（空或太长）。
            if (query.isEmpty() || query.length() > 200) {
                return null;
            }
            return query;
        } catch (Exception e) {
            log.warn("query 解析失败：content={}", content, e);
            return null;
        }
    }

    /** event_type → 场景标签映射（用于按场景分组统计指标）。 */
    private String mapScenario(String eventType) {
        if (eventType == null) {
            return "unknown";
        }
        return switch (eventType) {
            case "ORDER_QUERIED" -> "order-query";
            case "RETURN_ELIGIBILITY_CHECKED" -> "return-check";
            case "BUSINESS_ACTION_EXECUTED" -> "business-action";
            case "HIGH_RISK_COMPLAINT" -> "risk-complaint";
            default -> eventType.toLowerCase();
        };
    }
}
