# 第 4 阶段总结：Advisor 重写 RAG

## 1. 本阶段做了什么

执行顺序：

```text
1. 核对主纲第 4 阶段目标：Advisor + VectorStore 重写 RAG
2. 查看现有手写 RAG：RagChatService / HybridSearchService / VectorSearchService / RerankService
3. 核对 Spring AI 2.0 本地依赖真实 API：
   - CallAdvisor#adviseCall(ChatClientRequest, CallAdvisorChain)
   - VectorStore#similaritySearch(SearchRequest)
   - Prompt#augmentSystemMessage(...)
4. pom.xml 引入 spring-ai-vector-store
5. 新增 springai/rag 包：
   - VectorStore 适配器
   - 自定义 HybridRetrievalAdvisor
   - SpringAiRagChatService
   - SpringAiRagChatController
6. 新增 HybridRetrievalAdvisorTest
7. 运行定向测试和全量单测
8. 更新主纲第 4 阶段状态
```

文件清单：

```text
pom.xml
src/main/java/com/example/aiagent/springai/rag/SpringAiRagAdvisorContext.java
src/main/java/com/example/aiagent/springai/rag/SpringAiPgVectorStoreAdapter.java
src/main/java/com/example/aiagent/springai/rag/HybridRetrievalAdvisor.java
src/main/java/com/example/aiagent/springai/rag/SpringAiRagChatService.java
src/main/java/com/example/aiagent/springai/rag/SpringAiRagChatController.java
src/test/java/com/example/aiagent/springai/rag/HybridRetrievalAdvisorTest.java
docs/study-notes/stage-04-advisor-rag-summary.md
docs/study-notes/stage-04-advisor-rag-code-reading-guide.md
```

## 2. 为什么要做

原来的 `RagChatService` 是手写编排：业务 Service 同时负责检索、拼 Prompt、调用模型、保存会话、组装响应。功能能跑，但职责集中，后续要叠加 Memory、Tool、Review、Human Approval 时，Service 会越来越像“流程脚本”。

Spring AI 的 Advisor 模式解决的是“请求进入模型前后可插拔增强”的问题。RAG 本质上就是一次请求前增强：先检索外部知识，再把知识注入 Prompt。因此把 RAG 移到 Advisor 链，可以让 ChatClient 调用保持简洁，也能和 Memory Advisor、ToolCallingAdvisor、后续 ReviewAdvisor 组合。

不做这一阶段的代价：

```text
1. RAG 永远停留在手写流程，无法讲清 Spring AI Advisor 的生产价值
2. 后续 Review / Human Approval 继续堆在 Service，链路不可组合
3. 面试时只能讲“我会手写 RAG”，讲不出“框架化 RAG 怎么拆”
```

## 3. 这么做的原因（设计取舍）

### 取舍 1：自定义 Advisor，而不是直接套 QuestionAnswerAdvisor

本阶段选择 `HybridRetrievalAdvisor`。

原因：

```text
1. 项目已有 HybridSearchService：向量检索 + 关键词检索 + RRF
2. 项目已有 RerankService：llm-judge / tei / none 三种 provider
3. 直接套 QuestionAnswerAdvisor 容易退化成“只会向量检索”
4. 自定义 Advisor 更能体现企业 RAG：召回、融合、精排、引用来源都可控
```

主纲允许“QuestionAnswerAdvisor 或自定义 RetrievalAdvisor”，本阶段选后者。

### 取舍 2：引入 VectorStore 接口，但不直接迁移官方 PgVectorStore 表结构

本阶段新增 `SpringAiPgVectorStoreAdapter`，它实现 Spring AI `VectorStore`，但底层仍调用现有 `VectorSearchService`。

原因：

```text
1. 当前项目已经有 pgvector halfvec + HNSW + 自定义表结构
2. 官方 PgVectorStore 更适合从零开始，不适合本阶段强行迁移历史表
3. 适配器可以先统一成 Spring AI Document 抽象
4. 写入、删除仍走 KnowledgeUploadService / KnowledgeManagementService，避免双写
```

这属于“适配器迁移”，不是“重建知识库”。

### 取舍 3：复用 ChatMemory Advisor，不在 Service 手动保存消息

`SpringAiRagChatService` 只调用 `ConversationService.resolveConversationId(...)` 创建会话，不再手动 `addMessage(...)`。

原因：

```text
1. 第 3 阶段已经用 MessageChatMemoryAdvisor 管理消息加载和保存
2. 如果 Service 再手动保存，会导致 user / assistant 消息重复入库
3. RAG Advisor 只负责检索增强，Memory Advisor 只负责会话记忆，边界清楚
```

## 4. 改动文件清单

| 文件路径 | 改动类型 | 一句话作用 |
|---|---|---|
| `pom.xml` | 修改 | 引入 `spring-ai-vector-store`，使用 Spring AI VectorStore 抽象 |
| `src/main/java/com/example/aiagent/springai/rag/SpringAiRagAdvisorContext.java` | 新增 | 统一 Advisor context key，避免字符串散落 |
| `src/main/java/com/example/aiagent/springai/rag/SpringAiPgVectorStoreAdapter.java` | 新增 | 把现有 pgvector 检索适配成 Spring AI `VectorStore` |
| `src/main/java/com/example/aiagent/springai/rag/HybridRetrievalAdvisor.java` | 新增 | 在 ChatClient 调模型前执行混合检索 + rerank + Prompt 注入 |
| `src/main/java/com/example/aiagent/springai/rag/SpringAiRagChatService.java` | 新增 | Advisor 版 RAG 业务入口，组合 Memory Advisor 和 Retrieval Advisor |
| `src/main/java/com/example/aiagent/springai/rag/SpringAiRagChatController.java` | 新增 | 暴露 `POST /api/v2/rag/chat` |
| `src/test/java/com/example/aiagent/springai/rag/HybridRetrievalAdvisorTest.java` | 新增 | 验证 Advisor 会注入资料并返回引用来源 |
| `docs/agent-production-master-plan-v2.md` | 修改 | 标记第 4 阶段完成 |

