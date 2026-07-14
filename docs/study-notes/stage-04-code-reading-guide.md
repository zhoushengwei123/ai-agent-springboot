# 第四阶段代码逐行精读（顺序版）

阅读时间：约 90-120 分钟
阅读方法：本文档严格按"代码执行顺序"讲解，从程序启动到 RAG 回答完成。
建议：在 IDEA 中打开对应的文件，对照本文档逐行看。

---

## 阅读前先建立的整体认知

整个第四阶段只有**两条业务线**：

```text
第一条线（离线，只做一次）:  知识库准备
    把 14 段公司制度文本 → 各自做 Embedding → 存入 MySQL
    触发方式: 调用 POST /api/knowledge/init

第二条线（在线，用户每次提问都执行）:  RAG 聊天
    用户提问 → 问题做 Embedding → 在 14 个 chunk 里找最相似的几个
    → 把找到的资料注入 Prompt → 大模型基于资料回答
    触发方式: 调用 POST /api/chat/rag
```

本文档按这两条线的**真实执行顺序**讲解。先讲第一条线，再讲第二条线。
两条线之间共享的代码（EmbeddingService）会标明它在哪里被复用。

---

# 第一部分：基础知识（先理解这些再读代码）

## 知识点 1：什么是 Embedding

```text
Embedding = 把一段文字变成一串数字（浮点数组）

例子:
  "今天天气很好"  →  [0.023, -0.041, 0.087, ..., -0.012]
  "明天是晴天"    →  [0.025, -0.039, 0.091, ..., -0.010]

关键性质:
  语义相近的文字 → 数字串在空间中距离近
  语义不同的文字 → 数字串在空间中距离远

所以 "今天天气很好" 和 "明天是晴天" 的数字串很接近
而 "今天天气很好" 和 "我喜欢吃面条" 的数字串差很远

这就是后面"检索相似资料"的基础——比较数字串的接近程度。
```

## 知识点 2：余弦相似度

```text
用来衡量两个数字串的接近程度，值域 [-1, 1]:

  1.0  = 语义完全一致
  0.7  = 比较相关
  0.4  = 弱相关（我们的过滤阈值）
  0.0  = 完全无关

公式: cos(A, B) = (A·B) / (|A| × |B|)
  A·B = 两个向量对应位置相乘再相加（点积）
  |A| = 向量 A 的长度（模）

不用记公式，代码里会实现。你只要记住:
  "相似度越高 = 两个文本越接近"。
```

## 知识点 3：什么是 chunk

```text
chunk = 文档被切成的小段

为什么需要切:
  - 一份完整文档可能上千字，整篇做 Embedding 会让关键信息被稀释
  - 用户问一个具体问题，只需要相关的那几段

我们这里的做法:
  把"公司员工手册"切成 14 段，每段是一个独立的知识点:
  第 1 段: 考勤制度-工作时间
  第 2 段: 考勤制度-迟到早退
  第 3 段: 考勤制度-打卡要求
  第 4 段: 请假制度-年假
  ...
  第 14 段: IT制度-网络安全

每段单独做一次 Embedding，存一行数据到 knowledge_chunk 表。
```

---

# 第二部分：第一条线 —— 知识库准备

按代码执行顺序：先读配置 → 再读 Embedding 服务 → 然后读知识库初始化。

## 文件 1：application.yml（配置文件）

**位置**：`src/main/resources/application.yml`
**作用**：告诉 Spring Boot 用哪个模型做 Embedding、模型地址在哪

**只看新增的代码块**：

```yaml
llm:
  chat:                              # 这是原有的 chat 配置，不变
    base-url: http://127.0.0.1:8080/v1
    model: qwen3.5-9b-q8
    api-key: local
    prompt-version: v1
    temperature: 0.7
    system-prompt: ...
  embedding:                         # ← 新增的部分
    base-url: http://127.0.0.1:8080/v1
    model: qwen3.5-9b-q8
    api-key: local
```

**逐行讲解**：

- `llm.embedding` 这个节点的名字 "embedding" 是固定的，对应下面的 `EmbeddingModelProperties` 的 prefix
- `base-url`：Embedding 服务的地址，就是本地 llama.cpp
- `model`：模型名字
- `api-key`：本地模型不需要真实 key，用 "local" 占位

**重点理解**：chat 和 embedding 是平级的两个配置节点。这说明它们可以指向**不同的模型服务**。企业实战中，chat 可以用贵的云模型，embedding 可以用便宜的本地模型，互不影响。

---

## 文件 2：EmbeddingModelProperties.java（配置类）

**位置**：`src/main/java/com/example/aiagent/config/EmbeddingModelProperties.java`
**作用**：把上面 yml 里的 `llm.embedding` 配置读到一个 Java 对象里

**完整代码块**：

```java
@Validated
@ConfigurationProperties(prefix = "llm.embedding")
public record EmbeddingModelProperties(

    @NotBlank(message = "llm.embedding.api-key 不能为空")
    String apiKey,

    @NotBlank(message = "llm.embedding.base-url 不能为空")
    String baseUrl,

    @NotBlank(message = "llm.embedding.model 不能为空")
    String model
) {
}
```

**逐行讲解**：

- `record`：Java 14+ 的语法，一种特殊的类。定义后自动生成构造方法、getter、equals、hashCode。比写普通 class 省很多样板代码。
- `@ConfigurationProperties(prefix = "llm.embedding")`：Spring Boot 看到 `llm.embedding.api-key` 配置，会自动把它的值塞进 `apiKey` 字段。名字按"驼峰映射"——`api-key` 在 yml，`apiKey` 在 Java。
- `@Validated` + `@NotBlank`：启动时校验。如果 yml 里漏配了任何一个，应用直接启动失败，提示错误信息。

