package com.example.aiagent.springai.multiagent;

import org.bsc.langgraph4j.RunnableConfig;
import org.bsc.langgraph4j.checkpoint.AbstractCheckpointSaver;
import org.bsc.langgraph4j.checkpoint.Checkpoint;
import org.springframework.stereotype.Component;

import java.util.LinkedList;

/**
 * 第九阶段多 Agent 图的 LangGraph4j checkpoint saver 适配器。
 *
 * <p>作用和第七阶段一样：
 * LangGraph4j 只认 `threadId -> checkpoints`，而本项目实际要把它映射到 `agent_run.id`。
 * 这一层只负责协议适配，不负责业务解释。
 */
@Component
public class MultiAgentCheckpointSaver extends AbstractCheckpointSaver {

    private final MultiAgentCheckpointStore checkpointStore;

    public MultiAgentCheckpointSaver(MultiAgentCheckpointStore checkpointStore) {
        this.checkpointStore = checkpointStore;
    }

    @Override
    protected LinkedList<Checkpoint> loadCheckpoints(RunnableConfig config) {
        return checkpointStore.loadCheckpoints(resolveRunId(config));
    }

    @Override
    protected void insertedCheckpoint(RunnableConfig config, LinkedList<Checkpoint> checkpoints, Checkpoint checkpoint) {
        checkpointStore.saveCheckpoints(resolveRunId(config), checkpoints);
    }

    @Override
    protected void updatedCheckpoint(RunnableConfig config, LinkedList<Checkpoint> checkpoints, Checkpoint checkpoint) {
        checkpointStore.saveCheckpoints(resolveRunId(config), checkpoints);
    }

    @Override
    protected Tag releaseCheckpoints(RunnableConfig config, LinkedList<Checkpoint> checkpoints) {
        Long runId = resolveRunId(config);
        Tag tag = new Tag(threadId(config), checkpoints);
        checkpointStore.saveCheckpoints(runId, new LinkedList<>());
        return tag;
    }

    private Long resolveRunId(RunnableConfig config) {
        String threadId = threadId(config);
        try {
            return Long.parseLong(threadId);
        } catch (NumberFormatException exception) {
            throw new IllegalArgumentException("多 Agent threadId 不是合法 runId：" + threadId, exception);
        }
    }
}
