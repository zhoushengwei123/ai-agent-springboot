package com.example.aiagent.springai.workflow;

import org.bsc.langgraph4j.RunnableConfig;
import org.bsc.langgraph4j.checkpoint.AbstractCheckpointSaver;
import org.bsc.langgraph4j.checkpoint.Checkpoint;
import org.springframework.stereotype.Component;

import java.util.LinkedList;

/**
 * LangGraph4j 的 checkpoint saver 适配器。
 *
 * <p>LangGraph4j 只要求“按 threadId 读写一组 checkpoint”；
 * 至于 threadId 对应数据库哪一行、序列化放哪个字段，框架并不关心。
 * 这正好给了我们把 checkpoint 落到现有 `agent_run` 的机会。</p>
 */
@Component
public class OrderRefundWorkflowCheckpointSaver extends AbstractCheckpointSaver {

    private final OrderRefundWorkflowCheckpointStore checkpointStore;

    /**
     * 注入真正负责落库的 Store。
     *
     * Saver 是 LangGraph4j 要求的协议适配器；
     * Store 是项目内部真正和数据库打交道的持久化实现。
     */
    public OrderRefundWorkflowCheckpointSaver(OrderRefundWorkflowCheckpointStore checkpointStore) {
        this.checkpointStore = checkpointStore;
    }

    @Override
    protected LinkedList<Checkpoint> loadCheckpoints(RunnableConfig config) {
        // LangGraph4j 恢复执行前会先调这里，把 threadId 对应的 checkpoint 链读回来。
        return checkpointStore.loadCheckpoints(resolveRunId(config));
    }

    @Override
    protected void insertedCheckpoint(RunnableConfig config, LinkedList<Checkpoint> checkpoints, Checkpoint checkpoint) {
        // 图新增 checkpoint 时立即持久化，保证中断后可以从最近状态恢复。
        checkpointStore.saveCheckpoints(resolveRunId(config), checkpoints);
    }

    @Override
    protected void updatedCheckpoint(RunnableConfig config, LinkedList<Checkpoint> checkpoints, Checkpoint checkpoint) {
        // 图更新已有 checkpoint 时同样要覆盖保存，否则数据库里的状态会落后于内存状态。
        checkpointStore.saveCheckpoints(resolveRunId(config), checkpoints);
    }

    @Override
    protected Tag releaseCheckpoints(RunnableConfig config, LinkedList<Checkpoint> checkpoints) {
        Long runId = resolveRunId(config);
        // 图执行完成后释放 checkpoint。
        // 这里顺手把数据库中的 checkpoint 清空，表示这条 run 已经不再需要恢复链。
        Tag tag = new Tag(threadId(config), checkpoints);
        checkpointStore.saveCheckpoints(runId, new LinkedList<>());
        return tag;
    }

    /**
     * 把 LangGraph4j 的 threadId 还原成项目里的 runId。
     *
     * 这是整个“图线程 <-> agent_run”映射的唯一入口，
     * 所以一旦 threadId 不是合法数字，直接抛错，不允许静默兜底。
     */
    private Long resolveRunId(RunnableConfig config) {
        String threadId = threadId(config);
        try {
            return Long.parseLong(threadId);
        } catch (NumberFormatException exception) {
            throw new IllegalArgumentException("Workflow threadId 不是合法 runId：" + threadId, exception);
        }
    }
}
