# Stage 13 客服知识库 RAG 产品化阶段总结

> 阶段状态：已完成，2026-07-02 已完成增强版 RAG  
> 对应主线：智能客服 Agent 平台产品化改造阶段 3  
> 本阶段目标：把客服 RAG 从基础 vector-only 闭环增强为 Elasticsearch + pgvector + RRF + Rerank + Spring AI grounded answer 的可复用检索问答内核

---

## 0. 2026-07-02 增强版交付补充

本次增强把 `/api/v1/cs/rag/chat` 从“单路 pgvector 向量检索”升级为最终版 RAG 子系统入口：

```text
用户问题
  -> 租户 / 知识空间 / 会话校验
  -> pgvector 向量召回 active chunk
  -> Elasticsearch + IK 中文关键词召回 active chunk
  -> Weighted RRF 去重融合
  -> 复用 RerankService 精排
  -> Spring AI ChatClient grounded answer
  -> citations / retrievedChunks / trace 返回
  -> cs_knowledge_retrieval_log.trace_json 落库
```

新增接口：

```text
接口：http://localhost:18081/api/v1/cs/rag/elasticsearch/rebuild
body：
{
  "tenantId": 1,
  "knowledgeSpaceId": 1
}
```

真实验收结果：

```text
mvn -DskipTests compile
结果：BUILD SUCCESS

docker build -t ai-elasticsearch-ik:8.11.3 docker/elasticsearch-ik
结果：成功，IK 插件安装成功。

POST /api/v1/cs/rag/elasticsearch/rebuild
结果：tenantId=1、knowledgeSpaceId=1 写入 ES chunk 数 indexedCount=96。

POST /api/v1/cs/rag/chat
问题：RAG召回引用知识缺口分析
结果：hitStatus=HIT，citations=3，retrievedChunks=50。
trace：keywordCandidates=20，rrfCandidates=20，rerankCandidates=3。

SQL 验证：
cs_knowledge_retrieval_log.retrieval_strategy = HYBRID_RERANK
trace_json.keywordCandidates = 20
trace_json.rrfCandidates = 20
trace_json.rerankCandidates = 3
```

## 0.1 2026-07-02 真实售后政策知识库补强

本次补强解决的问题：

```text
原种子知识库是“生产级业务知识切片”的占位数据，不是真正售后政策。
因此 rag/chat 虽然能 HIT，但 Spring AI grounded answer 会判断资料不足并拒答。
这不是生成错误，而是知识源不足。

本次已补充真实售后政策知识源，并通过正式 import-text 接口重新入库。
```

新增/修改内容：

| 文件路径 | 改动类型 | 作用 |
|---|---|---|
| `docs/knowledge-base/after-sales-refund-policy.md` | 修改 | 扩展为 2026 电商售后服务政策，覆盖七天无理由、质量问题、物流异常、退款时效、运费、发票、优惠券、投诉升级、材料要求、人工接管 |
| `src/main/java/com/example/aiagent/customer/rag/config/CustomerRagImportProperties.java` | 新增 | 新增 `customer.rag.importing.chunk-max-chars`，把导入切片大小从硬编码改为配置 |
| `src/main/java/com/example/aiagent/customer/rag/CustomerKnowledgeRagService.java` | 修改 | import-text 使用配置化 chunk 大小，避免本地 embedding 服务输入过长 |
| `src/main/java/com/example/aiagent/customer/rag/CustomerKnowledgeElasticsearchClient.java` | 修改 | 新增 `deleteByQuery`，支持 ES 索引重建前清理旧文档 |
| `src/main/java/com/example/aiagent/customer/rag/CustomerKnowledgeElasticsearchIndexService.java` | 修改 | `rebuildKnowledgeSpace` 先删除 tenant + knowledgeSpace 旧 ES 文档，再写入当前 ACTIVE chunk |
| `src/main/resources/application.yml` | 修改 | 新增 `customer.rag.importing.chunk-max-chars: 220` |

真实接口验收：

```text
POST http://localhost:18081/api/v1/cs/rag/spaces
结果：knowledgeSpaceId=12，spaceCode=RETAIL_AFTER_SALES_POLICY。

POST http://localhost:18081/api/v1/cs/rag/documents/import-text
结果：documentId=123，documentVersionId=124，versionNo=2，chunkCount=35，embeddingCount=35，versionStatus=ACTIVE。

POST http://localhost:18081/api/v1/cs/rag/elasticsearch/rebuild
结果：indexedCount=35。

POST http://127.0.0.1:9200/cs_knowledge_chunk_v1/_count
过滤 tenantId=1、knowledgeSpaceId=12
结果：count=35。
```

