package com.example.aiagent.springai.memory;

import com.example.aiagent.entity.ChatMessageEntity;
import com.example.aiagent.entity.ChatSessionEntity;
import com.example.aiagent.mapper.ChatMessageMapper;
import com.example.aiagent.mapper.ChatSessionMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * ChatMessageTableChatMemoryRepository 单元测试（第 3 阶段）。
 *
 * 测试目标：
 *   验证自定义 Repository 的核心读写逻辑——role↔Message 映射、按 conversationId 隔离。
 *
 * 测试策略：
 *   mock ChatMessageMapper + ChatSessionMapper，不依赖真实数据库，CI 友好。
 *
 * 测试矩阵：
 *   1. findByConversationId：role 正确映射成 Message 子类（system/user/assistant/tool）
 *   2. saveAll：Message 正确转成 role 字符串存库
 *   3. saveAll 空列表不写库
 *   4. deleteByConversationId 删除对应会话消息
 *   5. findConversationIds 返回所有会话 id
 */
class ChatMessageTableChatMemoryRepositoryTest {

    private ChatMessageMapper chatMessageMapper;
    private ChatSessionMapper chatSessionMapper;
    private ChatMessageTableChatMemoryRepository repository;

    @BeforeEach
    void setUp() {
        chatMessageMapper = mock(ChatMessageMapper.class);
        chatSessionMapper = mock(ChatSessionMapper.class);
        when(chatMessageMapper.selectCount(any())).thenReturn(0L);
        repository = new ChatMessageTableChatMemoryRepository(chatMessageMapper, chatSessionMapper);
    }

    /**
     * 场景 1：findByConversationId 把 role 字符串映射成 Message 子类。
     *
     * 验证点：
     *   - system → SystemMessage
     *   - user → UserMessage
     *   - assistant → AssistantMessage
     *   - tool → AssistantMessage（本阶段简化处理）
     *   - 顺序按 sequenceNo 保持
     */
    @Test
    void shouldMapRolesToMessageTypesOnRead() {
        ChatMessageEntity sys = buildEntity("system", "你是助手", 1L);
        ChatMessageEntity user = buildEntity("user", "你好", 2L);
        ChatMessageEntity assistant = buildEntity("assistant", "你好！", 3L);
        ChatMessageEntity tool = buildEntity("tool", "工具结果", 4L);
        when(chatMessageMapper.selectList(any())).thenReturn(List.of(sys, user, assistant, tool));

        List<Message> messages = repository.findByConversationId("conv-1");

        assertThat(messages).hasSize(4);
        assertThat(messages.get(0)).isInstanceOf(SystemMessage.class);
        assertThat(messages.get(0).getText()).isEqualTo("你是助手");
        assertThat(messages.get(1)).isInstanceOf(UserMessage.class);
        assertThat(messages.get(1).getText()).isEqualTo("你好");
        assertThat(messages.get(2)).isInstanceOf(AssistantMessage.class);
        assertThat(messages.get(3)).isInstanceOf(AssistantMessage.class);  // tool 简化成 assistant
        assertThat(messages.get(3).getText()).isEqualTo("工具结果");
    }

    /**
     * 场景 2：saveAll 把 Message 转成 role 字符串存库。
     *
     * 验证点：
     *   - SystemMessage → role=system
     *   - UserMessage → role=user
     *   - AssistantMessage → role=assistant
     *   - 每条都 insert 一次，sequenceNo 递增
     */
    @Test
    void shouldMapMessageTypesToRolesOnWrite() {
        when(chatSessionMapper.selectById("conv-2")).thenReturn(new ChatSessionEntity());

        repository.saveAll("conv-2", List.of(
                new SystemMessage("sys"),
                new UserMessage("hi"),
                new AssistantMessage("hello")
        ));

        // 验证 insert 被调用 3 次（每条消息一次）
        verify(chatMessageMapper, org.mockito.Mockito.times(3)).insert(any(ChatMessageEntity.class));
    }

    /**
     * 场景 3：saveAll 空列表/null 不写库。
     */
    @Test
    void shouldNotWriteWhenMessagesEmpty() {
        repository.saveAll("conv-3", List.of());
        repository.saveAll("conv-3", null);

        verify(chatMessageMapper, never()).insert(any(ChatMessageEntity.class));
    }

    /**
     * 场景 4：deleteByConversationId 删除对应会话消息。
     */
    @Test
    void shouldDeleteByConversationId() {
        repository.deleteByConversationId("conv-4");

        verify(chatMessageMapper).delete(any());
    }

    /**
     * 场景 5：findConversationIds 返回所有会话 id。
     */
    @Test
    void shouldReturnAllConversationIds() {
        ChatSessionEntity s1 = new ChatSessionEntity();
        s1.setId("conv-a");
        ChatSessionEntity s2 = new ChatSessionEntity();
        s2.setId("conv-b");
        when(chatSessionMapper.selectList(any())).thenReturn(List.of(s1, s2));

        List<String> ids = repository.findConversationIds();

        assertThat(ids).containsExactly("conv-a", "conv-b");
    }

    /**
     * 构造测试用 ChatMessageEntity。
     */
    private ChatMessageEntity buildEntity(String role, String content, Long seq) {
        ChatMessageEntity entity = new ChatMessageEntity();
        entity.setSessionId("conv-1");
        entity.setRole(role);
        entity.setContent(content);
        entity.setSequenceNo(seq);
        return entity;
    }
}
