package com.example.aiagent.controller;

import com.example.aiagent.dto.RagChatRequest;
import com.example.aiagent.dto.RagChatResponse;
import com.example.aiagent.service.RagChatService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * RAG（Retrieval-Augmented Generation，检索增强生成）聊天接口。
 *
 * <h3>这个 Controller 做什么</h3>
 * 它只负责"接收 HTTP 请求、转交给 Service、返回结果"。
 * 不写任何业务逻辑——业务逻辑都在 {@link RagChatService} 里。
 * 这是 Controller 层的标准职责划分（MVC 模式中的 C）。
 *
 * <h3>用户视角的处理流程</h3>
 * <pre>
 *   用户提问
 *      ↓
 *   后端：检索知识库 → 把资料注入 Prompt → 大模型基于资料回答
 *      ↓
 *   返回：模型回答 + 引用来源 + 链路追踪数据
 * </pre>
 *
 * <h3>和普通 /api/chat 接口的本质区别</h3>
 * <ul>
 *   <li>普通 chat：用户问题直接发给模型，模型用自己的知识回答</li>
 *   <li>RAG chat：先把知识库里的相关资料"塞进"Prompt，模型看着资料回答</li>
 * </ul>
 * 后者能回答"企业内部信息"（模型本来不知道的事），是企业 AI 的核心场景。
 *
 * <h3>测试方法（Apifox / curl）</h3>
 * <pre>
 *   POST http://127.0.0.1:8081/api/chat/rag
 *   Content-Type: application/json
 *
 *   {
 *     "conversationId": null,      // 可选，第一次提问传 null 或不传
 *     "question": "年假有几天？",   // 必填
 *     "topK": 3                    // 可选，默认 3
 *   }
 * </pre>
 *
 * <h3>关于教学页面</h3>
 * 这个接口被 {@code resources/static/rag.html} 前端页面调用。
 * 页面会用返回的 {@code trace} 字段画出完整的链路追踪图。
 *
 * @see RagChatService 业务逻辑（检索 → 注入 → 调模型）都在这里
 * @see RagChatRequest 请求体结构
 * @see RagChatResponse 响应体结构（含 trace 链路追踪）
 */
@RestController                     // 告诉 Spring：这是一个 REST 接口类。
                                   // 返回值会被自动转成 JSON（通过 Jackson）。
                                   // 等价于 @Controller + @ResponseBody。

@RequestMapping("/api/chat")        // 这个类下所有接口的 URL 都以 /api/chat 开头。
                                   // 用类级别的 prefix 而不是每个方法都写全路径，
                                   // 好处是：相关接口分组清晰，URL 改动只需改一处。
                                   // 比如 /api/chat/rag 和 /api/chat（普通聊天）属于同一组。

@RequiredArgsConstructor            // Lombok 注解，自动生成一个包含所有 final 字段的构造方法。
                                   // Spring 通过"构造方法注入"把 Bean 注入进来。
                                   //
                                   // 为什么用构造方法注入而不是 @Autowired 字段注入：
                                   //   1. 字段可以声明为 final，保证不可变（线程安全）
                                   //   2. 不依赖 Spring 也能 new 出对象做单元测试
                                   //   3. Spring 官方推荐的方式
public class RagChatController {

    /**
     * 注入 RAG 业务服务。
     *
     * 声明为 final：保证实例化后不能再被改，防止意外修改导致的并发问题。
     * 这里的依赖关系：Controller 依赖 Service，Controller 只负责"调度"，
     * 真正干活的（检索、调模型、拼 Prompt）都在 Service 里。
     *
     * 为什么不让 Controller 自己干：
     *   - 单一职责：Controller 只管 HTTP，Service 只管业务
     *   - 可测试：单元测试时可以 Mock 掉 Service
     *   - 可复用：Service 能被其他 Controller 或定时任务复用
     */
    private final RagChatService ragChatService;

