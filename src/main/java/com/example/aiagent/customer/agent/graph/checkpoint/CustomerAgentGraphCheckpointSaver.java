package com.example.aiagent.customer.agent.graph.checkpoint;

import org.bsc.langgraph4j.RunnableConfig;
import org.bsc.langgraph4j.checkpoint.AbstractCheckpointSaver;
import org.bsc.langgraph4j.checkpoint.Checkpoint;
import org.springframework.stereotype.Component;

import java.util.LinkedList;

/**
 * 阶段 5.7 客服 AgentGraph 的 LangGraph4j checkpoint saver 适配器。
 *
 * <p>这个类是 LangGraph4j 框架要求的协议适配器，把「按 threadId 读写一组 checkpoint」
 * 委托给 {@link CustomerAgentGraphCheckpointStore} 落到现有 {@code agent_run.messages_snapshot} 字段。</p>
 *
 * <p>和阶段 7 workflow 包的 {@code OrderRefundWorkflowCheckpointSaver} 结构完全一致：
 * 同样继承 {@link AbstractCheckpointSaver}，同样用 threadId↔runId 映射，
 * 同样把 checkpoint 链序列化到 {@code agent_run.messages_snapshot}。
 * 区别只在于它服务的是客服 AgentGraph（5.7）而非退款 workflow（阶段 7）。</p>
 *
 * <p>为什么 5.7 不复用 workflow 的 Saver 而要新建一个：
 * 两个图各自编译（不同 graphId、不同 interruptBefore 配置），
 * Saver 本身无状态但绑定的 Store 是不同 Bean；
 * 分开建便于后续两个图独立演化（例如 5.7 可能要保留最终 checkpoint 用于审计回放，
 * 而 workflow 的 {@code releaseCheckpoints} 会清空 checkpoint）。</p>
 */
@Component
public class CustomerAgentGraphCheckpointSaver extends AbstractCheckpointSaver {

    private final CustomerAgentGraphCheckpointStore checkpointStore;

    /**
     * 注入真正负责落库的 Store。
     *
     * @param checkpointStore 项目内部和数据库打交道的持久化实现。
     */
    public CustomerAgentGraphCheckpointSaver(CustomerAgentGraphCheckpointStore checkpointStore) {
        this.checkpointStore = checkpointStore;
    }

    @Override
    protected LinkedList<Checkpoint> loadCheckpoints(RunnableConfig config) {
        // LangGraph4j 恢复执行前会先调这里，把 threadId 对应的 checkpoint 链读回来。
        return checkpointStore.loadCheckpoints(resolveRunId(config));
    }

    @Override
    protected void insertedCheckpoint(RunnableConfig config, LinkedList<Checkpoint> checkpoints, Checkpoint checkpoint) {
        // 图新增 checkpoint 时立即持久化，保证中断后可从最近状态恢复。
        checkpointStore.saveCheckpoints(resolveRunId(config), checkpoints);
    }

    @Override
    protected void updatedCheckpoint(RunnableConfig config, LinkedList<Checkpoint> checkpoints, Checkpoint checkpoint) {
        // 图更新已有 checkpoint 时同样覆盖保存。
        checkpointStore.saveCheckpoints(resolveRunId(config), checkpoints);
    }

    @Override
    protected Tag releaseCheckpoints(RunnableConfig config, LinkedList<Checkpoint> checkpoints) {
        // 图执行完成后释放 checkpoint。
        // 这里保留 checkpoint 链（不像 workflow 那样清空），让审计可以回放完整执行轨迹。
        Long runId = resolveRunId(config);
        Tag tag = new Tag(threadId(config), checkpoints);
        // 5.7 选择保留 checkpoint 用于审计回放，不清空 messages_snapshot。
        // 如果后续需要清理，可以改成 checkpointStore.saveCheckpoints(runId, new LinkedList<>());
        checkpointStore.saveCheckpoints(runId, checkpoints);
        return tag;
    }

    /**
     * 把 LangGraph4j 的 threadId 还原成项目里的 runId。
     *
     * <p>threadId 在 {@code runnableConfig(runId)} 构造时被设置为 runId 的字符串形式，
     * 这里反向解析。一旦不是合法数字直接抛错，不允许静默兜底（防止 checkpoint 写错行）。</p>
     */
    private Long resolveRunId(RunnableConfig config) {
        String threadId = threadId(config);
        try {
            return Long.parseLong(threadId);
        } catch (NumberFormatException exception) {
            throw new IllegalArgumentException("AgentGraph threadId 不是合法 runId：" + threadId, exception);
        }
    }
}
