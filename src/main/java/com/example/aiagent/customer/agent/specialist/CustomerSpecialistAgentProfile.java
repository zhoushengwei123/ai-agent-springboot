package com.example.aiagent.customer.agent.specialist;

import com.example.aiagent.customer.agent.orchestration.CustomerAgentRole;
import com.example.aiagent.customer.agent.orchestration.CustomerTaskType;

import java.util.List;
import java.util.Set;

/**
 * 领域 SpecialistAgent 的不可变能力协议。
 *
 * <p>本项目不把“换一段 Prompt”误称为多 Agent。一个角色至少要同时拥有：可处理的任务类型、
 * 后端下发的工具白名单、独立的执行约束和输出要求。本 record 只描述该协议，真正的工具授权仍由
 * {@code CustomerTaskDispatcher} 在 Java 中二次校验，模型永远不能通过本对象给自己加工具。</p>
 *
 * <p>当前多个角色可以共用同一个 ChatModel；这是成本上的刻意选择。专业化来自权限和数据边界，
 * 后续只有在评测显示某一域需要时，才替换该角色的模型或增加专属知识空间。</p>
 *
 * @param role 后端定义的领域角色。
 * @param supportedTaskTypes 该角色可处理的受控任务类型。
 * @param requiredToolNames 角色完成任务可能使用的工具名，仅供协议核对和 trace 展示。
 * @param executionInstruction 进入模型前附加的角色约束，不能替代工具白名单。
 */
public record CustomerSpecialistAgentProfile(
        CustomerAgentRole role,
        Set<CustomerTaskType> supportedTaskTypes,
        List<String> requiredToolNames,
        String executionInstruction
) {
}
