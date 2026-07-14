package com.example.aiagent.tool;

import com.example.aiagent.entity.DemoUserEntity;
import com.example.aiagent.mapper.DemoUserMapper;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 根据用户 ID 查询用户信息工具。
 *
 * 这是第三阶段第三个工具，用来学习“数据库查询型工具”。
 *
 * 和前两个工具相比：
 * - getCurrentTime：不依赖参数，不查数据库。
 * - calculate：依赖参数，但不查数据库。
 * - queryUserById：依赖参数，并且通过 MyBatis-Plus 查询 MySQL。
 *
 * 企业级规范重点：
 * 1. 工具参数必须后端校验，不能只相信模型 schema。
 * 2. 查询结果返回给模型前要做最小必要字段控制。
 * 3. 敏感字段要脱敏，不能把完整手机号、邮箱直接交给模型。
 * 4. 查不到数据属于业务结果，不一定要抛异常。
 */
@Component
@RequiredArgsConstructor
public class QueryUserByIdTool implements AiTool {

    private final DemoUserMapper demoUserMapper;
    private final ObjectMapper objectMapper;

    @Override
    public String name() {
        // 工具名会暴露给模型。
        // 用户问“查一下用户 1001”时，模型应该选择 queryUserById。
        return "queryUserById";
    }

    @Override
    public String description() {
        // 描述必须明确这个工具按“用户 ID”查询。
        // 避免模型在用户只提供姓名、手机号时误用当前工具。
        return "根据用户 ID 查询演示用户信息。当用户明确提供用户 ID 并要求查询用户资料时使用。";
    }

    @Override
    public Map<String, Object> parametersSchema() {
        // 这是 queryUserById 的参数说明书。
        //
        // 模型看到这个 schema 后，应该生成：
        // {
        //   "userId": 1
        // }
        //
        // minimum=1 表示 userId 必须是正整数。
        // additionalProperties=false 表示不要生成多余字段。
        return Map.of(
                "type", "object",
                "properties", Map.of(
                        "userId", Map.of(
                                "type", "integer",
                                "description", "要查询的用户 ID，必须是正整数。",
                                "minimum", 1
                        )
                ),
                "required", List.of("userId"),
                "additionalProperties", false
        );
    }

    @Override
    public String execute(JsonNode arguments) {
        // 第 1 步：从模型参数中读取 userId。
        //
        // arguments 理想结构：
        // {
        //   "userId": 1
        // }
        //
        // 注意：
        // 即使 schema 要求 userId 是 integer，后端仍然要校验。
        // 因为模型输出属于外部输入，不能默认可信。
        Long userId = readUserId(arguments);

        // 第 2 步：通过 MyBatis-Plus 查询数据库。
        //
        // selectById(userId) 会按 demo_user.id 查询。
        // 这里不写 SQL，是因为 BaseMapper 已经提供了主键查询能力。
        DemoUserEntity user = demoUserMapper.selectById(userId);

        // 第 3 步：查不到用户时，返回 found=false。
        //
        // 为什么不直接抛异常：
        // - 用户不存在是正常业务情况。
        // - 让模型拿到 found=false 后，可以回答“没有查到该用户”。
        if (user == null) {
            return writeJson(Map.of(
                    "found", false,
                    "userId", userId,
                    "message", "未查询到该用户"
            ));
        }

        // 第 4 步：控制返回给模型的字段。
        //
        // 不直接 objectMapper.writeValueAsString(user) 的原因：
        // - Entity 可能包含不适合给模型看的字段。
        // - 后续真实业务中可能有身份证、密码摘要、权限字段等敏感数据。
        // - 工具结果应该是经过设计的输出 DTO，而不是数据库实体原样外泄。
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("found", true);
        result.put("id", user.getId());
        result.put("name", user.getName());
        result.put("department", user.getDepartment());
        result.put("status", user.getStatus());

        // 手机号和邮箱属于个人信息。
        // 当前只返回脱敏版本，作为学习阶段的数据安全边界。
        result.put("maskedPhone", maskPhone(user.getPhone()));
        result.put("maskedEmail", maskEmail(user.getEmail()));

        return writeJson(result);
    }

    /**
     * 读取并校验 userId。
     *
     * @param arguments 模型生成的工具参数。
     * @return 合法的用户 ID。
     */
    private Long readUserId(JsonNode arguments) {
        JsonNode userIdNode = arguments.path("userId");

        if (!userIdNode.isIntegralNumber()) {
            throw new IllegalArgumentException("queryUserById 工具缺少必填参数 userId，且 userId 必须是整数");
        }

        long userId = userIdNode.asLong();
        if (userId <= 0) {
            throw new IllegalArgumentException("queryUserById 工具参数 userId 必须大于 0");
        }

        return userId;
    }

    /**
     * 手机号脱敏。
     *
     * 示例：
     * 13812345678 -> 138****5678
     */
    private String maskPhone(String phone) {
        if (phone == null || phone.length() < 7) {
            return null;
        }
        return phone.substring(0, 3) + "****" + phone.substring(phone.length() - 4);
    }

    /**
     * 邮箱脱敏。
     *
     * 示例：
     * zhangsan@example.com -> z***@example.com
     */
    private String maskEmail(String email) {
        if (email == null || !email.contains("@")) {
            return null;
        }

        int atIndex = email.indexOf('@');
        String namePart = email.substring(0, atIndex);
        String domainPart = email.substring(atIndex);

        if (namePart.length() <= 1) {
            return "*" + domainPart;
        }

        return namePart.charAt(0) + "***" + domainPart;
    }

    private String writeJson(Map<String, Object> result) {
        try {
            return objectMapper.writeValueAsString(result);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("用户查询工具结果序列化失败", exception);
        }
    }
}