**重点理解**：这个类自己不做事，它只是一个"装配置的容器"。后面所有用到 Embedding 配置的代码，都从这里取值。

---

## 文件 3：EmbeddingService.java（核心底层服务）

**位置**：`src/main/java/com/example/aiagent/service/EmbeddingService.java`
**作用**：把一段文字变成向量。**第一条线和第二条线都会用到它，是最关键的共用组件。**

### 代码块 1：类定义和依赖注入

```java
@Slf4j
@Service
@RequiredArgsConstructor
public class EmbeddingService {

    private final EmbeddingModelProperties embeddingProperties;
    private final RestClient.Builder restClientBuilder;
    private final ObjectMapper objectMapper;
```

**逐行讲解**：

- `@Service`：告诉 Spring，这是一个业务服务类，Spring 启动时创建一个实例放进容器
- `@RequiredArgsConstructor`：Lombok 注解，自动生成一个包含所有 `final` 字段的构造方法
- 因为构造方法需要这三个参数，Spring 启动时会自动把容器里对应的 Bean 注入进来：
  - `embeddingProperties`：上一节那个配置对象
  - `restClientBuilder`：Spring 提供的 HTTP 客户端构建器（Spring 6 新增）
  - `objectMapper`：Jackson 的 JSON 解析器

### 代码块 2：核心方法 embed() —— 构造请求

```java
public float[] embed(String text) {
    log.debug("开始 Embedding，文本长度：{} 字符", text.length());

    RestClient restClient = restClientBuilder
            .baseUrl(embeddingProperties.baseUrl())
            .defaultHeader("Authorization", "Bearer " + embeddingProperties.apiKey())
            .defaultHeader("Content-Type", MediaType.APPLICATION_JSON_VALUE)
            .build();

    java.util.Map<String, Object> requestBody = java.util.Map.of(
            "model", embeddingProperties.model(),
            "input", text
    );
```

**逐行讲解**：

- 方法签名 `float[] embed(String text)`：输入一段文字，返回一串浮点数（向量）
- `restClientBuilder.baseUrl(...)`：把 yml 里配的 `http://127.0.0.1:8080/v1` 设为基础地址。后面所有请求 URL 都会拼在这个后面
- `defaultHeader("Authorization", "Bearer " + apiKey)`：OpenAI 兼容协议要求请求带 Authorization 头
- `requestBody`：要发给模型的 JSON 请求体，两个关键字段：
  - `model`：模型名
  - `input`：要做 Embedding 的文本
- **对比 ChatService**：ChatService 发的是 `"messages"`，EmbeddingService 发的是 `"input"`。这是 OpenAI 规范里两种接口的区别

### 代码块 3：核心方法 embed() —— 发请求拿响应

```java
    JsonNode response = restClient.post()
            .uri("/embeddings")
            .body(requestBody)
            .retrieve()
            .body(JsonNode.class);
```

**逐行讲解**：

- `.post()`：声明这是一个 POST 请求
- `.uri("/embeddings")`：拼到 baseUrl 后面，最终 URL 是 `http://127.0.0.1:8080/v1/embeddings`
- `.body(requestBody)`：请求体（上面构造的 Map）
- `.retrieve()`：执行请求
- `.body(JsonNode.class)`：把响应解析成 Jackson 的 JsonNode（一个通用的 JSON 树结构）

### 代码块 4：核心方法 embed() —— 提取向量

```java
    JsonNode embeddingNode = response
            .path("data")
            .path(0)
            .path("embedding");

    if (embeddingNode.isMissingNode() || !embeddingNode.isArray()) {
        throw new IllegalStateException("Embedding 响应格式异常，未找到 data[0].embedding");
    }

    float[] vector = new float[embeddingNode.size()];
    for (int i = 0; i < embeddingNode.size(); i++) {
        vector[i] = (float) embeddingNode.get(i).asDouble();
    }

    log.debug("Embedding 完成，维度：{}", vector.length);
    return vector;
}
```

**逐行讲解**：

响应的 JSON 长这样：

```json
{
  "data": [
    { "embedding": [0.023, -0.041, 0.087, ...] }
  ]
}
```

- `response.path("data")`：进到 data 节点（是个数组）
- `.path(0)`：取数组第 0 个元素
- `.path("embedding")`：进到 embedding 节点（就是向量数组）
- 整条链 `.path("data").path(0).path("embedding")` 就是在这个嵌套结构里逐层下钻
- `isMissingNode()` 检查：如果响应里没这个字段（说明模型返回格式不对），直接抛异常
- `for` 循环：把 JSON 数组的每一项转成 float，塞进 Java 的 float[]
- 最后返回 `vector`，长度通常是 4096（取决于模型）

**这一步的成果**：一段文字"今天天气很好" → `[0.023, -0.041, ..., -0.012]`（4096 个数字）

---

## 文件 4：EmbeddingTestController.java（测试接口）

**位置**：`src/main/java/com/example/aiagent/controller/EmbeddingTestController.java`
**作用**：调 `POST /api/embedding/test` 验证 EmbeddingService 工作正常

### 完整代码块讲解

```java
@RestController
@RequestMapping("/api/embedding")
@RequiredArgsConstructor
public class EmbeddingTestController {

    private final EmbeddingService embeddingService;
```

- `@RestController`：告诉 Spring 这是一个 HTTP 接口类，返回值自动转成 JSON
- `@RequestMapping("/api/embedding")`：这个类下所有接口的 URL 都以 `/api/embedding` 开头
- 注入 `EmbeddingService`（就是上一节的那个）

```java
@PostMapping("/test")
public Map<String, Object> testEmbedding(@RequestBody Map<String, String> request) {
    String text = request.getOrDefault("text", "hello");

    float[] vector = embeddingService.embed(text);

    float[] first5 = Arrays.copyOf(vector, Math.min(5, vector.length));

    return Map.of(
            "dimension", vector.length,
            "first5", first5,
            "message", "Embedding 成功"
    );
}
```

