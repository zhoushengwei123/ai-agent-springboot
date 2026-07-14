# ai-agent-springboot

> AI Agent 后端,深度实践 Spring AI 2.0 + LangGraph4j,从手写实现到框架原生,双轨对照学习与落地。

[![Java](https://img.shields.io/badge/Java-17-orange)](https://openjdk.org/)
[![Spring Boot](https://img.shields.io/badge/Spring%20Boot-4.0.0-green)](https://spring.io/projects/spring-boot)
[![Spring AI](https://img.shields.io/badge/Spring%20AI-2.0.0-green)](https://spring.io/projects/spring-ai)
[![License](https://img.shields.io/badge/License-MIT-blue)]()

---

## 项目简介

这是一个** AI Agent 后端项目**,目标是深入掌握生产级 Agent 内核机制 + Spring AI 2.0 框架,并落地到一个完整的**智能客服系统**(售后工单等场景)陆续完善其他场景支持。

项目采用 **双轨并存**策略:
- **手写版**(`service/`、`agent/`、`tool/` 包)—— 从零实现 Agent 内核,理解底层原理
- **Spring AI 版**(`springai/` 子包)—— 用框架原生能力,对比工程化差异

两套代码并存,互为对照基准,这是本项目的核心特色。

## 技术栈

| 类别 | 技术 | 版本 |
|------|------|------|
| 语言 / 框架 | Java | 17 |
| | Spring Boot | 4.0.0 |
| | Spring AI | 2.0.0 GA |
| | Spring Framework | 7.x |
| Agent 编排 | LangGraph4j | 状态机式 AgentGraph |
| 工具协议 | MCP(Model Context Protocol) | Server & Client, Streamable HTTP |
| 持久化 | PostgreSQL + pgvector | 业务数据 + 向量存储 |
| | MyBatis-Plus | ORM |
| 检索 | Elasticsearch + IK 分词 | 全文检索 + 混合召回 |
| | HNSW 索引 | 向量近似最近邻 |
| 缓存 | Redis | 两级缓存(Caffeine + Redis) |
| 消息队列 | Kafka | 长期记忆 embedding 异步投递 |
| 重排 | TEI(Text Embeddings Inference) | bge-reranker Cross-Encoder |
| 部署 | Docker | 容器化 |

## 核心能力

```
✓ ReAct Agent          多轮工具调用,带循环截断与人工审批(PendingAction)
✓ RAG 混合检索          向量召回(pgvector) + 关键词召回(ES) → RRF 融合 → Rerank 精排
✓ AgentGraph 状态机     LangGraph4j 编排:意图 → 记忆 → Query改写 → 召回 → Plan → 执行 → 总结
✓ 记忆系统             短期对话(滑动窗口) + 长期业务(重要度+时间衰减+来源可信度加权)
✓ MCP Server/Client    工具调用 USB 标准接口,Streamable HTTP 传输
✓ Token Budget 治理    输入预算 + Agent Run 累计预算,防 token 爆炸
✓ Query 改写           SKIP/REWRITE/DECOMPRESS/DECOMPOSE 四种路由
✓ 评测闭环             Agent / RAG 量化评估,效果可回归验证
✓ 客服业务落地          工单、预约、风控、质检、Copilot、主动服务
```

## 项目结构

```
src/main/java/com/example/aiagent/
├── controller/             API 入口(41 个 Controller)
├── service/                手写版核心服务
├── agent/                  手写版 Agent 内核(ReAct、工具调用)
├── springai/               Spring AI 2.0 版实现(双轨对照)
│   ├── advisor/            Advisor 链
│   ├── agent/              框架原生 Agent
│   ├── rag/                Spring AI RAG
│   ├── memory/             ChatMemory
│   ├── multiagent/         多智能体
│   ├── tool/               ToolCalling
│   └── workflow/           工作流编排
├── customer/               智能客服业务模块
│   ├── agent/              客服 Agent(AgentGraph、Orchestration、Specialist)
│   ├── rag/                客服 RAG(含 query-rewrite)
│   ├── memory/             长期记忆(Kafka 投递链路)
│   ├── intent/             意图识别(规则 + LLM + 训练模型)
│   ├── ticket/             工单
│   ├── appointment/        预约
│   ├── risk/               风控
│   ├── quality/            质检
│   ├── copilot/            坐席助手
│   └── proactive/          主动服务
├── mcp/                    MCP Server/Client
├── token/                  Token Budget 治理
├── pgmapper/               pgvector 向量 Mapper
└── config/                 配置类
```

## 快速开始

### 环境要求

- JDK 17+
- PostgreSQL 16 +(需安装 pgvector 扩展)
- Redis 7+
- Elasticsearch 8 +(需 IK 分词插件)
- (可选)Kafka、TEI Rerank 服务
- 一个 OpenAI 兼容的 LLM / Embedding 端点(如智谱 GLM、本地 llama.cpp)

### 启动步骤

```bash
# 1. 克隆项目
git clone https://github.com/zhoushengwei123/ai-agent-springboot.git
cd ai-agent-springboot

# 2. 初始化数据库(执行 docs/sql/ 下的建表脚本)
psql -U aiagent -d ai_agent -f docs/sql/customer-service-schema.sql

# 3. 配置环境变量(LLM 端点和密钥)
export LLM_CHAT_API_KEY=your_key
export LLM_CHAT_BASE_URL=https://open.bigmodel.cn/api/paas/v4
export LLM_CHAT_MODEL=glm-4.5

# 4. 启动(可选依赖未启动时会自动降级,fail-open)
./mvnw spring-boot:run
```

### 核心接口

### 核心接口

项目接口按"演进顺序"分四层,从基础对话到生产级 AgentGraph:

**第一层:基础对话(学习起点)**

| 接口 | 说明 |
|------|------|
| `POST /api/chat` | 基础对话(手写 RestClient 调 LLM) |
| `POST /api/chat/stream` | SSE 流式对话(边生成边返回) |
| `POST /api/prompt/json/intent` | 结构化输出练习(JSON 意图分析) |
| `POST /api/prompt/context/qa` | 资料问答练习(RAG 前置能力) |

**第二层:ReAct Agent(工具编排)**

| 接口 | 说明 |
|------|------|
| `POST /api/agent/chat` | ReAct Agent(多轮工具调用,带循环截断) |
| `GET /api/agent/runs/{id}` | 查询 Agent 运行状态(可回放) |
| `POST /api/agent/runs/{id}/resume` | 恢复中断的 Agent(人工审批后继续) |

**第三层:客服 Agent 五代演进(核心,推荐从 `/chat-graph` 读起)**

| 接口 | 说明 |
|------|------|
| `POST /api/v1/cs/agent/chat` | v1 确定性编排(意图→RAG→业务查询→工单) |
| `POST /api/v1/cs/agent/chat-tool-calling` | v2 模型自主选工具(Spring AI ToolCallingAdvisor) |
| `POST /api/v1/cs/agent/chat-with-actions` | v3 + 动作型工具人工审批(pending_action) |
| **`POST /api/v1/cs/agent/chat-graph`** | **v4 LangGraph4j 状态机(可中断/可恢复/可审计)★核心** |
| `POST /api/v1/cs/agent/chat-graph/resume` | 图恢复(审批通过后从中断点继续) |

> `/chat-graph` 是项目集大成者:7 节点 StateGraph(意图→记忆→Query改写→召回→Plan→执行→总结),支持结构化多意图任务总账、完整性门禁、领域 Agent 白名单。返回 `status` 区分 `DONE` / `BLOCKED_ON_CONFIRM` / `FAILED`。

**第四层:业务域 + 评测 + MCP**

| 接口 | 说明 |
|------|------|
| `POST /api/v1/cs/rag/chat` | 客服知识库 RAG(向量+关键词+RRF+Rerank 混合检索) |
| `GET /api/v1/cs/memory/customers/{id}` | 客户长期记忆召回(语义+重要度+时间衰减加权) |
| `POST /api/v1/cs/tickets/route` | 工单自动分流(规则+LLM) |
| `POST /api/v1/cs/risk/assess` | 投诉风险升级判断 |
| `POST /api/v1/cs/copilot/replies` | 坐席助手(AI 辅助回复) |
| `POST /api/evaluation/run` | Agent / RAG 评测运行 |
| `POST /api/v1/cs/agent-graph-eval/runs` | AgentGraph 全链路评测 |
| `POST /mcp` | MCP Server 端点(工具标准化暴露) |

## 学习路线与文档

本项目按阶段推进,每个阶段交付**三件套**(阶段总结 + 代码阅读指南 + 八股文题目),完整文档在 [`docs/`](docs/) 下:

- **学习主线总纲**:[`docs/agent-production-master-plan-v2.md`](docs/agent-production-master-plan-v2.md)
- **客服产品化进度**:[`docs/customer-service-agent-productization-plan.md`](docs/customer-service-agent-productization-plan.md)
- **阶段笔记(80+)**:[`docs/study-notes/`](docs/study-notes/) —— 每阶段的总结、代码精读、面试题
- **数据库设计**:[`docs/customer-service-agent-database-design.md`](docs/customer-service-agent-database-design.md)

详见 [docs 目录索引](docs/README.md)。

## 设计理念

1. **双轨并存** —— 手写版理解原理,Spring AI 版对标工程实践,永不删除手写版
2. **可解释、可审计** —— Agent 的"识别–召回–计划–执行–回答"全过程留痕
3. **Fail-Open 降级** —— LLM / 检索 / Rerank 任一依赖故障,链路自动降级而非崩溃
4. **量化评估** —— 每个能力点都有评测闭环,不靠感觉判断效果

## License

MIT
