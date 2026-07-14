# 第 4 阶段代码阅读指南：Advisor 版 RAG

阅读时间：约 90 分钟  
阅读方法：按一次 `POST /api/v2/rag/chat` 的真实执行顺序读。

---

## 1. 阅读前整体认知

本阶段有三条线：

```text
第一条线：HTTP 入口
SpringAiRagChatController
  -> SpringAiRagChatService

第二条线：Advisor 链
SpringAiRagChatService
  -> MessageChatMemoryAdvisor
  -> HybridRetrievalAdvisor
  -> ChatModelCallAdvisor

第三条线：检索底座适配
SpringAiPgVectorStoreAdapter
  -> VectorSearchService
  -> PgKnowledgeChunkMapper
```

入口是：

```text
POST /api/v2/rag/chat
```

执行顺序概览：

```text
1. Controller 接收 question/topK/conversationId
2. Service 解析或创建 conversationId
3. Service 调 ChatClient，并传 Advisor 参数
4. Memory Advisor 根据 conversationId 加载历史
5. HybridRetrievalAdvisor 调 HybridSearchService 检索
6. HybridSearchService 内部执行向量召回 + 关键词召回 + RRF + Rerank
7. HybridRetrievalAdvisor 把资料追加进 system prompt
8. ChatClient 调模型
9. Memory Advisor 保存 user/assistant 消息
10. Service 从 ChatClientResponse.context 取 references，返回 API 响应
```

---

## 2. 基础知识

### 2.1 什么是 Advisor

Advisor 可以理解为 ChatClient 的“拦截器链”。

```text
用户请求
  -> Advisor A：加记忆
  -> Advisor B：加知识库资料
  -> Advisor C：工具调用
  -> ChatModel：真正调模型
  -> Advisor C：处理工具结果
  -> Advisor A：保存记忆
  -> 返回响应
```

它和 Spring MVC Interceptor 很像，但拦截对象不是 HTTP 请求，而是模型请求。

本阶段用的是 Spring AI 2.0 的真实签名：

```java
ChatClientResponse adviseCall(ChatClientRequest request, CallAdvisorChain chain)
```

### 2.2 什么是 VectorStore

`VectorStore` 是 Spring AI 对向量数据库的统一抽象。

核心方法：

```java
List<Document> similaritySearch(SearchRequest request);
```

输入是查询文本和 topK，输出是 `Document` 列表。`Document` 里有正文和 metadata。

本项目没有直接迁移官方 PgVectorStore 表，而是新增适配器：

```text
SpringAiPgVectorStoreAdapter
  -> VectorSearchService
  -> 现有 pgvector halfvec + HNSW 查询
```

这样既接入 Spring AI 抽象，又不破坏已有知识库表结构。

---

## 3. 按执行顺序逐文件精读

## 文件 1：SpringAiRagChatController.java

位置：`src/main/java/com/example/aiagent/springai/rag/SpringAiRagChatController.java`

关键代码：

```java
@RestController
@RequestMapping("/api/v2/rag")
public class SpringAiRagChatController {

    private final SpringAiRagChatService ragChatService;

    @PostMapping("/chat")
    public RagChatResponse chat(@Valid @RequestBody RagChatRequest request) {
        return ragChatService.chat(request);
    }
}
```

逐块讲解：

1. `@RequestMapping("/api/v2/rag")`
   - 新接口放在 v2 路径下，不覆盖手写版 `/api/chat/rag`。
   - 这是双轨并存策略：旧链路保留，新链路用于 Spring AI 迁移。

2. `@PostMapping("/chat")`
   - 完整路径是 `POST /api/v2/rag/chat`。
   - 请求体复用现有 `RagChatRequest`，字段是 `question / topK / conversationId`。

3. `@Valid @RequestBody`
   - `question` 为空时会在 Controller 层直接返回 400。
   - 业务层不用再重复判断空字符串。

和其它文件关系：

```text
Controller 只管 HTTP
  -> 委托 SpringAiRagChatService
  -> 不知道 Advisor、VectorStore、HybridSearchService 的细节
```

