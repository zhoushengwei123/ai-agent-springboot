package com.example.aiagent.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.example.aiagent.config.ChatModelProperties;
import com.example.aiagent.entity.ChatMessageEntity;
import com.example.aiagent.entity.ChatSessionEntity;
import com.example.aiagent.mapper.ChatMessageMapper;
import com.example.aiagent.mapper.ChatSessionMapper;
import com.example.aiagent.model.ChatMessage;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

/**
 * 数据库版会话服务。
 *
 * 和上一版内存 Map 相比，这个版本会把会话和消息保存到数据库。
 * 应用重启后，聊天历史仍然存在。
 */
@Service
@RequiredArgsConstructor
public class ConversationService {

    private static final int MAX_HISTORY_MESSAGES = 20;
    private static final String STATUS_SUCCESS = "SUCCESS";

    private final ChatModelProperties chatModelProperties;
    private final ChatSessionMapper chatSessionMapper;
    private final ChatMessageMapper chatMessageMapper;

    /**
     * 获取或创建会话。
     *
     * 第一次聊天不传 conversationId，后端创建新会话。
     * 后续聊天传 conversationId，后端复用已有会话。
     */
    @Transactional
    public String resolveConversationId(String conversationId, String firstUserMessage) {
        if (StringUtils.hasText(conversationId)) {
            ChatSessionEntity existingSession = chatSessionMapper.selectById(conversationId);
            if (existingSession == null) {
                throw new IllegalStateException("会话不存在：" + conversationId);
            }
            return conversationId;
        }

        String newConversationId = UUID.randomUUID().toString();
        LocalDateTime now = LocalDateTime.now();

        ChatSessionEntity session = new ChatSessionEntity();
        session.setId(newConversationId);
        session.setTitle(buildTitle(firstUserMessage));
        session.setModel(chatModelProperties.model());
        session.setPromptVersion(chatModelProperties.promptVersion());
        session.setCreatedAt(now);
        session.setUpdatedAt(now);
        session.setDeleted(false);

        chatSessionMapper.insert(session);
        return newConversationId;
    }

    /**
     * 保存消息。
     */
    @Transactional
    public void addMessage(String conversationId, String role, String content) {
        ChatSessionEntity session = chatSessionMapper.selectById(conversationId);
        if (session == null) {
            throw new IllegalStateException("会话不存在：" + conversationId);
        }

        ChatMessageEntity message = new ChatMessageEntity();
        message.setSessionId(conversationId);
        message.setRole(role);
        message.setContent(content);
        message.setSequenceNo(countMessages(conversationId) + 1);
        message.setStatus(STATUS_SUCCESS);
        message.setCreatedAt(LocalDateTime.now());

        chatMessageMapper.insert(message);

        session.setUpdatedAt(LocalDateTime.now());
        chatSessionMapper.updateById(session);
    }

    /**
     * 查询最近的历史消息。
     */
    @Transactional(readOnly = true)
    public List<ChatMessage> getRecentMessages(String conversationId) {
        List<ChatMessageEntity> allMessages = chatMessageMapper.selectList(
                new LambdaQueryWrapper<ChatMessageEntity>()
                        .eq(ChatMessageEntity::getSessionId, conversationId)
                        .eq(ChatMessageEntity::getStatus, STATUS_SUCCESS)
                        .orderByAsc(ChatMessageEntity::getSequenceNo)
        );

        int fromIndex = Math.max(0, allMessages.size() - MAX_HISTORY_MESSAGES);

        return allMessages.subList(fromIndex, allMessages.size())
                .stream()
                .map(message -> new ChatMessage(message.getRole(), message.getContent()))
                .toList();
    }

    private long countMessages(String conversationId) {
        return chatMessageMapper.selectCount(
                new LambdaQueryWrapper<ChatMessageEntity>()
                        .eq(ChatMessageEntity::getSessionId, conversationId)
        );
    }

    private String buildTitle(String firstUserMessage) {
        if (!StringUtils.hasText(firstUserMessage)) {
            return "新会话";
        }

        String trimmed = firstUserMessage.trim();
        if (trimmed.length() <= 30) {
            return trimmed;
        }

        return trimmed.substring(0, 30);
    }
}