**逐行讲解**：

- `@PostMapping("/test")`：完整路径是 `/api/embedding/test`，POST 方法
- `@RequestBody Map<String, String> request`：把 HTTP 请求体的 JSON 解析成 Map。请求体形如 `{"text": "今天天气很好"}`
- `request.getOrDefault("text", "hello")`：取 text 字段，没传就用默认值
- `embeddingService.embed(text)`：调上一节的那个方法，拿到向量
- `Arrays.copyOf(vector, 5)`：只取前 5 个数字展示，因为完整向量有 4096 个，太长了
- 返回一个 Map，Spring 自动转成 JSON：`{"dimension": 4096, "first5": [...], "message": "..."}`

---

## 文件 5：KnowledgeDocumentEntity.java（文档表实体）

**位置**：`src/main/java/com/example/aiagent/entity/KnowledgeDocumentEntity.java`
**作用**：对应数据库的 `knowledge_document` 表

```java
@TableName("knowledge_document")
public class KnowledgeDocumentEntity {

    @TableId(type = IdType.AUTO)
    private Long id;

    private String title;
    private String sourceType;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
    // ... getter/setter
}
```

**逐行讲解**：

- `@TableName("knowledge_document")`：MyBatis-Plus 注解，告诉它这个类对应哪张表
- `@TableId(type = IdType.AUTO)`：主键，自增
- 5 个字段对应表里的 5 列：id, title, source_type, created_at, updated_at
- 这张表只记录"文档级"信息：文档叫什么、什么时候创建的
- **关系**：一个 document 可以对应多个 chunk（在 knowledge_chunk 表里通过 document_id 关联）

**当前我们只有 1 个文档**："公司员工手册（示例）"，但会被切成 14 个 chunk。

---

## 文件 6：KnowledgeChunkEntity.java（chunk 表实体）

**位置**：`src/main/java/com/example/aiagent/entity/KnowledgeChunkEntity.java`
**作用**：对应 `knowledge_chunk` 表，这是知识库的**核心存储**

```java
@TableName("knowledge_chunk")
public class KnowledgeChunkEntity {

    @TableId(type = IdType.AUTO)
    private Long id;                  // 主键

    private Long documentId;          // 外键，指向 knowledge_document.id
    private String content;           // chunk 的文本内容（"年假天数根据工龄确定..."）
    private Integer chunkIndex;       // 这是第几段（从 0 开始）
    private String embeddingJson;     // 向量数据，存成 JSON 字符串
    private String source;            // 来源描述（"公司员工手册 - 请假制度-年假"）
    private Integer charCount;        // 文本字符数
    private String status;            // 状态（active/disabled）
    private LocalDateTime createdAt;
}
```

**重点字段逐个讲**：

- `content`：最重要。这就是用户问问题时，模型要"看"的那段文字
- `embeddingJson`：第二重要。这是 content 做完 Embedding 后得到的 4096 维向量，存成 `"[0.023, -0.041, ...]"` 这种字符串
- `source`：用来在最终回答里告诉用户"这条信息来自哪里"。企业合规要求
- `status`：可以用 disabled 软删除某段，不用物理删除

**为什么 embeddingJson 是字符串而不是 BLOB**：调试方便，可以直接在数据库里看到向量。代价是占用空间大。企业实战会用向量数据库的原生类型替代。

---

## 文件 7：KnowledgeDocumentMapper.java

**位置**：`src/main/java/com/example/aiagent/mapper/KnowledgeDocumentMapper.java`
**作用**：操作 knowledge_document 表

```java
public interface KnowledgeDocumentMapper extends BaseMapper<KnowledgeDocumentEntity> {
}
```

**讲解**：空接口，啥都没写。继承 MyBatis-Plus 的 `BaseMapper`，自动有 `insert / deleteById / selectById / selectList` 等方法。零代码完成 CRUD。

---

## 文件 8：KnowledgeChunkMapper.java

**位置**：`src/main/java/com/example/aiagent/mapper/KnowledgeChunkMapper.java`
**作用**：操作 knowledge_chunk 表

```java
public interface KnowledgeChunkMapper extends BaseMapper<KnowledgeChunkEntity> {

    @Select("SELECT id, document_id, content, chunk_index, embedding_json, source, char_count, status, created_at " +
            "FROM knowledge_chunk WHERE status = 'active' ORDER BY document_id, chunk_index")
    List<KnowledgeChunkEntity> selectAllActive();
}
```

**讲解**：

- 前面继承 `BaseMapper`，自动有基础 CRUD
- 自定义了一个 `selectAllActive()` 方法，用 `@Select` 注解直接写 SQL
- 注意 SQL 里**必须显式列出 embedding_json 列**——这是之前踩过的坑。如果不写这一列，查询出来的 `embeddingJson` 字段会是 null，导致检索时算不出相似度

---

## 文件 9：KnowledgeBaseService.java（第一条线的核心）

**位置**：`src/main/java/com/example/aiagent/service/KnowledgeBaseService.java`
**作用**：初始化知识库。把 14 段硬编码文本逐个做 Embedding，存到数据库

### 代码块 1：类定义

```java
@Slf4j
@Service
@RequiredArgsConstructor
public class KnowledgeBaseService {

    private final KnowledgeDocumentMapper documentMapper;
    private final KnowledgeChunkMapper chunkMapper;
    private final EmbeddingService embeddingService;
    private final ObjectMapper objectMapper;
```

注入了 4 个依赖：两个 Mapper（操作数据库）、一个 EmbeddingService（做向量化）、一个 ObjectMapper（把 float[] 转 JSON 字符串）。