---

## 文件 2：SpringAiRagChatService.java

位置：`src/main/java/com/example/aiagent/springai/rag/SpringAiRagChatService.java`

### 代码块 1：构造 ChatClient

```java
MessageChatMemoryAdvisor memoryAdvisor = MessageChatMemoryAdvisor.builder(chatMemory).build();

this.chatClient = chatClientBuilder
        .defaultSystem(chatModelProperties.systemPrompt())
        .defaultAdvisors(memoryAdvisor)
        .build();
```

逐块讲解：

1. `MessageChatMemoryAdvisor.builder(chatMemory).build()`
   - 复用第 3 阶段的 ChatMemory。
   - 它负责请求前加载历史、响应后保存本轮 user/assistant。

2. `.defaultSystem(chatModelProperties.systemPrompt())`
   - 复用手写版 system prompt。
   - 这样 `/api/chat`、`/api/v2/chat`、`/api/v2/rag/chat` 的基础人设一致。

3. `.defaultAdvisors(memoryAdvisor)`
   - Memory Advisor 是默认 Advisor，每次调用都生效。
   - Retrieval Advisor 需要动态 topK/question，所以不放 default，而是在每次调用时传入。

### 代码块 2：解析会话 ID

```java
String conversationId = conversationService.resolveConversationId(
        request.getConversationId(), question);
```

逐块讲解：

1. 这里只创建或校验会话，不保存消息。
2. 消息保存已经交给 `MessageChatMemoryAdvisor`。
3. 如果这里再手动 `addMessage`，会导致重复入库。

这是和手写版 `RagChatService` 最大的差别之一。

### 代码块 3：调用 ChatClient 并传 Advisor 参数

```java
ChatClientResponse clientResponse = chatClient.prompt()
        .user(question)
        .advisors(advisorSpec -> advisorSpec
                .param(ChatMemory.CONVERSATION_ID, conversationId)
                .param(SpringAiRagAdvisorContext.QUESTION, question)
                .param(SpringAiRagAdvisorContext.TOP_K, request.getTopK())
                .advisors(retrievalAdvisor))
        .call()
        .chatClientResponse();
```

逐行讲解：

1. `.prompt()`
   - 开始一次 ChatClient 调用。

2. `.user(question)`
   - 本轮用户问题。

3. `.param(ChatMemory.CONVERSATION_ID, conversationId)`
   - 给 Memory Advisor 用。
   - 它按这个 ID 从 `ChatMemory` 加载历史，并把本轮消息保存到同一个会话。

4. `.param(SpringAiRagAdvisorContext.QUESTION, question)`
   - 给 Retrieval Advisor 用。
   - 不让 Advisor 从 prompt 里猜最后一条 user message，显式传参更稳定。

5. `.param(SpringAiRagAdvisorContext.TOP_K, request.getTopK())`
   - 给 Retrieval Advisor 控制检索数量。

6. `.advisors(retrievalAdvisor)`
   - 把本阶段自定义的 RAG Advisor 加入本次调用链。

7. `.chatClientResponse()`
   - 不用 `.content()`，因为 `.content()` 只能拿文本。
   - 这里要拿 `context` 里的 references，所以取完整 `ChatClientResponse`。

### 代码块 4：组装响应

```java
String answer = clientResponse.chatResponse()
        .getResult()
        .getOutput()
        .getText();

List<RagChatResponse.Reference> references =
        (List<RagChatResponse.Reference>) clientResponse.context()
                .getOrDefault(SpringAiRagAdvisorContext.REFERENCES, List.of());
```

逐块讲解：

1. `chatResponse().getResult().getOutput().getText()`
   - 从 Spring AI 标准响应中取模型回答。
   - 等价于手写版解析 `choices[0].message.content`。

2. `clientResponse.context().get(...)`
   - Advisor 把 references 放在 response context。
   - Service 不直接调用检索服务，因此引用来源也要从 Advisor 上下文拿。

和其它文件关系：

