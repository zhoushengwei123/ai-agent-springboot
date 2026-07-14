# 第五阶段 步骤 1：PostgreSQL + pgvector 环境搭建（学习笔记）

完成时间：2026-06-15
状态：✅ 已完成并验证

---

## 一、这一步做了什么

把第四阶段的"MySQL 存 JSON 向量"升级成"PostgreSQL + pgvector 原生向量数据库"，并配置好 Spring Boot 多数据源（MySQL + PostgreSQL 共存）。

## 二、关键概念（面试要点）

### 1. pgvector 是什么

PostgreSQL 的扩展，让 PG 原生支持 `vector` 类型。安装后可以像操作 int/varchar 一样操作向量：

```sql
CREATE TABLE items (id bigserial, embedding vector(4096));
INSERT INTO items (embedding) VALUES ('[0.1, 0.2, ...]');
SELECT * FROM items ORDER BY embedding <=> '[0.3, ...]' LIMIT 10;
                                              ↑ 余弦距离运算符
```

### 2. 距离 vs 相似度（重要，容易混淆）

| 概念 | 运算符/公式 | 值域 | 越怎样越好 |
|------|-----------|------|----------|
| 余弦距离（pgvector 返回） | `<=>` | [0, 2] | **越小**越相似 |
| 余弦相似度（第四阶段用的） | `1 - 距离` | [-1, 1] | **越大**越相似 |

代码里必须转换：`相似度 = 1 - 余弦距离`。否则 ORDER BY 方向反了。

### 3. HNSW 索引（性能核心，面试必问）

```text
没有索引：全表扫描，逐行算距离，10 万 chunk 要几秒
有 HNSW：O(log n)，10 万 chunk 毫秒级

原理：把向量构建成多层"图"结构（类似跳表）
  查询时从顶层（稀疏）粗略定位 → 逐层下降到细节层精确
```

### 4. vector vs halfvec（踩过的坑）

```text
pgvector 的 HNSW 索引有维度限制：
  vector  类型：HNSW 最多 2000 维
  halfvec 类型：HNSW 最多 4000 维

qwen3.5-9b 输出 4096 维，超过限制。
解决方案：用 halfvec(4000)，Java 侧从 4096 维数组截取前 4000 维。

halfvec 的好处：
  1. 支持更高维度（4000 vs 2000）
  2. 每维 2 字节，vector 是 4 字节，省一半存储
  3. 精度损失极小（float16 vs float32 影响相似度 < 0.1%）
```

### 5. 多数据源（Spring Boot 企业级标配）

```text
原理：Spring Boot 默认只认一个 DataSource。
要用两个，必须手动声明三套 Bean（每个数据源各一套）：
  1. DataSource           连接池
  2. SqlSessionFactory    MyBatis 会话工厂
  3. TransactionManager   事务管理器

按包路径区分：
  com.example.aiagent.mapper        → MySQL（业务数据）
  com.example.aiagent.mapper.pg     → PostgreSQL（向量数据）

@MapperScan 的 sqlSessionFactoryRef 指定用哪个工厂，
不同包的 Mapper 自动连到不同数据库。

@Primary 标记主数据源（MySQL），其他地方默认用这个。
```

## 三、踩过的坑

| 坑 | 错误 | 解决 |
|----|------|------|
| HNSW 维度限制 | `column cannot have more than 2000 dimensions for hnsw index` | vector(4096) → halfvec(4000) |
| MyBatis-Plus 配置类型 | `Configuration 无法转换为 MybatisConfiguration` | 用 `MybatisConfiguration` 而不是原生 `Configuration` |
| Docker Desktop 没启动 | `failed to connect to docker API` | 启动 Docker Desktop 应用 |

## 四、本步骤产出

```text
基础设施：
├── Docker 容器 ai-pgvector（PostgreSQL 16 + pgvector 0.8.2）
├── 数据库 ai_agent（用户 aiagent / 密码 aiagent123）
├── 端口映射 5432:5432
└── 数据卷 ai-pgvector-data（持久化）

数据库表（PostgreSQL）：
├── knowledge_document（含 file_hash / status / metadata 等企业字段）
└── knowledge_chunk（含 halfvec(4000) embedding + HNSW 索引 + tsv 全文检索列）

代码：
├── pom.xml（加 postgresql 依赖）
├── application.yml（加 spring.datasource-pg 配置）
├── config/datasource/MysqlDataSourceConfig.java（MySQL 主数据源）
├── config/datasource/PgDataSourceConfig.java（PostgreSQL 数据源）
├── mapper/pg/PgKnowledgeDocumentMapper.java（PG 文档 Mapper）
├── mapper/pg/entity/PgKnowledgeDocumentEntity.java（PG 文档实体）
├── controller/DataSourceTestController.java（多数据源验证接口）
└── AiAgentApplication.java（移除 @MapperScan）
```

## 五、验证结果

调用 `GET /api/test/datasource` 返回：

```json
{
  "mysql":       {"status": "OK", "table": "chat_session",       "rowCount": 44},
  "postgresql":  {"status": "OK", "table": "knowledge_document", "rowCount": 1}
}
```

两个数据源都正常工作。

## 六、企业实战要点

```text
1. 生产环境不会用 Docker 跑数据库
   学习阶段用 Docker 方便。生产用云数据库（RDS / Cloud SQL），
   有自动备份、高可用、监控。

2. 多数据源的事务问题
   MySQL 的事务管理器管不了 PG 的连接。
   学习阶段：业务方法只操作一个数据库，不跨库。
   真要跨库：用 @Transactional("pgTransactionManager") 指定，
            或者上 Seata 分布式事务框架。

3. halfvec 的精度损失
   生产环境如果对精度要求极高，可以：
   - 换成输出维度更低的 Embedding 模型（如 bge-large-zh 是 1024 维）
   - 或者用 PCA 降维（4096 → 1024）

4. HNSW 参数调优
   m = 16：默认值，数据量 < 10 万够用
   数据量大可以调到 32，查询更准但更慢
   ef_search = 40（查询时精度，可 SET 调整）

5. 数据库迁移问题
   生产环境从 MySQL 迁到 PG 用 Flyway/Liquibase 管理 schema 变更，
   不用手动执行 SQL 文件。我们这里手动执行是因为学习阶段。
```

## 七、下一步

步骤 2：用 Apache Tika 实现文档上传与解析（PDF/Word/Markdown → 文本）。