最终 RAG 抽测：

```text
问题 1：物流三天没更新了，再不处理我就投诉到 12315，平台应该怎么处理？
结果：hitStatus=HIT，citations=5，retrieved=35。
答案：能回答发起物流异常工单、24 小时催查、5-15 元优惠券安抚、丢件后补发或退款、12315 高风险升级。

问题 2：签收已经超过七天了，但是商品有质量问题还能退吗？需要什么材料？
结果：hitStatus=HIT，citations=5，retrieved=35。
答案：能回答不能按七天无理由处理，但可按质量问题售后处理，并要求照片、视频、面单等材料。

问题 3：订单完成后我想补开发票，可以补开吗？电子发票多久能开好？
结果：hitStatus=HIT，citations=5，retrieved=35。
答案：能回答补开发票条件、180 天限制、电子发票 1-3 个工作日。
```

修复过程中发现的生产级问题：

```text
1. 本地 embedding 服务单段输入过长会报：
   input is too large to process. increase the physical batch size
   因此导入切片大小不能硬编码为 650，需要配置化。

2. 同一文档导入 v2 后，PG 旧 chunk 已 DISABLED，但 ES rebuild 如果只追加/覆盖 active chunk，
   旧 ES 文档仍可能参与关键词召回。
   因此 rebuild 必须先按 tenantId + knowledgeSpaceId 清理旧 ES 文档，再从 PG 当前 ACTIVE chunk 重建。
```

当前剩余边界：

```text
答案已能根据真实售后政策回答，不再因为占位知识拒答。
但 import-text 仍是“段落优先 + 字符上限”的文本切片；
个别 citation 可能把相邻 FAQ 标题带入同一个 chunk。
后续如果继续提高 citation 边界质量，应把 Markdown 标题识别纳入切片规则。
```

## 1. 本阶段做了什么

执行顺序：

```text
1. 读取阶段 3 规划和 cs_knowledge_* 表结构。
2. 对比现有 RAG/JTB debug 代码，确定不改旧 rag_* 链路，而是新增客服专用 customer.rag 包。
3. 新增客服知识库 Entity，映射 cs_knowledge_space / document / version / chunk / embedding / retrieval_log / message_citation。
4. 新增客服知识库 Mapper，包含 pgvector halfvec 写入和 active 版本向量检索 SQL。
5. 新增 DTO：创建知识空间、导入文本文档、客服 RAG 问答、citation 返回。
6. 新增 CustomerKnowledgeRagService，实现知识空间、文档版本导入、chunk/embedding、active 切换、检索问答、citation 入库。
7. 新增 CustomerKnowledgeRagController，暴露 /api/v1/cs/rag 接口。
8. 更新 AiAgentApplication 的 MapperScan，加入 customer.rag.mapper。
9. 编译验证。
10. 临时使用 18081 启动项目并完成接口验证。
11. 停止 18081 临时测试进程，不影响用户本机 8081。
12. 补齐阶段总结、阅读指南，并同步主文档。
```

接口清单：

| 方法 | 地址 | 作用 |
|---|---|---|
| POST | `/api/v1/cs/rag/spaces` | 创建或复用客服知识空间 |
| POST | `/api/v1/cs/rag/documents/import-text` | 导入文本文档，生成版本、chunk、embedding，并可激活 |
| POST | `/api/v1/cs/rag/chat` | 基于客服知识库检索问答，强制 citation 和低置信度兜底 |

---

## 2. 为什么要做

前面阶段已经有：

```text
阶段 1：客户、会话、消息、工单底座。
阶段 2：意图识别与路由。
```

但是智能客服要能落地，还必须能回答“基于企业资料”的问题。

生产客服 RAG 不能只是 debug 搜索，它必须具备：

```text
1. 知识空间：不同租户、不同业务知识隔离。
2. 文档版本：文档更新先进入 STAGING，再激活 ACTIVE。
3. stable_chunk_key：支持文档更新 diff 和版本追踪。
4. active version：线上问答只查当前生效版本。
5. citation：回答必须能追溯到文档、版本、chunk。
6. 低置信度兜底：没有可靠资料时不能编造。
7. retrieval log：每次召回可回放、可评估、可排查。
```