```text
SpringAiRagChatService
  -> ConversationService：只解析 conversationId
  -> ChatMemory：交给 MessageChatMemoryAdvisor 使用
  -> HybridRetrievalAdvisor：按次注册
```

---

## 文件 3：SpringAiRagAdvisorContext.java

位置：`src/main/java/com/example/aiagent/springai/rag/SpringAiRagAdvisorContext.java`

关键代码：

```java
public static final String QUESTION = "springai.rag.question";
public static final String TOP_K = "springai.rag.topK";
public static final String REFERENCES = "springai.rag.references";
public static final String INJECTED_CONTEXT = "springai.rag.injectedContext";
public static final String NO_CONTEXT = "springai.rag.noContext";
```

逐块讲解：

1. `QUESTION`
   - Service 传给 Advisor 的本轮问题。
   - Advisor 用它检索知识库。

2. `TOP_K`
   - Service 传给 Advisor 的检索数量。
   - 避免把 topK 写死在 Advisor。

3. `REFERENCES`
   - Advisor 写入响应 context。
   - Service 从这里取引用来源。

4. `INJECTED_CONTEXT`
   - Advisor 记录注入到 Prompt 的资料文本。
   - 后续可以用于 trace 或 debug 页面。

5. `NO_CONTEXT`
   - 标记检索是否为空。
   - 后续 ReviewAdvisor 可以用它判断回答是否诚实。

为什么要单独建这个类：

```text
Service 和 Advisor 通过 context 传数据，本质上是一份小协议。
协议 key 如果散落成字符串，很容易拼错。
集中成常量类，编译期至少能帮我们发现引用错误。
```

---

## 文件 4：HybridRetrievalAdvisor.java

位置：`src/main/java/com/example/aiagent/springai/rag/HybridRetrievalAdvisor.java`

这是本阶段最核心的文件。

### 代码块 1：类定义

```java
@Component
public class HybridRetrievalAdvisor implements CallAdvisor {

    private final HybridSearchService hybridSearchService;
}
```

逐块讲解：

1. `@Component`
   - 交给 Spring 容器管理，Service 可以构造注入。

2. `implements CallAdvisor`
   - 说明它拦截的是同步 `.call()` 调用。
   - Spring AI 2.0 真实方法是 `adviseCall(ChatClientRequest, CallAdvisorChain)`。

3. `HybridSearchService`
   - 复用现有混合检索能力。
   - 它内部继续调用 `VectorSearchService`、`KeywordSearchService`、`RerankService`。

### 代码块 2：adviseCall 主流程

```java
public ChatClientResponse adviseCall(ChatClientRequest request, CallAdvisorChain chain) {
    String question = resolveQuestion(request);
    int topK = resolveTopK(request);

    List<SearchResult> results = hybridSearchService.search(question, topK);

    String contextText = results.isEmpty()
            ? "（无：本次检索没有找到与问题相关的资料）"
            : composeContext(results);

    Prompt augmentedPrompt = request.prompt()
            .augmentSystemMessage(String.format(RAG_SYSTEM_APPENDIX, contextText));

    ChatClientRequest augmentedRequest = request.mutate()
            .prompt(augmentedPrompt)
            .context(SpringAiRagAdvisorContext.INJECTED_CONTEXT, contextText)
            .context(SpringAiRagAdvisorContext.NO_CONTEXT, results.isEmpty())
            .build();

    ChatClientResponse response = chain.nextCall(augmentedRequest);

    return response.mutate()
            .context(SpringAiRagAdvisorContext.REFERENCES, toReferences(results))
            .context(SpringAiRagAdvisorContext.INJECTED_CONTEXT, contextText)
            .context(SpringAiRagAdvisorContext.NO_CONTEXT, results.isEmpty())
            .build();
}
```

逐步讲解：

1. `resolveQuestion(request)`
   - 从 `request.context()` 拿 `springai.rag.question`。
   - 这是 Service 显式传入的本轮问题。

