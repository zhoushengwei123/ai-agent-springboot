package com.example.aiagent.springai.tool;

import com.example.aiagent.springai.chat.dto.SpringAiChatResponse;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.stereotype.Service;

/**
 * Spring AI 版工具调用聊天服务（第 2 阶段核心 —— ToolCallingAdvisor 实践）。
 *
 * 职责：
 *   用 ChatClient + @Tool 工具实现"带工具调用的聊天"，
 *   让模型自主决定何时调工具，ToolCallingAdvisor 自动管理调用循环。
 *
 * 和手写版 ToolCallingChatService 的对照（双轨并存）：
 *   ┌──────────────────────────────────────────────────────────────┐
 *   │ 手写版 ToolCallingChatService    Spring AI 版本类              │
 *   │   手动发请求带 tools schema       ChatClient.tools(beans)      │
 *   │   手动解析 tool_calls             ToolCallingAdvisor 自动解析  │
 *   │   手动调 toolRegistry.execute()   ToolCallingAdvisor 自动执行  │
 *   │   手动把结果拼回 messages         ToolCallingAdvisor 自动 re-enter │
 *   │   固定两轮（最多调一次工具）       自动循环直到模型给最终答案   │
 *   └──────────────────────────────────────────────────────────────┘
 *
 * ToolCallingAdvisor 的工作原理（第 2 阶段核心认知）：
 *   1. ChatClient 默认自动注册 ToolCallingAdvisor（一个 Advisor）
 *   2. 请求发给模型时，Advisor 把 tools schema 注入请求
 *   3. 模型返回 tool_calls 时，Advisor 拦截，执行对应 @Tool 方法
 *   4. 执行结果作为 tool 消息追加，Advisor 让 ChatClient re-enter（再调一次模型）
 *   5. 循环直到模型不再返回 tool_calls（给出最终答案）
 *
 *   ★ 这正是手写版 AgentExecutor 的 ReAct 循环做的事——
 *     Spring AI 把它框架化了。你的手写 ToolGateway 治理思想也和它一致：
 *     都是"把工具执行从执行器里解耦"。
 *
 * 关于治理融入（主纲方案 A 的落地）：
 *   手写版 ToolGateway 的治理（权限/校验/审计）如何在 Spring AI 版体现：
 *   - @Tool 方法本身可以加校验（参数校验、业务规则）
 *   - 工具执行的审计可通过自定义 ToolCallback 或 Observation 实现（本阶段先基础实现）
 *   - 动作型工具的人工审批在第 6 阶段用自定义 Advisor 实现
 *
 * 协作：
 *   - ChatClient.Builder：Spring AI 自动装配注入
 *   - SpringAiTools：承载 @Tool 注解的工具方法
 */
@Service
public class SpringAiToolChatService {

    /**
     * ChatClient 单例（构造时设默认 system）。
     * 和 SpringAiChatService 用同一个 ChatClient.Builder（同源配置）。
     */
    private final ChatClient chatClient;

    /**
     * @Tool 工具集合（getCurrentTime、calculate）。
     * 注册到 ChatClient 后，ToolCallingAdvisor 会自动发现这些 @Tool 方法。
     */
    private final SpringAiTools springAiTools;

    public SpringAiToolChatService(ChatClient.Builder chatClientBuilder,
                                   com.example.aiagent.config.ChatModelProperties chatModelProperties,
                                   SpringAiTools springAiTools) {
        this.springAiTools = springAiTools;
        // 复用手写版的 system prompt，保证双轨人设一致。
        this.chatClient = chatClientBuilder
                .defaultSystem(chatModelProperties.systemPrompt())
                .build();
    }

    /**
     * 带工具的聊天：模型自主决定是否调工具，ToolCallingAdvisor 管理循环。
     *
     * 对比手写版 ToolCallingChatService（固定两轮）：
     *   手写：发请求 → 看有没有 tool_calls → 调一次工具 → 再发一次 → 结束
     *   本版：ChatClient.tools(...).user(...).call() 一行，框架自动循环
     *
     * @param userMessage 用户问题
     * @return 模型最终答案（可能经过多次工具调用后得出）
     */
    public SpringAiChatResponse chatWithTools(String userMessage) {
        // ★ 核心调用：.tools(springAiTools) 把 @Tool 方法注册进去。
        //
        // 链路（ToolCallingAdvisor 在背后工作）：
        //   .prompt().user(msg)   构造请求
        //   .tools(springAiTools) 注册工具（Advisor 自动生成 schema）
        //   .call()               调模型
        //     └─ 如果模型返回 tool_calls：
        //        ToolCallingAdvisor 执行 @Tool 方法 → 结果喂回模型 → 再调（循环）
        //     └─ 直到模型给出最终答案
        //   .content()            取最终纯文本
        //
        // 注意：本阶段是单轮（无历史），多轮留第 3 阶段 ChatMemory。
        String answer = chatClient.prompt()
                .user(userMessage)
                .tools(springAiTools)
                .call()
                .content();

        return new SpringAiChatResponse(null, answer);
    }
}