---

## 3. 这么做的原因（设计取舍）

| 设计点 | 当前选择 | 没选的方案 | 原因 |
|---|---|---|---|
| 包结构 | `customer.rag` | 继续改旧 `service/RagChatService` | 产品化客服知识库和学习 RAG 双轨并存 |
| 表结构 | `cs_knowledge_*` | 复用旧 `rag_*` | 客服域需要 tenant_id、space、version、citation |
| 导入范围 | 先支持文本/Markdown | 一次性支持 PDF/Word/OCR | 先打通版本、chunk、embedding、citation 闭环，文件解析后续接入 |
| 生成策略 | 基于引用片段生成保守答案 | 直接调 LLM 自由生成 | 先满足“必须引用、低置信度不编造”的硬验收 |
| 检索范围 | 只查 tenant + space + active version + active chunk | 全库召回后 Java 过滤 | 避免 topK 被其它租户、其它空间或旧版本污染 |
| citation | 写入 `cs_message_citation` | 只在接口响应里返回 | 会话回放、质检、审计必须能查到回答依据 |

---

## 4. 改动文件清单

| 文件路径 | 改动类型 | 一句话作用 |
|---|---|---|
| `src/main/java/com/example/aiagent/AiAgentApplication.java` | 修改 | 增加 `customer.rag.mapper` 扫描 |
| `src/main/java/com/example/aiagent/customer/rag/entity/*.java` | 新增 | 映射客服知识库表和 citation 表 |
| `src/main/java/com/example/aiagent/customer/rag/mapper/*.java` | 新增 | 客服知识库 CRUD、版本号查询、pgvector upsert 和检索 |
| `src/main/java/com/example/aiagent/customer/rag/dto/*.java` | 新增 | RAG 接口请求响应、检索结果、citation DTO |
| `src/main/java/com/example/aiagent/customer/rag/CustomerKnowledgeRagService.java` | 新增 | 客服 RAG 产品化主服务 |
| `src/main/java/com/example/aiagent/customer/rag/CustomerKnowledgeRagController.java` | 新增 | `/api/v1/cs/rag` 接口 |
| `docs/study-notes/stage-13-customer-knowledge-rag-summary.md` | 新增 | 本阶段总结和面试题 |
| `docs/study-notes/stage-13-customer-knowledge-rag-code-reading-guide.md` | 新增 | 本阶段代码阅读、接口调试、断点指南 |
| `docs/customer-service-agent-productization-plan.md` | 修改 | 同步阶段 3 完成状态和下一步 |
| `docs/customer-service-agent-database-design.md` | 修改 | 同步 RAG Java 接入进度 |

---

## 5. 验收结果

### 5.1 编译验证

命令：

```powershell
mvn -q -DskipTests compile
```

结果：

```text
通过。
```

### 5.2 临时启动验证

命令：

```powershell
mvn spring-boot:run -D"spring-boot.run.arguments=--server.port=18081 --internal-api.base-url=http://127.0.0.1:18081 --mcp.client.servers[0].enabled=false"
```

结果：

```text
项目在 18081 启动成功。
测试结束后已停止 18081 进程 31400。
未停止用户本机占用 8081 的进程。
```

### 5.3 Embedding 服务检查

命令：

```powershell
Invoke-RestMethod -Method Post `
  -Uri 'http://127.0.0.1:8080/v1/embeddings' `
  -ContentType 'application/json' `
  -Body '{"model":"qwen3.5-9b-q8","input":"测试"}'
```

结果：

```text
Embedding 服务可用，返回 data[0].embedding。
```

### 5.4 创建知识空间

请求：

```powershell
$spaceBody = @{
  tenantId = 1
  spaceCode = 'RETAIL_POLICY_STAGE3'
  spaceName = '阶段3电商售后政策库'
  spaceType = 'POLICY'
} | ConvertTo-Json -Compress

