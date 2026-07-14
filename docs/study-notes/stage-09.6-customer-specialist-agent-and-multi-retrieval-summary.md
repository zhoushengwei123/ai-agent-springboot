# 第 9.6 阶段总结：领域 SpecialistAgent 与 KnowledgeAgent 多路召回

## 1. 本阶段做了什么

执行顺序：

1. 新建领域 Agent 协议与注册表，定义七个角色的任务边界、工具声明和执行约束。
2. 在 `/chat-graph` 的单任务模型调用前校验 `taskType -> agentRole`，并把角色约束写入子任务 Prompt。
3. 新建 KnowledgeAgent 检索路由器，增加 Exact Recall 与受预算的确定性 Multi-Query。
4. 让原有 Dense + Sparse + Weighted RRF + Rerank 链路按路由计划执行并合并候选。
5. 新增角色隔离、角色错配、Multi-Query 上限、编号保护测试并完成全量回归。

## 2. 为什么要做

第 9.5 阶段已经按任务注入工具，但角色信息仍主要是路由结果。若没有一个独立、可验证的角色协议，未来修改
`taskType` 或 Prompt 时可能出现“InvoiceAgent 实际处理售后任务”的配置漂移。

单路检索同样有短板：Dense 不擅长业务编号，Sparse 对口语化问题不稳定。多路召回的目的不是多建几个 RAG，
而是让所有知识型任务通过一个可审计入口补齐这两类召回缺口。

## 3. 这么做的原因（设计取舍）

| 决策 | 采用原因 | 不采用的方案 |
|---|---|---|
| 角色协议 + Dispatcher 双层校验 | Prompt 只能引导，不能做授权；模型调用前必须能拒绝角色错配 | 仅给每个 Agent 写不同 Prompt |
| 角色共享同一个 ChatModel | 当前专业化来自任务、工具、数据和输出边界；没有评测证据不增加模型成本 | 为了“多 Agent”强行使用多个模型 |
| 确定性 Multi-Query | 高频客服短句可稳定扩展，不新增 LLM 延迟、token 成本或注入面 | 每次检索再调用一个 LLM 改写 |
| Exact Recall 与 Sparse 共用 ES 过滤 | 不复制知识库；租户/空间/版本过滤只维护一份 | 新建第二套索引或在 Java 侧过滤 |
| RRF 继续按 rank 融合 | 向量距离和 BM25 分数没有统一量纲 | 直接相加不同召回分数 |

边界：Multi-Query 的候选合并当前只保留各通道的最佳 rank；第 9.7 阶段再为每个子任务补 deadline、重试和成本账本。

## 4. 改动文件清单

| 文件路径 | 类型 | 作用 |
|---|---|---|
| `customer/agent/specialist/CustomerSpecialistAgentProfile.java` | 新增 | 领域角色协议 |
| `customer/agent/specialist/CustomerSpecialistAgentRegistry.java` | 新增 | 七类角色注册与错配校验 |
| `customer/agent/graph/CustomerServiceAgentGraphService.java` | 修改 | 模型调用前角色校验并注入角色约束 |
| `customer/rag/CustomerKnowledgeRetrievalRouter.java` | 新增 | Exact/Multi-Query 受预算路由 |
| `customer/rag/CustomerKnowledgeHybridRetrievalService.java` | 修改 | 多查询 Dense/Sparse、候选合并和策略 trace |
| `customer/rag/CustomerKnowledgeElasticKeywordSearchService.java` | 修改 | Exact Recall ES 查询 |
| `customer/rag/config/CustomerRagRetrievalProperties.java` | 修改 | Multi-Query 配置与校验 |
| `application.yml` | 修改 | Multi-Query 默认预算 |
| `CustomerSpecialistAgentRegistryTest.java` | 新增 | 角色能力隔离与错配测试 |
| `CustomerKnowledgeRetrievalRouterTest.java` | 新增 | 多查询、编号保护与预算测试 |

## 5. 验收结果

```powershell
mvn "-Dtest=CustomerSpecialistAgentRegistryTest,CustomerKnowledgeRetrievalRouterTest,CustomerKnowledgeElasticKeywordSearchServiceTest,CustomerTaskDispatcherTest" test
```

真实结果：`Tests run: 8, Failures: 0, Errors: 0, Skipped: 0`。

```powershell
mvn test
```

真实结果：`Tests run: 127, Failures: 0, Errors: 0, Skipped: 0`，`BUILD SUCCESS`。

另执行：

```powershell
mvn -DskipTests compile
```

真实结果：`BUILD SUCCESS`。构建仍有项目既有的 Spring/Kafka deprecated 警告；本阶段没有新增编译错误。

没有运行真实 RAG/LLM HTTP：本地当前无可用 ChatModel。该限制不影响本阶段的角色协议、查询路由、参数上限测试，
但不应把它解释为线上召回效果已验收。

## 6. ★ 一道面试常问八股文题目

### 题目：Multi-Agent 和多路 RAG 召回有什么区别，为什么不能混为一谈？

### 标准答案

1. Multi-Agent 是任务编排层：解决“哪个受控角色负责哪项业务任务”，核心是权限、状态、协作和结果聚合。
2. 多路召回是检索层：解决“同一知识问题怎样从 Dense、Sparse、Exact 等不同索引信号中找齐证据”。
3. 两者的连接点是 KnowledgeAgent：它是一个业务角色，但内部检索必须由中心化 Retrieval Router 统一完成。
4. 不能让每个业务 Agent 自建 RAG，否则会发生成本重复、融合标准不一致、引用无法审计和租户过滤漂移。

### 本项目如何体现

`CustomerTaskDispatcher` 把知识任务路由到 `KNOWLEDGE_AGENT`；该角色只可调用 `searchCustomerKnowledge`。
工具内部复用客服 RAG，`CustomerKnowledgeRetrievalRouter` 决定 Exact/Multi-Query，
`CustomerKnowledgeHybridRetrievalService` 统一执行 Dense + Sparse + RRF + Rerank。

### 加分点 / 深挖追问

生产里不能直接相加 BM25 与向量分数；应使用 rank-based RRF 或先做可比较的分数校准。Multi-Query 必须有限额，
否则会放大 embedding、ES、Rerank 延迟和成本。