### 代码块 2：硬编码的知识库内容（COMPANY_POLICY_CHUNKS）

```java
private static final List<Map<String, String>> COMPANY_POLICY_CHUNKS = Arrays.asList(
    Map.of("title", "考勤制度-工作时间",
           "content", "公司实行标准工时制，工作时间为每周一至周五..."),
    Map.of("title", "考勤制度-迟到早退",
           "content", "迟到定义：上班打卡时间晚于 9:00 即为迟到..."),
    // ... 共 14 段
);
```

**讲解**：

- `static final`：常量，类加载时就初始化好
- 这是一个 List，每个元素是一个 Map（含 title 和 content 两个 key）
- 一共 14 段：考勤 3 段、请假 3 段、薪酬 2 段、报销 2 段、培训 2 段、IT 2 段
- **企业实战中这些文本来自上传的 PDF/Word 文件**，不是硬编码。这里硬编码是为了先理解原理

### 代码块 3：initializeKnowledgeBase() —— 幂等检查

```java
public Map<String, Object> initializeKnowledgeBase() {
    // 1. 幂等性检查
    long existingChunks = chunkMapper.selectCount(null);
    if (existingChunks > 0) {
        log.info("知识库已有 {} 条 chunk 数据，先清理后重新初始化", existingChunks);
        chunkMapper.delete(null);
        documentMapper.delete(null);
    }
```

**讲解**：

- `selectCount(null)`：查询表里有多少条记录。参数 null 表示不加任何条件
- 如果已经有数据（说明之前初始化过），先全部删除，再重建。这叫**幂等**——同一个接口调用多次，结果和调用一次一样
- `delete(null)`：删除所有记录。null 表示无条件删除

### 代码块 4：initializeKnowledgeBase() —— 创建文档记录

```java
    // 2. 创建文档记录
    KnowledgeDocumentEntity document = new KnowledgeDocumentEntity();
    document.setTitle("公司员工手册（示例）");
    document.setSourceType("manual");
    document.setCreatedAt(LocalDateTime.now());
    document.setUpdatedAt(LocalDateTime.now());
    documentMapper.insert(document);
    log.info("创建文档记录，ID: {}", document.getId());
```

**讲解**：

- 创建一个文档实体，设置字段
- `documentMapper.insert(document)`：插入数据库
- 插入后 `document.getId()` 能拿到数据库分配的自增 ID——这是 MyBatis-Plus 的默认行为
- 这个 ID 后面要存到每个 chunk 的 `documentId` 字段里，建立关联

### 代码块 5：initializeKnowledgeBase() —— 循环处理每个 chunk（最核心的循环）

```java
    int successCount = 0;
    int failCount = 0;
    int dimension = 0;

    for (int i = 0; i < COMPANY_POLICY_CHUNKS.size(); i++) {
        Map<String, String> chunkData = COMPANY_POLICY_CHUNKS.get(i);
        String content = chunkData.get("content");

        try {
            float[] vector = embeddingService.embed(content);
            dimension = vector.length;

            String embeddingJson = objectMapper.writeValueAsString(toFloatArray(vector));

            KnowledgeChunkEntity chunk = new KnowledgeChunkEntity();
            chunk.setDocumentId(document.getId());
            chunk.setContent(content);
            chunk.setChunkIndex(i);
            chunk.setEmbeddingJson(embeddingJson);
            chunk.setSource(document.getTitle() + " - " + chunkData.get("title"));
            chunk.setCharCount(content.length());
            chunk.setStatus("active");
            chunk.setCreatedAt(LocalDateTime.now());
            chunkMapper.insert(chunk);

            successCount++;
        } catch (Exception e) {
            failCount++;
            log.error("chunk 初始化失败", e);
        }
    }
```

**逐行讲解**：

这是第一条线**最核心的循环**，14 段文本要跑 14 次：

- `embeddingService.embed(content)`：把这段文本发给模型，拿回 4096 维的向量 `float[]`
- `objectMapper.writeValueAsString(...)`：把 float[] 转成 JSON 字符串 `"[0.023, -0.041, ...]"`
- 然后构造一个 `KnowledgeChunkEntity`，把所有字段都填上：
  - `documentId`：刚才创建的文档 ID
  - `content`：原始文本
  - `chunkIndex`：第几段（0~13）
  - `embeddingJson`：刚算出来的向量
  - `source`：拼接出可读的来源说明
  - `status`：active（启用）
- `chunkMapper.insert(chunk)`：存进数据库
- `try/catch`：单个 chunk 失败不影响其他 chunk

**这一步的成果**：数据库 knowledge_chunk 表里多了 14 行，每行的 `embedding_json` 字段都是 4096 维的向量

### 代码块 6：initializeKnowledgeBase() —— 返回结果

```java
    return Map.of(
            "totalChunks", COMPANY_POLICY_CHUNKS.size(),
            "successCount", successCount,
            "failCount", failCount,
            "dimension", dimension,
            "documentId", document.getId()
    );
}
```

返回一个 Map，Spring 自动转成 JSON 给调用方看。

### 代码块 7：listAllChunks() 和 getChunkDetail()

```java
public List<KnowledgeChunkEntity> listAllChunks() {
    LambdaQueryWrapper<KnowledgeChunkEntity> wrapper = new LambdaQueryWrapper<>();
    wrapper.select(...)   // 只查指定列（不查 embedding_json，太长）
           .eq(KnowledgeChunkEntity::getStatus, "active")
           .orderByAsc(...);
    return chunkMapper.selectList(wrapper);
}

public KnowledgeChunkEntity getChunkDetail(Long id) {
    return chunkMapper.selectById(id);
}
```

**讲解**：

- `LambdaQueryWrapper`：MyBatis-Plus 的链式查询构造器
- `wrapper.select(...)`：只查这几列，**故意不查 embedding_json**（前端展示用不到，且太长）
- `getChunkDetail` 用的是 BaseMapper 自带的 `selectById`，会查所有列

