package com.example.aiagent.config;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * Agent 相关配置。
 *
 * 对应 application.yml 里的 agent 节点。
 *
 * 作用边界：
 *   只负责 ReAct Agent 的"循环控制参数"，不负责工具本身的配置（工具配置归 ToolRegistry），
 *   也不负责模型本身的配置（模型配置归 ChatModelProperties）。
 *
 * 协作：
 *   被 AgentExecutor 读取，决定循环什么时候停、单步超时多久。
 *
 * 设计原则：
 *   任何影响"系统会不会失控"的参数（循环上限、单步超时）必须可配置 + 有合理默认值。
 *   这是企业 Agent 和玩具 Agent 的本质区别——前者永远有"刹车"。
 */
@Validated
@ConfigurationProperties(prefix = "agent")
public class AgentProperties {

    /**
     * 最大循环次数（最关键的安全阀）。
     *
     * 含义：ReAct 循环最多执行多少轮 Thought → Action → Observation。
     *       到达上限后即使模型还想继续，也强制收尾。
     *
     * 为什么必须要有这个上限：
     *   1. 防死循环：模型可能陷入"反复查同一份数据"或"自己跟自己绕圈"，
     *      没有上限会把整个推理过程拖死，把 token 烧光。
     *   2. 防发散：即使用更强的本地模型，复杂任务也可能越想越远，
     *      最后输出离题。
     *   3. 防恶意诱导：用户可能用 Prompt 故意诱导模型无限调用工具。
     *
     * 经验值：
     *   6-8   单步任务足够（查个状态、发个通知）。
     *   10-15 复杂多步任务（写代码、跑数据分析）。
     *   学习阶段默认 8，覆盖你目前所有 demo。
     */
    @Min(value = 1, message = "max-iterations 不能小于 1")
    @Max(value = 30, message = "max-iterations 不能大于 30，超过说明任务不该用 ReAct 解决")
    private int maxIterations = 8;

    /**
     * 是否在循环里允许执行动作型工具。
     *
     * 含义：
     *   false（默认、推荐）：循环里只执行查询型工具（queryUserById / queryOrderStatus / calculate / getCurrentTime）。
     *                       触发动作型工具（sendNotification）时，不执行，立即创建 pending_action 并结束循环。
     *   true：循环里允许直接执行动作型工具（有副作用，不推荐学习阶段开启）。
     *
     * 为什么默认 false：
     *   你在第三阶段 ToolCallingChatService 里已经立了"动作型工具必须人工确认"的规矩。
     *   Agent 的多步循环不能破坏这条规矩——否则 Agent 一边自己循环，
     *   一边给客户狂发通知，业务后果不可控。
     *
     *   "确认后恢复循环"的能力留到第六阶段步骤 2（状态管理），
     *   本步骤先做"拦截即停止"。
     */
    private boolean allowActionToolInLoop = false;

    /**
     * ★ 步骤 2 新增：滑动窗口大小（压缩后保留最近几轮 Action+Observation）。
     *
     * 含义：messages 累积到一定程度后，只保留最近 keepLastTurns 轮的上下文，
     *       更早的（成对）丢弃，防止 token 爆炸。
     *
     * 默认 4：保留最近 4 轮（约 8 条消息），更早的成对丢弃。
     *
     * 经验值：
     *   2-3  保守压缩，最省 token，但模型可能丢失早期重要信息
     *   4-6  平衡（推荐）
     *   8+   接近不压缩，靠 maxIterations 控制总量
     *
     * 注意：system prompt 和原始 user 问题永远不压缩（任务定义不能丢）。
     */
    @Min(value = 1, message = "keep-last-turns 不能小于 1")
    private int keepLastTurns = 4;

    public int getMaxIterations() {
        return maxIterations;
    }

    public void setMaxIterations(int maxIterations) {
        this.maxIterations = maxIterations;
    }

    public boolean isAllowActionToolInLoop() {
        return allowActionToolInLoop;
    }

    public void setAllowActionToolInLoop(boolean allowActionToolInLoop) {
        this.allowActionToolInLoop = allowActionToolInLoop;
    }

    public int getKeepLastTurns() {
        return keepLastTurns;
    }

    public void setKeepLastTurns(int keepLastTurns) {
        this.keepLastTurns = keepLastTurns;
    }
}