2. `resolveTopK(request)`
   - 从 `request.context()` 拿 `springai.rag.topK`。
   - 如果没传，兜底用 3。

3. `hybridSearchService.search(question, topK)`
   - 这是检索阶段。
   - 这里已经包含混合检索和 rerank，不是单纯向量检索。

4. `composeContext(results)`
   - 把检索结果拼成模型能读懂的文本。
   - 每段资料包含编号、来源、相关度、正文。

5. `request.prompt().augmentSystemMessage(...)`
   - 这是 Spring AI 2.0 的关键 API。
   - 它会增强 system message，不需要手动重建 messages。

6. `request.mutate().prompt(augmentedPrompt)...build()`
   - `ChatClientRequest` 是不可变对象。
   - 要改 prompt，必须 mutate 出一个新 request。

7. `chain.nextCall(augmentedRequest)`
   - 继续执行后续 Advisor。
   - 最终会进入 ChatModelCallAdvisor 调模型。

8. `response.mutate().context(...).build()`
   - 模型响应也是不可变对象。
   - Advisor 把 references 写回 context，让 Service 可以取。

### 代码块 3：RAG_SYSTEM_APPENDIX

```java
private static final String RAG_SYSTEM_APPENDIX = """

        你现在处于 RAG 知识库问答模式，请严格遵守：
        1. 只根据下面的【参考资料】回答用户问题。
        2. 如果参考资料没有相关信息，回答"根据现有资料，未找到与您问题相关的信息。"。
        3. 不要使用模型自身知识补充，不要编造。
        4. 如果回答引用了资料，请说明引用了哪部分。

        【参考资料】：
        %s
        """;
```

逐块讲解：

1. 这是追加到 system prompt 后面的 RAG 约束。
2. 规则 1 和 3 防止模型自由发挥。
3. 规则 2 处理检索无结果。
4. 规则 4 要求回答可追溯。
5. `%s` 是检索到的上下文资料。

### 代码块 4：getOrder

```java
public int getOrder() {
    return Ordered.LOWEST_PRECEDENCE - 100;
}
```

逐块讲解：

1. Advisor 链是有顺序的。
2. 这个值让 Retrieval Advisor 尽量靠后，但仍在模型调用前。
3. 本项目的问题由 context 显式传入，所以它不强依赖 Memory Advisor 的执行结果。
4. 设计上仍希望顺序是：Memory 先准备上下文，Retrieval 再增强本轮 Prompt。

和其它文件关系：

```text
HybridRetrievalAdvisor
  -> HybridSearchService
      -> VectorSearchService
      -> KeywordSearchService
      -> RerankService
  -> ChatClientRequest.prompt().augmentSystemMessage(...)
  -> ChatClientResponse.context()
```

---

## 文件 5：SpringAiPgVectorStoreAdapter.java

位置：`src/main/java/com/example/aiagent/springai/rag/SpringAiPgVectorStoreAdapter.java`

### 代码块 1：类定义

```java
@Component
public class SpringAiPgVectorStoreAdapter implements VectorStore {

    private final VectorSearchService vectorSearchService;
}
```

逐块讲解：

1. `implements VectorStore`
   - 接入 Spring AI 向量数据库抽象。

2. `VectorSearchService`
   - 复用现有 pgvector halfvec + HNSW 查询。
   - 不重新实现 SQL。

3. `@Component`
   - 作为 Spring Bean 暴露。
   - 后续如果要换成 QuestionAnswerAdvisor，可以直接注入这个 VectorStore。

### 代码块 2：similaritySearch

```java
public List<Document> similaritySearch(SearchRequest request) {
    List<SearchResult> results = vectorSearchService.search(request.getQuery(), request.getTopK());
    return results.stream()
            .map(this::toDocument)
            .toList();
}
```

逐行讲解：

1. `request.getQuery()`
   - Spring AI 标准查询文本。

2. `request.getTopK()`
   - Spring AI 标准 topK。

3. `vectorSearchService.search(...)`
   - 真正执行 pgvector 检索。