---

## 文件 10：KnowledgeBaseController.java（第一条线的入口）

**位置**：`src/main/java/com/example/aiagent/controller/KnowledgeBaseController.java`
**作用**：暴露 4 个 HTTP 接口

### 代码块 1：类定义

```java
@RestController
@RequestMapping("/api/knowledge")
@RequiredArgsConstructor
public class KnowledgeBaseController {

    private final KnowledgeBaseService knowledgeBaseService;
    private final VectorSearchService vectorSearchService;
```

注入了两个 service。`VectorSearchService` 是第二条线的服务，这里借用一下，提供检索测试接口。

### 代码块 2：4 个接口

```java
@PostMapping("/init")
public Map<String, Object> initialize() {
    return knowledgeBaseService.initializeKnowledgeBase();
}

@GetMapping("/chunks")
public List<KnowledgeChunkEntity> listChunks() {
    return knowledgeBaseService.listAllChunks();
}

@GetMapping("/chunks/{id}")
public KnowledgeChunkEntity getChunkDetail(@PathVariable Long id) {
    return knowledgeBaseService.getChunkDetail(id);
}

@PostMapping("/search")
public Map<String, Object> search(@RequestBody Map<String, Object> request) {
    String query = (String) request.getOrDefault("query", "");
    int topK = (int) request.getOrDefault("topK", 3);
    List<SearchResult> results = vectorSearchService.search(query, topK);
    return Map.of("query", query, "topK", topK,
                  "resultCount", results.size(), "results", results);
}
```

**讲解**：

| 接口 | 作用 | 调用谁的 |
|------|------|---------|
| POST /init | 初始化知识库 | KnowledgeBaseService |
| GET /chunks | 看所有 chunk | KnowledgeBaseService |
| GET /chunks/{id} | 看单个 chunk 详情 | KnowledgeBaseService |
| POST /search | 检索测试 | VectorSearchService |

`/search` 这个接口是给开发者**单独测试检索效果**用的，跟 RAG 聊天没关系。

---

## 第一条线总结

到这里第一条线（知识库准备）的所有代码都讲完了。回顾一下流程：

```text
你调用 POST /api/knowledge/init
  ↓
KnowledgeBaseController.initialize()
  ↓
KnowledgeBaseService.initializeKnowledgeBase()
  ↓
for 每个 chunk（14 次）:
  ├── 调 EmbeddingService.embed(文本)
  │     └── POST http://127.0.0.1:8080/v1/embeddings → llama.cpp
  │         返回 4096 维向量
  ├── 把向量转成 JSON 字符串
  └── 插入 knowledge_chunk 表
  ↓
返回：成功 14 个，维度 4096
```

现在数据库里有 14 行 chunk 数据，每行都有一个 4096 维向量。**准备工作完成，可以开始第二条线了。**

---

# 第三部分：第二条线 —— RAG 聊天

按代码执行顺序：先读检索 DTO → 再读检索服务 → 然后读 RAG 编排服务 → 最后读 RAG Controller。

## 文件 11：SearchResult.java（检索结果 DTO）

**位置**：`src/main/java/com/example/aiagent/dto/SearchResult.java`
**作用**：检索服务返回的结果对象

```java
public class SearchResult {
    private Long chunkId;       // chunk 的数据库 ID
    private String content;     // chunk 文本
    private String source;      // 来源
    private double similarity;  // 和问题的相似度
    private int chunkIndex;     // 第几段

    public SearchResult(Long chunkId, String content, String source,
                        double similarity, int chunkIndex) {
        // 构造方法，5 个字段都赋值
    }
    // getter/setter...
}
```

**讲解**：纯粹的"数据搬运工"，没有业务逻辑。检索服务算出一个 chunk 和问题的相似度后，把这两个东西打包成这个对象返回。

---

## 文件 12：VectorSearchService.java（核心检索）

**位置**：`src/main/java/com/example/aiagent/service/VectorSearchService.java`
**作用**：在 14 个 chunk 里找最相似的那几个

### 代码块 1：类定义和阈值

```java
@Slf4j
@Service
@RequiredArgsConstructor
public class VectorSearchService {

    private final EmbeddingService embeddingService;
    private final KnowledgeChunkMapper chunkMapper;
    private final ObjectMapper objectMapper;

    private static final double MIN_SIMILARITY = 0.4;
```

**讲解**：

- 注入了 3 个依赖
- `MIN_SIMILARITY = 0.4`：相似度阈值。低于 0.4 的 chunk 认为和问题无关，不返回
- 0.4 是个偏宽松的值，学习阶段用。企业实战可能用 0.5~0.6

### 代码块 2：search() —— 问题向量化 + 加载所有 chunk

```java
public List<SearchResult> search(String query, int topK) {
    // 1. 把用户问题转成向量
    float[] queryVector = embeddingService.embed(query);

    // 2. 从数据库加载所有 active 的 chunk
    List<KnowledgeChunkEntity> chunks = chunkMapper.selectAllActive();

    if (chunks.isEmpty()) {
        log.warn("知识库中没有 chunk 数据");
        return List.of();
    }
```

**逐行讲解**：

- `embeddingService.embed(query)`：**复用了第一条线的 EmbeddingService**。把用户问题也变成 4096 维向量
- `chunkMapper.selectAllActive()`：从数据库把 14 个 chunk 全部加载出来
- 为什么是"全量加载"？因为本阶段没有向量数据库，只能把所有向量拉到内存里逐个比较。生产环境会用 ANN 索引加速

### 代码块 3：search() —— 计算每个 chunk 的相似度