Invoke-RestMethod -Method Post -Uri 'http://localhost:18081/api/v1/cs/rag/spaces' -ContentType 'application/json; charset=utf-8' -Body $spaceBody
```

结果摘要：

```text
id = 11
tenantId = 1
spaceCode = RETAIL_POLICY_STAGE3
spaceStatus = ACTIVE
```

### 5.5 导入文档并激活版本

结果摘要：

```text
knowledgeSpaceId = 11
documentId = 121
documentVersionId = 121
versionNo = 1
chunkCount = 1
embeddingCount = 1
versionStatus = ACTIVE
activated = true
```

### 5.6 HIT 问答和 citation

请求问题：

```text
七天无理由退货需要满足什么条件？
```

结果摘要：

```text
hitStatus = HIT
queryId = cs-rag-913a330f-26bd-4413-9e0e-9b2673be7eff
userMessageId = 7006
aiMessageId = 7007
citations[0].chunkId = 961
citations[0].documentTitle = 阶段3售后政策
citations[0].score = 0.8713720891271464
```

### 5.7 低置信度兜底

请求问题：

```text
火星基地入住资格是什么？
```

参数：

```text
minSimilarity = 0.95
```

结果摘要：

```text
hitStatus = LOW_CONFIDENCE
answer = 根据现有客服知识库资料，未找到足够可靠的来源回答该问题。请转人工确认，避免误导用户。
citations = []
```

### 5.8 数据库落库核验

命令：

```powershell
docker exec ai-pgvector psql -U aiagent -d ai_agent -c "select count(*) as citation_count from cs_message_citation where tenant_id=1 and message_id=7007; select query_id, hit_status, top_k, jsonb_array_length(result_chunk_ids) as result_count from cs_knowledge_retrieval_log where tenant_id=1 and query_id in ('cs-rag-913a330f-26bd-4413-9e0e-9b2673be7eff','cs-rag-ca735d0a-62e0-4865-bea8-393be22703a4') order by created_at;"
```

结果：

```text
citation_count = 1
HIT 检索日志 result_count = 1
LOW_CONFIDENCE 检索日志 result_count = 1
```

### 5.9 租户隔离反向测试

请求：

```json
{
  "tenantId": 2,
  "knowledgeSpaceId": 11,
  "question": "七天无理由退货条件是什么？",
  "topK": 3,
  "minSimilarity": 0.1
}
```

结果：

```text
HTTP 400
message = 知识空间不存在或不属于当前租户 knowledgeSpaceId=11
```

---

## 6. ★ 面试常问八股文题目

题目：

```text
生产级 RAG 系统为什么需要文档版本、stable_chunk_key 和 citation？只把文档切片向量化不够吗？
```

标准答案：

```text
1. 文档版本用于安全更新。新文档应先进入 STAGING，解析、切片、向量化、评测通过后再切 ACTIVE。
2. stable_chunk_key 用于跨版本定位同一个语义位置，配合 content_hash 判断哪些 chunk 新增、修改、删除。
3. citation 用于答案可追溯，能说明 AI 回答来自哪份文档、哪个版本、哪个 chunk、哪一页。
4. 没有版本会导致更新失败时污染线上问答。
5. 没有 stable_chunk_key 就只能全量重建，无法做增量 diff 和变更定位。
6. 没有 citation 就无法审计、质检，也无法判断是召回错还是生成错。
7. 低置信度时必须兜底，不能让模型基于自身知识编造。
```

本项目如何体现：

```text
1. cs_knowledge_document_version 保存 version_status、source_hash、chunk_count、embedding_count。
2. cs_knowledge_document.active_version_id 指向当前线上版本。
3. cs_knowledge_chunk.stable_chunk_key 和 content_hash 分别表示稳定位置和内容变化。
4. 检索 SQL 只召回 tenant + space + active document + active version + active chunk。
5. cs_knowledge_retrieval_log 保存 queryId、topK、resultChunkIds、hitStatus。
6. cs_message_citation 保存 AI 消息引用的 document/version/chunk/score/citationText。
7. LOW_CONFIDENCE 和 NO_HIT 直接返回兜底答案。
```

加分点 / 深挖追问：

```text
1. 文档更新应支持灰度激活和回滚，不应覆盖旧版本。
2. citation 不只返回给前端，还要落库，服务会话回放、质检、合规审计。
3. 线上应统计 no_hit、low_confidence、citation_missing、manual_override 等指标。
4. 对 PDF/OCR 文档，stable_chunk_key 应尽量基于章节号、表号、接口代码、页码，而不是内容 hash。
5. 生产场景 embedding 应异步化，避免长事务占用数据库连接。
```