## 5. 验收结果

### 5.1 定向单测

命令：

```powershell
mvn -q -Dtest=HybridRetrievalAdvisorTest test
```

真实结果：

```text
Exit code: 0
```

说明：终端只输出了 Mockito/JDK 动态 agent warning，无失败用例。

### 5.2 全量单测

命令：

```powershell
mvn test
```

真实输出关键行：

```text
[INFO] Tests run: 40, Failures: 0, Errors: 0, Skipped: 0
[INFO] BUILD SUCCESS
[INFO] Total time:  7.199 s
[INFO] Finished at: 2026-06-28T03:48:10+08:00
```

补充说明：测试日志里的中文出现乱码，是 Windows 终端显示编码问题；源码文件按 UTF-8 读取和写入，文件未坏。

### 5.3 接口验证

本阶段新增接口：

```text
POST /api/v2/rag/chat
```

请求示例：

```json
{
  "conversationId": null,
  "question": "年假有几天？",
  "topK": 3
}
```

真实接口冒烟命令：

```powershell
mvn spring-boot:run "-Dspring-boot.run.arguments=--server.port=18081"
```

```powershell
$body = @{ conversationId = $null; question = '年假有几天？'; topK = 3 } | ConvertTo-Json -Depth 5
$client = [System.Net.Http.HttpClient]::new()
$content = [System.Net.Http.StringContent]::new($body, [System.Text.Encoding]::UTF8, 'application/json')
$response = $client.PostAsync('http://127.0.0.1:18081/api/v2/rag/chat', $content).GetAwaiter().GetResult()
"StatusCode=$([int]$response.StatusCode)"
$bytes = $response.Content.ReadAsByteArrayAsync().GetAwaiter().GetResult()
[System.Text.Encoding]::UTF8.GetString($bytes)
```

真实输出关键行：

```text
StatusCode=200
{"answer":"根据现有资料，未找到与您问题相关的信息。","conversationId":"5b37a5c9-5776-4ae5-b0e3-ec70ec2ba4a7","hasReference":false,"references":[],"trace":null}
```

说明：本机 `8081` 当时已有旧应用进程占用，旧进程没有 `/api/v2/rag/chat`，所以使用 `18081` 临时启动当前工作区代码做验收。返回 `hasReference=false` 是因为当前知识库/Rerank 后没有保留可引用资料，不影响接口链路验收。

风险提醒：接口冒烟会写入 `chat_session` / `chat_message` 会话记录；本次已实际写入测试会话。

## 6. ★ 一道面试常问八股文题目

### 题目

Spring AI 的 Advisor 是什么？它和 Spring AOP 有什么相同点和不同点？如何用 Advisor 实现 RAG？

### 标准答案

1. Advisor 是 ChatClient 调用链上的拦截/增强机制。
2. 它可以在模型调用前修改请求，比如注入系统提示、加载记忆、检索知识库、追加工具定义。
3. 它也可以在模型调用后处理响应，比如保存记忆、记录 trace、做输出校验。
4. 和 AOP 的相同点：都是在核心逻辑前后插入横切逻辑，把通用能力从业务代码中解耦。
5. 和 AOP 的不同点：AOP 拦截 Java 方法调用，Advisor 拦截 ChatClient 的模型请求；Advisor 面向 Prompt、Message、ChatResponse、context，不是面向任意 Java 方法。
6. 用 Advisor 实现 RAG 的流程：
   - 从请求 context 取用户问题和 topK
   - 调用 VectorStore / Retriever 检索相关 Document
   - 可选执行混合检索、rerank
   - 把资料拼成上下文
   - 增强 system prompt
   - 调用下游模型
   - 把 references 放入响应 context

### 本项目如何体现

本项目新增 `HybridRetrievalAdvisor`：

```text
ChatClient.prompt()
  -> MessageChatMemoryAdvisor：加载会话历史
  -> HybridRetrievalAdvisor：HybridSearchService.search() + Rerank + Prompt 注入
  -> ChatModelCallAdvisor：调用模型
```

同时新增 `SpringAiPgVectorStoreAdapter`，把现有 pgvector halfvec/HNSW 检索适配成 Spring AI `VectorStore` 抽象，为后续切换官方 `QuestionAnswerAdvisor` 或标准 `VectorStore` 链路留入口。

### 加分点 / 深挖追问

1. Advisor 顺序重要吗？

答：重要。Memory Advisor 通常先恢复会话上下文，RAG Advisor 再注入本轮资料，最后模型调用。后续 ReviewAdvisor 应该放在模型响应之后做质量门禁。

2. 为什么不用纯 prompt 做 RAG？

答：纯 prompt 只能告诉模型“你要检索”，但模型不会真的访问数据库。RAG 的检索必须由后端在模型调用前完成，Advisor 正好承载这个后端增强步骤。

3. RAG 检索不到内容怎么办？

答：本项目在 Advisor 里注入“无资料”信号，要求模型回答“根据现有资料，未找到与您问题相关的信息”。手写版则在 Service 层短路返回。两种方式各有取舍：短路省 token，Advisor 注入保留完整 ChatClient 链。