4. `map(this::toDocument)`
   - 把项目内部 `SearchResult` 转成 Spring AI `Document`。

### 代码块 3：禁止写入和删除

```java
public void add(List<Document> documents) {
    throw new UnsupportedOperationException("本项目的 VectorStore 适配器只负责查询，写入请走 KnowledgeUploadService");
}
```

逐块讲解：

1. 本适配器只做读路径。
2. 写入、删除仍走现有知识库管理服务。
3. 明确抛异常比静默忽略更安全。

为什么这样设计：

```text
当前知识库写入链路已有：
上传文件 -> 解析 -> 切分 -> embedding -> 写 pgvector

如果 VectorStore.add 也能写，就会出现两条写路径：
1. KnowledgeUploadService
2. SpringAiPgVectorStoreAdapter.add

两条写路径容易造成字段不一致、trace 缺失、表结构漂移。
所以本阶段只开放查询适配。
```

### 代码块 4：toDocument

```java
private Document toDocument(SearchResult result) {
    return new Document(
            String.valueOf(result.getChunkId()),
            result.getContent(),
            Map.of(
                    "chunkId", result.getChunkId(),
                    "source", result.getSource(),
                    "chunkIndex", result.getChunkIndex(),
                    "score", result.getSimilarity()
            )
    );
}
```

逐块讲解：

1. `id`
   - 用 chunkId 转字符串。

2. `text`
   - 存 chunk 原文。

3. `metadata`
   - `chunkId` 用于回查。
   - `source` 用于引用来源。
   - `chunkIndex` 用于保持文档内顺序。
   - `score` 用于展示相关度。

---

## 文件 6：pom.xml

位置：`pom.xml`

关键代码：

```xml
<dependency>
    <groupId>org.springframework.ai</groupId>
    <artifactId>spring-ai-vector-store</artifactId>
</dependency>
```

逐块讲解：

1. 版本不写，由 `spring-ai-bom` 统一管理。
2. 这个依赖提供 `VectorStore / SearchRequest / filter` 等抽象。
3. 本阶段不引入 `spring-ai-starter-vector-store-pgvector`，因为暂不让官方 PgVectorStore 接管表结构。

---

## 文件 7：HybridRetrievalAdvisorTest.java

位置：`src/test/java/com/example/aiagent/springai/rag/HybridRetrievalAdvisorTest.java`

关键代码：

```java
when(hybridSearchService.search("年假有几天", 2)).thenReturn(List.of(
        new SearchResult(10L, "入职满一年后可享受带薪年假。", "员工手册-年假", 0.92, 1),
        new SearchResult(11L, "年假申请需提前提交审批。", "员工手册-申请流程", 0.81, 2)
));
```

逐块讲解：

1. mock `HybridSearchService`
   - 不连真实数据库。
   - 测试目标是 Advisor 编排，不是 pgvector 查询。

2. 返回两个 `SearchResult`
   - 模拟检索命中。

关键代码：

```java
ChatClientRequest request = ChatClientRequest.builder()
        .prompt(new Prompt("年假有几天"))
        .context(Map.of(
                SpringAiRagAdvisorContext.QUESTION, "年假有几天",
                SpringAiRagAdvisorContext.TOP_K, 2
        ))
        .build();
```

逐块讲解：

1. 手动构造 `ChatClientRequest`
   - 模拟 ChatClient 调用进入 Advisor 前的请求。

2. context 里放 question/topK
   - 和真实 Service 调用保持一致。

关键代码：

```java
String systemText = chain.capturedRequest.prompt().getSystemMessage().getText();
assertThat(systemText).contains("【参考资料】");
assertThat(systemText).contains("入职满一年后可享受带薪年假。");
```

逐块讲解：

1. `CapturingChain` 捕获 Advisor 修改后的 request。
2. 断言 system prompt 已经包含参考资料。
3. 这验证了 RAG 注入确实发生在 Advisor 内。

关键代码：

```java
List<RagChatResponse.Reference> references =
        (List<RagChatResponse.Reference>) response.context().get(SpringAiRagAdvisorContext.REFERENCES);

assertThat(references).hasSize(2);
```