```java
    List<SearchResult> results = new ArrayList<>();

    for (KnowledgeChunkEntity chunk : chunks) {
        if (chunk.getEmbeddingJson() == null || chunk.getEmbeddingJson().isEmpty()) {
            continue;
        }

        try {
            float[] chunkVector = parseEmbeddingJson(chunk.getEmbeddingJson());
            double similarity = cosineSimilarity(queryVector, chunkVector);

            if (similarity >= MIN_SIMILARITY) {
                results.add(new SearchResult(
                        chunk.getId(),
                        chunk.getContent(),
                        chunk.getSource(),
                        similarity,
                        chunk.getChunkIndex()
                ));
            }
        } catch (Exception e) {
            log.error("解析 chunk {} 的向量失败", chunk.getId(), e);
        }
    }
```

**逐行讲解**：

- 遍历 14 个 chunk
- 跳过 `embeddingJson` 为空的（容错，正常不应该有）
- `parseEmbeddingJson(...)`：把数据库存的 JSON 字符串 `"[0.023, ...]"` 解析回 float[]
- `cosineSimilarity(queryVector, chunkVector)`：算两个向量的相似度
- 如果相似度 >= 0.4，封装成一个 SearchResult 加进结果列表
- 低于 0.4 的被过滤掉——**这就是"为什么知识库里没有的问题，模型会说未找到"的根源**

### 代码块 4：search() —— 排序取 topK

```java
    results.sort(Comparator.comparingDouble(SearchResult::getSimilarity).reversed());

    List<SearchResult> topResults = results.subList(0, Math.min(topK, results.size()));

    return topResults;
}
```

**逐行讲解**：

- `Comparator.comparingDouble(SearchResult::getSimilarity).reversed()`：按 similarity 降序排（最相关的排前面）
- `subList(0, Math.min(topK, results.size()))`：取前 topK 个。`Math.min` 防止越界（比如总共只有 2 个 chunk 但 topK=3）

### 代码块 5：cosineSimilarity() —— 余弦相似度算法

```java
private double cosineSimilarity(float[] a, float[] b) {
    if (a.length != b.length) {
        throw new IllegalArgumentException("向量维度不匹配: " + a.length + " vs " + b.length);
    }

    double dotProduct = 0.0;
    double normA = 0.0;
    double normB = 0.0;

    for (int i = 0; i < a.length; i++) {
        dotProduct += a[i] * b[i];
        normA += a[i] * a[i];
        normB += b[i] * b[i];
    }

    if (normA == 0.0 || normB == 0.0) {
        return 0.0;
    }

    return dotProduct / (Math.sqrt(normA) * Math.sqrt(normB));
}
```

**逐行讲解**：

- 先校验维度：问题向量和 chunk 向量必须都是 4096 维，否则算不了
- 一个 for 循环同时算三个值：
  - `dotProduct`：点积，对应位置相乘再累加
  - `normA`：向量 A 的模的平方（注意是平方，没开根号）
  - `normB`：向量 B 的模的平方
- `normA == 0` 检查：防止除零（虽然实际上不会出现全零向量）
- 返回 `dotProduct / (sqrt(normA) × sqrt(normB))`，这就是公式 `cos(A,B) = (A·B) / (|A|×|B|)`

### 代码块 6：parseEmbeddingJson()

```java
private float[] parseEmbeddingJson(String json) throws Exception {
    double[] doubles = objectMapper.readValue(json, double[].class);
    float[] floats = new float[doubles.length];
    for (int i = 0; i < doubles.length; i++) {
        floats[i] = (float) doubles[i];
    }
    return floats;
}
```

**讲解**：数据库存的是字符串 `"[0.023, ...]"`，用 Jackson 解析成 `double[]`，再转成 `float[]`。用 float 而不是 double 是为了省一半内存（4096 个数 × 14 个 chunk）。

---

## 文件 13：RagChatService.java（最终串联）

**位置**：`src/main/java/com/example/aiagent/service/RagChatService.java`
**作用**：把检索、Prompt 注入、大模型调用串起来。这是整个 RAG 的"总指挥"

### 代码块 1：类定义和依赖

```java
@Slf4j
@Service
@RequiredArgsConstructor
public class RagChatService {

    private final VectorSearchService vectorSearchService;       // 检索
    private final ConversationService conversationService;       // 会话管理（前几个阶段写的）
    private final ChatModelProperties chatModelProperties;       // chat 模型配置
    private final RestClient.Builder restClientBuilder;
    private final ObjectMapper objectMapper;
```

注入 5 个依赖。注意这里混用了第一阶段的 `ConversationService`（多轮对话）和第四阶段的 `VectorSearchService`（检索）。

### 代码块 2：RAG 专用 System Prompt

```java
private static final String RAG_SYSTEM_PROMPT = """
        你是一个基于公司知识库的智能问答助手。
        请严格遵守以下规则：

        1. 只根据以下【参考资料】回答用户的问题。
        2. 如果参考资料中没有相关信息，请回答"根据现有资料，未找到..."
        3. 不要编造任何信息。不要使用你自身的知识补充。
        4. 如果回答引用了参考资料，请说明引用了哪部分。
        5. 回答使用中文，先给结论，再给详细说明。

        【参考资料】：
        %s

        ---
        当前你只知道资料里的内容。如果用户问的问题和资料无关，请明确告知。
        """;
```

**逐行讲解**：

- `"""..."""`：Java 15+ 的文本块语法，可以写多行字符串不用拼接
- 5 条规则的作用：
  - 规则 1+3：防止模型用自身知识编造（防幻觉）
  - 规则 2：让模型诚实承认"不知道"
  - 规则 4：让回答可追溯
  - 规则 5：用户体验（先给结论）
- `%s`：占位符，后面用 `String.format` 把检索到的资料填进去
- **设计关键**：规则写在 `%s` 之前。这样模型先看到"我应该怎么回答"，再看到"资料有哪些"，效果比反过来好

