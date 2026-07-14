package com.example.aiagent.customer.rag;

import com.example.aiagent.customer.rag.config.CustomerRagRetrievalProperties;
import com.example.aiagent.customer.rag.dto.retrieval.CustomerKnowledgeRecallCandidate;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.stereotype.Service;

import java.util.List;

/**
 * 客服 RAG grounded answer 生成服务。
 *
 * <p>这个类负责把最终检索到的 chunk 打包成上下文，并调用 Spring AI {@link ChatClient}
 * 生成“只能基于引用来源回答”的客服答复。它不负责检索、不负责 RRF、不负责 citation 落库；
 * 这些由混合检索服务和 {@code CustomerKnowledgeRagService} 完成。</p>
 *
 * <p>为什么答案生成单独成类：
 * 后续 {@code agent/chat}、客服 Copilot、政务政策咨询都会复用同一套 grounded answer 规则。
 * 如果把 prompt 直接写在 Controller 或检索 Service 里，后续会出现多份不一致的 RAG 回答策略。</p>
 */
@Slf4j
@Service
public class CustomerKnowledgeRagAnswerService {

    private static final String HIT_STATUS_HIT = "HIT";

    private final CustomerRagRetrievalProperties retrievalProperties;
    private final ChatClient chatClient;

    /**
     * 构造 grounded answer 服务。
     *
     * @param retrievalProperties 上下文长度等 RAG 生成配置。
     * @param chatClientBuilder Spring AI 自动装配的 ChatClient.Builder。
     */
    public CustomerKnowledgeRagAnswerService(CustomerRagRetrievalProperties retrievalProperties,
                                             ChatClient.Builder chatClientBuilder) {
        // 第 1 步：保存检索配置。
        // maxContextChars 控制上下文最大长度，防止把过多 chunk 塞进模型。
        this.retrievalProperties = retrievalProperties;

        // 第 2 步：构造客服 RAG 专用 ChatClient。
        // defaultSystem 固定“只能基于资料回答”的约束，避免调用方每次忘记加系统提示。
        this.chatClient = chatClientBuilder
                .defaultSystem("""
                        你是智能客服知识库问答助手。
                        你必须只依据用户提供的【知识库资料】回答。
                        如果资料不足以回答，必须明确说明“当前知识库资料不足，需要转人工确认”。
                        不允许编造政策、流程、金额、时间、联系方式或承诺。
                        回答要简洁、可执行，并尽量引用资料中的条件、限制和下一步动作。
                        """)
                .build();
    }

    /**
     * 生成基于引用资料的回答。
     *
     * @param question 用户原始问题。
     * @param finalCandidates 已经过 RRF/Rerank 的最终候选。
     * @param hitStatus HIT / LOW_CONFIDENCE / NO_HIT。
     * @return 客服回答正文。
     */
    public String generateAnswer(String question,
                                 List<CustomerKnowledgeRecallCandidate> finalCandidates,
                                 String hitStatus) {
        // 第 1 步：非 HIT 直接兜底。
        // 没有可靠资料时不能让模型自由发挥，否则会产生客服业务风险。
        if (!HIT_STATUS_HIT.equals(hitStatus) || finalCandidates.isEmpty()) {
            return fallbackNoAnswer();
        }

        // 第 2 步：构造知识库上下文。
        // 每个候选都会带 [来源N] 标记，方便模型在回答中围绕来源组织内容。
        String context = buildContext(finalCandidates);

        // 第 3 步：构造用户提示词。
        // prompt 明确要求只基于资料回答，并要求资料不足时拒答。
        String userPrompt = """
                用户问题：
                %s

                【知识库资料】
                %s

                请基于以上资料回答用户问题：
                1. 如果资料能回答，给出明确结论和必要条件。
                2. 如果资料不足，不要猜测，说明需要转人工确认。
                3. 不要输出没有出现在资料中的政策或承诺。
                """.formatted(question, context);

        try {
            // 第 4 步：调用 Spring AI ChatClient。
            // ChatClient 封装了 OpenAI 协议请求、响应解析和模型配置，本项目已在前置阶段接入。
            String answer = chatClient.prompt()
                    .user(userPrompt)
                    .call()
                    .content();

            // 第 5 步：如果模型返回空字符串，回退到模板答案。
            // 这不是检索失败，而是生成阶段异常兜底。
            if (answer == null || answer.isBlank()) {
                return buildTemplateAnswer(question, finalCandidates);
            }

            // 第 6 步：返回模型生成结果。
            return answer;
        } catch (Exception exception) {
            // 第 7 步：模型不可用时降级为模板答案。
            // 本地开发经常没有启动 llama.cpp；RAG 检索能力不应因此完全不可测试。
            log.warn("Spring AI grounded answer 生成失败，降级为模板答案：{}", exception.getMessage());
            return buildTemplateAnswer(question, finalCandidates);
        }
    }