    /**
     * RAG 聊天接口。
     *
     * <p>完整 URL：{@code POST /api/chat/rag}
     *
     * <h3>请求参数</h3>
     * 通过 {@code @RequestBody RagChatRequest} 接收，Spring 会自动把请求体 JSON 反序列化成对象。
     * 通过 {@code @Valid} 触发对 RagChatRequest 字段上校验注解的检查（如 @NotBlank、@Positive）。
     *
     * <h3>响应数据</h3>
     * 返回 {@link RagChatResponse}，Spring 会自动序列化成 JSON。
     * 包含：
     * <ul>
     *   <li>{@code answer} —— 模型的回答</li>
     *   <li>{@code references} —— 引用了哪些 chunk（可追溯，企业合规要求）</li>
     *   <li>{@code trace} —— 链路追踪数据（每一步耗时、相似度明细等，用于教学和调试）</li>
     * </ul>
     *
     * <h3>错误处理</h3>
     * 这里没有 try-catch，因为：
     * <ul>
     *   <li>请求参数错误（如 question 为空）→ @Valid 直接返回 400</li>
     *   <li>业务异常（如模型挂了）→ 由全局 {@code GlobalExceptionHandler} 统一兜底</li>
     * </ul>
     * Controller 层只关心"正常流程"，异常让全局处理器统一格式化输出。
     *
     * @param request RAG 聊天请求，包含 question（必填）、conversationId（可选）、topK（可选）
     * @return RAG 聊天响应，包含模型回答、引用来源、链路追踪数据
     */
    @PostMapping("/rag")            // HTTP POST 方法，路径 /rag（拼到类的 /api/chat 后面，完整路径 /api/chat/rag）。
                                    //
                                    // 为什么用 POST 不用 GET：
                                    //   1. 请求体里有 question 等参数，可能很长（用户问题可能几百字）
                                    //      GET 的 URL 有长度限制（浏览器一般 2KB），放不下
                                    //   2. 这个接口会"产生副作用"（写入会话历史到数据库）
                                    //      RESTful 约定：有副作用的用 POST，纯查询才用 GET
                                    //   3. POST 不会出现在浏览器历史和服务器日志的 URL 里，更安全
    public RagChatResponse ragChat(

            @Valid                  // 触发 Bean Validation：
                                    //   检查 RagChatRequest 上标注的校验注解（@NotBlank、@Positive 等）
                                    //   如果校验失败，Spring 自动返回 400 Bad Request，不进入方法体。
                                    //
                                    //   好处：把"参数合法性检查"声明式地写在 DTO 上，
                                    //        Controller 不用写一堆 if 判空，代码更干净。
                                    //   没加这个注解的话，@NotBlank 不会生效。

            @RequestBody             // 把 HTTP 请求体的 JSON 反序列化成 RagChatRequest 对象。
                                    // Spring 用 Jackson 做这件事，字段名按 JSON 的 key 自动映射。
                                    //
                                    //   请求体示例：
                                    //   { "question": "年假几天", "topK": 3 }
                                    //
                                    //   好处：用对象接收参数比用一堆 @RequestParam 简洁，
                                    //        字段多了也不会让方法签名变得很长。

            RagChatRequest request  // 输入参数对象
    ) {
        // 直接转交给 Service 处理。
        // Controller 层保持"瘦"——不做业务逻辑，只做"调度"。
        //
        // 所有的复杂操作（向量检索、Prompt 注入、调大模型、保存会话历史）
        // 都在 ragChatService.chat() 里完成。Controller 只需要拿到结果返回。
        //
        // 这样做的好处：
        //   1. Controller 代码简单，一眼就能看懂这个接口"做了什么"
        //   2. 业务逻辑集中在 Service，方便单元测试（不依赖 HTTP 环境）
        //   3. 如果以后要做权限校验、限流、日志，加 AOP 即可，不用改 Controller
        return ragChatService.chat(request);
    }

    /*
     * ============================================================
     * 扩展思考（企业实战中这个 Controller 可能会怎么演化）
     * ============================================================
     *
     * 1. 权限校验：
     *    生产环境会加 @PreAuthorize 或自定义注解，
     *    限制只有登录用户才能调用，并且记录每个用户的提问日志。
     *
     * 2. 限流：
     *    AI 接口很贵（每次调用都消耗 token），一般会用 Sentinel 或 Redis 做限流，
     *    防止单个用户疯狂调用把成本打爆。
     *
     * 3. 异步化：
     *    模型回答可能要几秒，长回答用 SSE（Server-Sent Events）做流式输出，
     *    用户能看到"打字机效果"，而不是干等几秒钟。
     *    当前接口是同步的，等模型一次性生成完才返回。
     *
     * 4. 缓存：
     *    相同的问题可以缓存答案（比如"年假几天"一天内被问 100 次），
     *    命中缓存就不用每次都跑完整的 RAG 流程。
     *
     * 5. 多知识库隔离：
     *    企业不同部门有不同知识库，请求里可能要带 knowledgeBaseId 参数，
     *    Service 根据它选择检索的范围。
     */
}