逐块讲解：

1. Advisor 把引用来源放进 response context。
2. Service 后续就是从这个 key 里取 references。

---

## 4. 阶段总流程图

```text
POST /api/v2/rag/chat
  request = { question, topK, conversationId }
        |
        v
SpringAiRagChatController.chat()
        |
        v
SpringAiRagChatService.chat()
        |
        |-- ConversationService.resolveConversationId()
        |
        |-- ChatClient.prompt()
              |
              |-- .user(question)
              |
              |-- .advisors(params...)
                    |
                    |-- ChatMemory.CONVERSATION_ID
                    |-- springai.rag.question
                    |-- springai.rag.topK
                    |-- HybridRetrievalAdvisor
              |
              v
        MessageChatMemoryAdvisor
              |
              |-- 请求前：按 conversationId 加载历史
              v
        HybridRetrievalAdvisor.adviseCall()
              |
              |-- HybridSearchService.search(question, topK)
              |       |
              |       |-- VectorSearchService.search()
              |       |     -> pgvector halfvec + HNSW
              |       |
              |       |-- KeywordSearchService.search()
              |       |     -> PostgreSQL 全文检索
              |       |
              |       |-- RRF 融合
              |       |
              |       |-- RerankService.rerank()
              |
              |-- composeContext(results)
              |
              |-- Prompt.augmentSystemMessage(context)
              |
              |-- chain.nextCall(augmentedRequest)
              v
        ChatModelCallAdvisor
              |
              |-- OpenAiChatModel 调 /v1/chat/completions
              v
        MessageChatMemoryAdvisor
              |
              |-- 响应后：保存 user/assistant
              v
SpringAiRagChatService
        |
        |-- 从 ChatClientResponse 取 answer
        |-- 从 response.context 取 references
        v
RagChatResponse
```

---

## 5. 阅读完成自测题

1. 本阶段为什么不删除手写版 `RagChatService`？

答：项目要求双轨并存。手写版用于理解底层原理和回归对照，Spring AI 版用于学习框架抽象。

2. `HybridRetrievalAdvisor` 解决的核心问题是什么？

答：把“检索知识库 + 拼上下文 + 注入 Prompt”从业务 Service 移到 ChatClient Advisor 链。

3. 为什么 Service 用 `.chatClientResponse()` 而不是 `.content()`？

答：`.content()` 只能拿模型文本；本阶段还要从 response context 中取 Advisor 放入的 references。

4. 为什么 `SpringAiRagChatService` 不手动 `addMessage`？

答：消息加载和保存已经由 `MessageChatMemoryAdvisor` 负责，手动保存会导致重复入库。

5. `SpringAiRagAdvisorContext.QUESTION` 的作用是什么？

答：显式把本轮问题传给 Retrieval Advisor，避免 Advisor 从 prompt 历史里猜问题。

6. `SpringAiPgVectorStoreAdapter` 为什么只支持查询，不支持 add/delete？

答：本项目已有完整知识库写入和管理链路；本阶段只做 Spring AI 抽象适配，避免产生第二条写路径。

7. 本阶段为什么选择自定义 Advisor，而不是直接用 QuestionAnswerAdvisor？

答：项目已有混合检索和 rerank。直接用通用 QuestionAnswerAdvisor 容易丢掉这些企业级检索能力。

8. Advisor 里为什么用 `Prompt.augmentSystemMessage(...)`？

答：这是 Spring AI 2.0 提供的安全增强方式，不需要手动拆 messages，也不破坏 Memory Advisor 注入的历史。

9. `HybridSearchService.search()` 在 Advisor 中实际包含哪些步骤？

答：向量召回、关键词召回、RRF 融合、Rerank 精排、topK 截断。

10. RAG 检索无结果时，本阶段怎么处理？

答：Advisor 注入“无资料”上下文和约束，让模型回答“根据现有资料，未找到与您问题相关的信息”。手写版是 Service 层短路返回，两者可对比。