### 代码块 3：chat() 步骤 1+2 —— 检索 + 处理会话

```java
public RagChatResponse chat(RagChatRequest request) {
    String question = request.getQuestion();

    // 步骤 1: 检索
    List<SearchResult> searchResults = vectorSearchService.search(question, request.getTopK());

    // 步骤 2: 处理会话 ID
    String convIdParam = StringUtils.hasText(request.getConversationId())
            ? request.getConversationId() : null;
    String conversationId;
    try {
        conversationId = conversationService.resolveConversationId(convIdParam, question);
    } catch (IllegalStateException e) {
        log.warn("会话 ID 无效，将创建新会话: {}", e.getMessage());
        conversationId = conversationService.resolveConversationId(null, question);
    }
```

**逐行讲解**：

- 步骤 1：直接调上一节的 `VectorSearchService.search()`，拿到最相似的几个 chunk
- 步骤 2：处理会话。逻辑是：
  - 如果前端传的 conversationId 为空 → 当作新会话
  - 如果传了但不存在（resolveConversationId 抛异常）→ 也当作新会话（容错）
  - 如果传了且存在 → 复用（多轮对话）

### 代码块 4：chat() 步骤 3 —— 没资料的短路处理

```java
    if (searchResults.isEmpty()) {
        log.info("RAG 检索无结果，直接返回未找到信息");
        conversationService.addMessage(conversationId, "user", question);
        conversationService.addMessage(conversationId, "assistant",
                "根据现有资料，未找到与您问题相关的信息。");
        return RagChatResponse.noResult(
                "根据现有资料，未找到与您问题相关的信息。", conversationId);
    }
```

**讲解**：

- 如果检索结果为空（所有 chunk 相似度都 < 0.4），就不调大模型了
- 直接返回固定话术"未找到"
- 但仍然把这次问答存进会话历史（保持对话完整性）
- **这是节省成本的优化**：没资料的时候调模型也是浪费 token

### 代码块 5：chat() 步骤 4+5 —— 拼接上下文 + 注入 Prompt

```java
    String context = searchResults.stream()
            .map(r -> String.format("[资料 %d] (来源: %s, 相关度: %.2f)\n%s",
                    searchResults.indexOf(r) + 1,
                    r.getSource(),
                    r.getSimilarity(),
                    r.getContent()))
            .collect(Collectors.joining("\n\n"));

    String ragSystemPrompt = String.format(RAG_SYSTEM_PROMPT, context);
```

**逐行讲解**：

- 用 Stream API 把每个 SearchResult 转成一段格式化文本：

  ```
  [资料 1] (来源: 公司员工手册 - 请假制度-年假, 相关度: 0.87)
  正式员工入职满一年后可享受带薪年假...
  ```

- 多个资料之间用 `\n\n` 分隔
- `String.format(RAG_SYSTEM_PROMPT, context)`：把拼好的资料文本填到 Prompt 模板的 `%s` 位置
- **这一步是 RAG 的灵魂**：把外部知识"塞进"了 Prompt

### 代码块 6：chat() 步骤 6+7 —— 保存用户消息 + 组装 messages

```java
    conversationService.addMessage(conversationId, "user", question);

    List<Map<String, String>> messages = new ArrayList<>();
    messages.add(Map.of("role", "system", "content", ragSystemPrompt));

    List<ChatMessage> history = conversationService.getRecentMessages(conversationId);
    for (ChatMessage msg : history) {
        messages.add(Map.of("role", msg.role(), "content", msg.content()));
    }
```

**逐行讲解**：

- 先把用户问题存进数据库（为下一轮对话做准备）
- 组装发给大模型的 messages 数组：
  - messages[0] = system（RAG Prompt，含检索资料）
  - messages[1...N] = 历史对话（从数据库取最近 20 条）
- 注意：用户当前的问题**已经在历史里了**（刚存的），所以不用单独再加一次

### 代码块 7：chat() 步骤 8+9 —— 调大模型 + 保存回答

```java
    String answer = callChatModel(messages);

    conversationService.addMessage(conversationId, "assistant", answer);
```

- `callChatModel(messages)`：调下面的私有方法，POST 到 `/v1/chat/completions`
- 拿到回答后，存进数据库的 assistant 消息

### 代码块 8：chat() 步骤 10 —— 构造响应

```java
    RagChatResponse response = new RagChatResponse();
    response.setAnswer(answer);
    response.setConversationId(conversationId);
    response.setHasReference(true);
    response.setReferences(
            searchResults.stream()
                    .map(r -> new RagChatResponse.Reference(
                            r.getChunkId(),
                            r.getContent().length() > 100
                                    ? r.getContent().substring(0, 100) + "..."
                                    : r.getContent(),
                            r.getSource(),
                            r.getSimilarity()))
                    .collect(Collectors.toList())
    );

    return response;
}
```

**讲解**：

- `setAnswer(answer)`：模型回答
- `setHasReference(true)`：标记"这次回答引用了资料"
- `setReferences(...)`：把每个检索到的 chunk 转成 Reference 对象
  - 注意 content 做了截断：超过 100 字的只展示前 100 字 + "..."
  - 因为完整内容可能很长，前端展示不需要全量
- 这个 references 数组就是"引用来源"——企业合规要求 AI 回答必须可追溯

### 代码块 9：callChatModel() —— 调用大模型