    private String buildContext(List<CustomerKnowledgeRecallCandidate> candidates) {
        // 第 1 步：初始化上下文缓冲区。
        StringBuilder context = new StringBuilder();

        // 第 2 步：读取最大上下文长度。
        int maxChars = retrievalProperties.getMaxContextChars();

        // 第 3 步：按最终排序拼接候选。
        for (int i = 0; i < candidates.size(); i++) {
            CustomerKnowledgeRecallCandidate candidate = candidates.get(i);

            // 第 4 步：构造单条来源文本。
            // 包含来源编号、文档、章节和正文，模型能更稳定地围绕资料回答。
            String block = """
                    [来源%s]
                    文档：%s
                    章节：%s
                    内容：%s

                    """.formatted(
                    i + 1,
                    nullToEmpty(candidate.getDocumentTitle()),
                    nullToEmpty(candidate.getSectionTitle()),
                    nullToEmpty(candidate.getContentText())
            );

            // 第 5 步：控制上下文总长度。
            // 超过上限后停止追加，避免 prompt 过长导致模型慢或截断。
            if (context.length() + block.length() > maxChars) {
                break;
            }

            // 第 6 步：追加来源块。
            context.append(block);
        }

        // 第 7 步：返回上下文。
        return context.toString();
    }

    private String buildTemplateAnswer(String question, List<CustomerKnowledgeRecallCandidate> candidates) {
        // 第 1 步：构造模板答案。
        // 模板答案仍然只使用检索到的资料，不进行任何外部推断。
        StringBuilder answer = new StringBuilder();
        answer.append("根据知识库资料，针对问题“").append(question).append("”，可参考以下内容：\n");

        // 第 2 步：逐条加入最终候选。
        for (int i = 0; i < candidates.size(); i++) {
            CustomerKnowledgeRecallCandidate candidate = candidates.get(i);
            answer.append(i + 1)
                    .append(". ")
                    .append(truncate(candidate.getContentText(), 220))
                    .append("（来源：")
                    .append(nullToEmpty(candidate.getDocumentTitle()))
                    .append(" / ")
                    .append(nullToEmpty(candidate.getSectionTitle()))
                    .append("）\n");
        }

        // 第 3 步：追加风险边界。
        answer.append("如以上资料未覆盖你的具体情况，需要转人工进一步确认。");

        // 第 4 步：返回模板答案。
        return answer.toString();
    }

    private String fallbackNoAnswer() {
        // 第 1 步：返回统一拒答话术。
        // 客服系统宁可转人工，也不能在没有来源时编造答案。
        return "根据现有客服知识库资料，未找到足够可靠的来源回答该问题。请转人工确认，避免误导用户。";
    }

    private String truncate(String text, int maxLength) {
        if (text == null || text.length() <= maxLength) {
            return text;
        }
        return text.substring(0, maxLength) + "...";
    }

    private String nullToEmpty(String value) {
        return value == null ? "" : value;
    }
}
