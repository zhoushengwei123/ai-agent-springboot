# 文档索引

本目录是 `ai-agent-springboot` 项目的文档总入口。项目按阶段推进,每个阶段交付**三件套**(阶段总结 + 代码阅读指南 + 八股文题目)。

## 目录结构

```
docs/
├── agent-production-master-plan-v2.md      学习主线总纲(阶段定义 + 验收标准)
├── customer-service-agent-*.md             客服产品化主线(进度 + 架构 + 数据库设计)
├── production-agent-architectures.md       生产级 Agent 架构对比
├── agent-core-*.md                         Agent 内核(roadmap + debug lab)
├── agentgraph-*.md                         AgentGraph 全链路评估
├── ecommerce-intent-recognition-*.md       电商意图识别
├── intent-classifier-training-*.md         意图分类模型训练
├── spring-ai-agent-enterprise-project.md   Spring AI 企业级项目设计
├── java-interview-qa.md / .html            Java 面试题库(+ 动画演示)
├── sql/                                    建表脚本 + 种子数据
├── ocr/                                    Python OCR 服务设计(走 API 对接)
├── intent/                                 意图分类标签规范 + 评估报告
├── knowledge-base/                         RAG 知识库样例
├── memory/                                 客服长期记忆专项笔记
└── study-notes/                            分阶段学习笔记(80+ 篇)
```

## 推荐阅读顺序

### 想快速了解项目

```text
1. ../README.md                           项目总览 + 技术栈 + 核心能力
2. agent-production-master-plan-v2.md     学习主线总纲(看阶段定义)
3. customer-service-agent-productization-plan.md   看已完成哪些阶段
```

### 想深入某个主题

```text
RAG 混合检索:    study-notes/stage-05-* + customer/rag/ 的代码
Agent 编排:      study-notes/stage-06-* + agentgraph-full-chain-evaluation-system-plan.md
MCP:            study-notes/stage-07-*
长期记忆:        memory/ 目录
意图识别:        intent/ 目录 + intent-classifier-training-and-integration-plan.md
评测闭环:        agentgraph-full-chain-evaluation-system-plan.md
```

### 准备面试

```text
1. java-interview-qa.md                   Java 四大件(HashMap/JVM/并发/Spring)
2. study-notes/ 下每个阶段的"八股文"题目    AI Agent + Spring AI 深度题
3. study-notes/interview-*.md             Agent/RAG 面试题库
```

## study-notes 目录说明

这是项目最大的文档目录(80+ 篇),按阶段组织:

- `stage-NN-*-summary.md` —— 每阶段做了什么 + 一道面试八股题
- `stage-NN-*-code-reading-guide.md` —— 代码精读(按执行顺序逐文件讲解)
- `interview-*.md` —— 面试题库
- 技术深读专题(`*-deep-read.md`、`*-walkthrough.md`)

每个阶段都遵循 [AGENTS.md](../AGENTS.md) 规定的"三件套"交付标准。

## 设计理念

1. **双轨并存** —— 手写版(`service/`、`agent/`)理解原理,Spring AI 版(`springai/`)对标工程实践
2. **可解释、可审计** —— Agent 全过程留痕
3. **Fail-Open 降级** —— 依赖故障时自动降级
4. **量化评估** —— 每个能力点都有评测闭环