```java
private String callChatModel(List<Map<String, String>> messages) {
    RestClient restClient = restClientBuilder
            .baseUrl(chatModelProperties.baseUrl())
            .defaultHeader("Authorization", "Bearer " + chatModelProperties.apiKey())
            .defaultHeader("Content-Type", MediaType.APPLICATION_JSON_VALUE)
            .build();

    Map<String, Object> requestBody = Map.of(
            "model", chatModelProperties.model(),
            "temperature", 0.1,
            "stream", false,
            "messages", messages
    );

    JsonNode response = restClient.post()
            .uri("/chat/completions")
            .body(requestBody)
            .retrieve()
            .body(JsonNode.class);

    JsonNode content = response
            .path("choices")
            .path(0)
            .path("message")
            .path("content");

    if (content.isMissingNode() || !content.isTextual()) {
        throw new IllegalStateException("大模型响应格式异常：" + response);
    }

    return content.asText();
}
```

**逐行讲解**：

- 这个方法和 `EmbeddingService.embed()` 的结构几乎一样，区别在：
  - 请求体字段：embedding 用 `input`，chat 用 `messages`
  - URL：embedding 是 `/embeddings`，chat 是 `/chat/completions`
  - 响应路径：embedding 是 `data[0].embedding`，chat 是 `choices[0].message.content`
- `temperature: 0.1`：**比普通聊天的 0.7 低很多**。RAG 需要精确稳定的回答，不要创造性
- `stream: false`：非流式返回，等模型一次性生成完

---

## 文件 14：RagChatController.java（第二条线的入口）

**位置**：`src/main/java/com/example/aiagent/controller/RagChatController.java`

```java
@RestController
@RequestMapping("/api/chat")
@RequiredArgsConstructor
public class RagChatController {

    private final RagChatService ragChatService;

    @PostMapping("/rag")
    public RagChatResponse ragChat(@Valid @RequestBody RagChatRequest request) {
        return ragChatService.chat(request);
    }
}
```

**讲解**：最简单的 Controller。一个接口 `POST /api/chat/rag`，直接委托给 `RagChatService.chat()`。

`@Valid` 触发 RagChatRequest 上的校验注解（如 question 的 @NotBlank）。

---

## 第二条线总结

```text
用户调用 POST /api/chat/rag  {"question": "年假有几天"}
  ↓
RagChatController.ragChat()
  ↓
RagChatService.chat()
  │
  ├── 步骤 1: VectorSearchService.search("年假有几天", topK=3)
  │            │
  │            ├── EmbeddingService.embed("年假有几天") → 问题向量
  │            │     └── POST /v1/embeddings → llama.cpp
  │            ├── 从 DB 加载 14 个 chunk 向量
  │            ├── 逐个计算余弦相似度
  │            ├── 过滤掉相似度 < 0.4 的
  │            ├── 按相似度降序排序，取前 3 个
  │            └── 返回 3 个 SearchResult
  │
  ├── 步骤 2: 处理会话 ID（新建或复用）
  │
  ├── 步骤 3: 如果没检索到 → 直接返回"未找到"，不调模型
  │
  ├── 步骤 4: 把 3 个 chunk 拼成上下文文本
  │
  ├── 步骤 5: 把上下文填进 RAG_SYSTEM_PROMPT 的 %s 位置
  │
  ├── 步骤 6: 把用户问题存进会话历史
  │
  ├── 步骤 7: 组装 messages = [system(RAG Prompt)] + [历史对话]
  │
  ├── 步骤 8: 调用 callChatModel(messages)
  │            └── POST /v1/chat/completions → llama.cpp
  │                模型看着注入的资料生成回答
  │
  ├── 步骤 9: 把模型回答存进会话历史
  │
  └── 步骤 10: 返回 { answer, references: [...] }
```

---

# 最后：两条线的关系图

```text
                ┌─────────────────────────────────┐
                │     EmbeddingService（共用）      │
                │  把文字 → 4096 维向量             │
                └─────────────────────────────────┘
                    ▲                        ▲
                    │ 谁在用它                │
                    │                        │
        ┌───────────┴────────┐   ┌───────────┴──────────┐
        │   第一条线          │   │   第二条线             │
        │                     │   │                       │
        │  知识库准备          │   │  RAG 聊天              │
        │  (离线，做一次)      │   │  (在线，每次提问都跑)   │
        │                     │   │                       │
        │  对 14 段文本做      │   │  对用户问题做          │
        │  Embedding，存库     │   │  Embedding，去库里找   │
        │                     │   │  相似的 chunk          │
        └─────────────────────┘   └───────────────────────┘
```

**EmbeddingService 是两条线共用的底层**。第一条线用它把知识库文本变成向量存起来，第二条线用它把用户问题变成向量去匹配。

---

# 阅读完成后自测（8 题）

```text
1. EmbeddingService.embed() 把文本变成了什么？
   → 一串 4096 个浮点数（float[]）

2. knowledge_chunk 表的 embedding_json 字段存的是什么？
   → 向量的 JSON 字符串，形如 "[0.023, -0.041, ...]"

3. 第一条线的入口接口是什么？它循环了几次 Embedding 调用？
   → POST /api/knowledge/init，循环 14 次（每段文本一次）

4. 余弦相似度的计算步骤是什么？
   → 算点积 + 两个向量的模，最后 点积 / (模A × 模B)

5. MIN_SIMILARITY = 0.4 起什么作用？
   → 过滤掉相似度太低的 chunk，只保留相关的

6. RAG 的 System Prompt 有 5 条规则，分别防什么？
   → 防幻觉（规则 1、3）、防不懂装懂（规则 2）、可追溯（规则 4）、用户体验（规则 5）

7. RagChatService.chat() 有 10 个步骤，能说出几个？
   → 检索 → 处理会话 → 没资料就短路 → 拼上下文 → 注入Prompt
     → 存用户消息 → 组装messages → 调模型 → 存回答 → 返回

8. 为什么 RAG 调用大模型时 temperature = 0.1？
   → RAG 需要精确稳定，不要创造性
```

如果这 8 题都能用自己的话答出来，第四阶段的代码你就读懂了。
