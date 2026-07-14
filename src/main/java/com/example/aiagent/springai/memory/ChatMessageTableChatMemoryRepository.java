package com.example.aiagent.springai.memory;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.example.aiagent.entity.ChatMessageEntity;
import com.example.aiagent.entity.ChatSessionEntity;
import com.example.aiagent.mapper.ChatMessageMapper;
import com.example.aiagent.mapper.ChatSessionMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.memory.ChatMemoryRepository;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.MessageType;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * 自定义 ChatMemoryRepository：复用现有 chat_message 表（第 3 阶段核心）。
 *
 * 职责：
 *   实现 Spring AI 的 {@link ChatMemoryRepository} 接口，底层复用项目已有的
 *   chat_message 表（MyBatis-Plus 操作）。这样 Spring AI 的 ChatMemory 体系和
 *   手写版 ConversationService 共享同一份数据，双轨记忆互通。
 *
 * 为什么自己写而不是用官方 JdbcChatMemoryRepository：
 *   - 官方 JdbcChatMemoryRepository 要新建 SPRING_AI_CHAT_MEMORY 表（独立表）
 *   - 那样会和现有 chat_message 表并存，两套记忆不互通
 *   - 本项目第 1 阶段已确立"双轨共享 ConversationService/chat_message"的设计
 *   - 自己实现 Repository，复用 chat_message，保持设计一致性
 *
 * 双轨互通的体现：
 *   手写版 /api/chat、/api/v2/chat 存的消息（通过 ConversationService）
 *   和 Spring AI 版 ChatMemory 存取的消息（通过本类），
 *   都落在同一张 chat_message 表，按 conversationId(sessionId) 隔离，互通。
 *
 * Message 类型映射（核心转换逻辑）：
 *   Spring AI Message     ↔    chat_message.role
 *   SystemMessage         ↔    system
 *   UserMessage           ↔    user
 *   AssistantMessage      ↔    assistant
 *   ToolResponseMessage   ↔    tool   （第 2 阶段工具调用后产生，本阶段开始需要处理）
 *
 * 协作：
 *   - ChatMessageMapper：读写 chat_message 表
 *   - ChatSessionMapper：会话存在性检查（saveAll 时校验）
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ChatMessageTableChatMemoryRepository implements ChatMemoryRepository {

    private final ChatMessageMapper chatMessageMapper;
    private final ChatSessionMapper chatSessionMapper;

    /**
     * 查询所有会话 ID（管理/统计用）。
     *
     * @return 所有 chat_session 的 id 列表
     */
    @Override
    public List<String> findConversationIds() {
        // 直接查 chat_session 表的所有主键（即 conversationId）。
        // 注意：这里只返回会话 id，不返回消息（消息太多）。
        return chatSessionMapper.selectList(null)
                .stream()
                .map(ChatSessionEntity::getId)
                .toList();
    }

    /**
     * 按 conversationId 查询历史消息（核心读路径）。
     *
     * MessageWindowChatMemory 会调这个方法加载历史，然后按 maxMessages 精确裁剪。
     *
     * 第 1 步：查 chat_message 表（按 sequenceNo 升序，保持对话顺序）。
     * 第 2 步：把每条记录的 role 映射成 Spring AI 对应的 Message 子类。
     *
     * @param conversationId 会话 ID（对应 chat_message.session_id）
     * @return 按时间顺序的 Message 列表
     */
    @Override
    public List<Message> findByConversationId(String conversationId) {
        // 第 1 步：查 chat_message 表。按 sequenceNo 升序保证对话顺序正确。
        List<ChatMessageEntity> entities = chatMessageMapper.selectList(
                new LambdaQueryWrapper<ChatMessageEntity>()
                        .eq(ChatMessageEntity::getSessionId, conversationId)
                        .orderByAsc(ChatMessageEntity::getSequenceNo)
        );

        // 第 2 步：role → Spring AI Message 子类映射。
        List<Message> messages = new ArrayList<>(entities.size());
        for (ChatMessageEntity entity : entities) {
            messages.add(toSpringAiMessage(entity.getRole(), entity.getContent()));
        }
        return messages;
    }

    /**
     * 批量保存消息（核心写路径）。
     *
     * MessageChatMemoryAdvisor 在每次请求后，会把本轮新增的消息通过这里持久化。
     *
     * 注意：Spring AI 的 Message 类型转回 role 字符串存库。
     * ToolResponseMessage 比较特殊（含多个 ToolResponse），本阶段简化处理为单个 tool 消息。
     *
     * @param conversationId 会话 ID
     * @param messages       要保存的消息列表
     */
    @Override
    public void saveAll(String conversationId, List<Message> messages) {
        if (messages == null || messages.isEmpty()) {
            return;
        }

        // 计算当前最大 sequenceNo，新消息接着编号（保持顺序）。
        long nextSeq = countMessages(conversationId) + 1;

        for (Message message : messages) {
            ChatMessageEntity entity = new ChatMessageEntity();
            entity.setSessionId(conversationId);
            entity.setRole(toRoleString(message));
            entity.setContent(message.getText());
            entity.setSequenceNo(nextSeq++);
            entity.setStatus("SUCCESS");
            entity.setCreatedAt(LocalDateTime.now());
            chatMessageMapper.insert(entity);
        }

        // 更新会话的 updatedAt（和手写版 ConversationService 行为一致）。
        ChatSessionEntity session = chatSessionMapper.selectById(conversationId);
        if (session != null) {
            session.setUpdatedAt(LocalDateTime.now());
            chatSessionMapper.updateById(session);
        }
    }

    /**
     * 删除某会话的所有消息（清理用）。
     *
     * @param conversationId 会话 ID
     */
    @Override
    public void deleteByConversationId(String conversationId) {
        chatMessageMapper.delete(
                new LambdaQueryWrapper<ChatMessageEntity>()
                        .eq(ChatMessageEntity::getSessionId, conversationId)
        );
    }

    /**
     * 统计某会话的消息数（用于 saveAll 计算 sequenceNo）。
     */
    private long countMessages(String conversationId) {
        return chatMessageMapper.selectCount(
                new LambdaQueryWrapper<ChatMessageEntity>()
                        .eq(ChatMessageEntity::getSessionId, conversationId)
        );
    }

    /**
     * role 字符串 → Spring AI Message 子类（读路径的转换）。
     *
     * 为什么需要类型映射：
     *   Spring AI 的 Message 是类型安全的体系（不同 role 用不同类）。
     *   chat_message 表只存 role 字符串。读出来要转成对应的 Message 子类，
     *   MessageWindowChatMemory 才能正确处理配对（特别是 tool 消息）。
     *
     * 注意 tool 消息：ToolResponseMessage 的构造较复杂（需要 ToolResponse 列表）。
     * 本阶段简化处理——把 tool role 的历史消息转成 AssistantMessage（带文本），
     * 保证不破坏配对且能正常回放。精确的 ToolResponseMessage 处理留后续优化。
     */
    private Message toSpringAiMessage(String role, String content) {
        return switch (role) {
            case "system" -> new SystemMessage(content);
            case "user" -> new UserMessage(content);
            case "assistant" -> new AssistantMessage(content);
            case "tool" -> new AssistantMessage(content);  // 简化：tool 历史转 assistant 文本
            default -> new UserMessage(content);           // 未知 role 兜底成 user
        };
    }

    /**
     * Spring AI Message → role 字符串（写路径的转换）。
     *
     * 用 MessageType 区分（Spring AI 2.0 的标准方式）。
     */
    private String toRoleString(Message message) {
        MessageType type = message.getMessageType();
        return switch (type) {
            case SYSTEM -> "system";
            case USER -> "user";
            case ASSISTANT -> "assistant";
            case TOOL -> "tool";
        };
    }
}
