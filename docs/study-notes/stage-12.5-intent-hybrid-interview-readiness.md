# Stage 12.5 Hybrid 意图识别 —— 面试就绪度评估

> 文档定位：本文不是阶段总结，也不是代码阅读指南，而是**站在面试官视角**盘点当前 Hybrid 意图识别模块：
> 1. 已经实现了哪些能力，能正面应对哪些面试提问；
> 2. 当前还有哪些薄弱点，哪些会在面试现场被戳穿，需要补强。
>
> 配套文档：
> - `docs/study-notes/stage-12.5-intent-hybrid-summary.md`（做了什么 + 为什么）
> - `docs/study-notes/stage-12.5-intent-hybrid-code-reading-guide.md`（代码怎么读）
> - 本文（能讲什么 + 还差什么）

---

## 0. 一句话总体判断

| 维度 | 评分 | 说明 |
|---|---|---|
| 架构与工程化 | 8/10 | 三层拆分、降级、注释、文档都很扎实，能在面试里讲清"为什么这么做" |
| 业务洞察 | 7.5/10 | "主诉求 vs 风险解耦" 是真正的产品 sense，加分项 |
| Spring AI 掌握度 | 7/10 | Structured Output / ChatClient / Advisor 思路正确，API 用得规范 |
| 真实分类效果 | 5/10 | 规则脆、置信度是魔法数字、缺评测集，"准不准"答不出来 |
| 生产可靠性 | 6/10 | 失败兜底好，但无缓存、无监控、无成本控制 |

**结论**：架构和工程化达到面试加分水准；"识别效果"本身还停在 demo 阶段。下面分两块展开。

---

## 第一部分：已实现能力盘点

### 1.1 架构设计能力（最强项）

| 能力 | 代码体现 | 一句话讲法 |
|---|---|---|
| 三层职责拆分 | `RuleBasedIntentRouter` / `LlmIntentRouter` / `HybridIntentRouter` 三个独立 `@Component` | 规则层负责硬信号兜底，语义层负责泛化补充，编排层决定何时信谁——三种机制本质不同，混在一个类里会让降级和调试都讲不清 |
| `@Primary` + 接口注入无侵入升级 | `HybridIntentRouter.java:38-41` 标 `@Primary`，`IntentAnalysisService` 只注入 `IntentRouter` 接口 | 老的 `analyze()` 契约保留，下游 `CustomerAgentChatService` / AgentGraph 都不用改注入点 |
| 双轨并存策略 | `RuleBasedIntentRouter.analyze()` 保留，新增 `analyzeWithDiagnostics()` | 阶段 12 的代码"只增不删"，作为对照基准 |
| 诊断快照设计 | `RuleIntentAnalysisSnapshot.java` | 单纯的 `IntentAnalysisResponse` 只告诉你"第一名是谁"，但 Hybrid 决策还需要"候选数 / 第一第二名差距"——为编排层专门设计数据结构 |
| 失败兜底链路 | `HybridIntentRouter.java:99-105` catch → rule fallback | "意图识别可以不够聪明，但不能让模型抖动把主链路拖 500" 是生产思维 |

**对应面试题**（这些基本能正面答）：
- 你怎么设计一个 LLM 应用的降级方案？
- 为什么要做接口隔离？`@Primary` 在你项目里解决了什么问题？
- 如果让你做"规则 + LLM"双路系统，你怎么拆分模块？

### 1.2 业务洞察能力（差异化加分项）

| 洞察 | 代码体现 | 为什么值得讲 |
|---|---|---|
| **主诉求 vs 风险解耦** | `LlmIntentRouter.java:121-152` system prompt 第 2、3 条；`HybridIntentRouter.mergeRuleAndLlm:184-196` | "退款 + 投诉威胁" 应该输出 `REFUND + HIGH risk`，而不是被一刀切到 `COMPLAINT`——这是真实客服业务洞察，5 年 Java + 1 年 Python 的同行很少想到 |
| 风险保守合并 | `HybridIntentRouter.moreSevereRisk / moreConservativeRoute` | "主意图可以让 LLM 改写，但 HIGH/CRITICAL 不能被模型降下去" 是有产品 sense 的设计 |
| `analysisSource` 四态分类 | `HYBRID_RULE_ACCEPTED` / `HYBRID_LLM_CONFIRMED` / `HYBRID_LLM_OVERRIDE` / `HYBRID_RULE_FALLBACK` | 让线上排查时一眼看出"这轮到底信了谁"，对运营和审计友好 |
| `forceLlmIntents` + `genericAmbiguousKeywords` | `CustomerIntentProperties` | "材料 / 流程 / 通知" 这类泛化词容易把理赔、政务、售后混到一起——业务 know-how 写进了参数 |

**对应面试题**：
- 客服系统的意图识别和搜索意图识别有什么不一样？
- 用户消息同时含多个意图（"退款 + 投诉"）你怎么处理？
- 你怎么平衡"AI 自主判断"和"业务安全边界"？

### 1.3 Spring AI 工程化能力

| 能力 | 代码体现 | 一句话讲法 |
|---|---|---|
| `ChatClient.builder().defaultSystem(...)` 固定 prompt | `LlmIntentRouter.java:64-66` | 意图识别是稳定的分类器能力，把分类规则收口成默认 system，避免业务层四处复制 prompt |
| `OpenAiChatOptions.builder().temperature(0.1)` | `LlmIntentRouter.java:92-93` | 分类任务要稳不要发散，温度压低 |
| `.entity(Class, spec -> ...)` 结构化输出 | `LlmIntentRouter.java:90-100` | Spring AI 根据 record 自动生成 schema，模型按 schema 输出，反序列化成 Java 对象——告别手写 JSON 解析 |
| `validateSchema()` 自动重试 | `LlmIntentRouter.java:96` | 模型返回结构不合法时，Spring AI 把错误追加进 prompt 自动重试 |
| `useProviderStructuredOutput()` 可选开关 | `LlmIntentRouter.java:97-99` + `application.yml` | 本地 OpenAI-compatible 服务未必完整支持 provider schema，所以默认关，先走响应侧校验 |
| enum schema 收敛标签集 | `LlmIntentRouter.java:298-354` | enum 自动变成 schema 枚举值，模型只能在 LOGISTICS / REFUND / ... 里选，避免返回 "refund_request" 这种野值 |
| 后端二次规范化 | `LlmIntentRouter.toResponse:179-218` | "模型返回结构合法 ≠ 业务可信"——比如 HIGH risk + SELF_SERVICE 路由自相矛盾，后端必须统一收敛 |

**对应面试题**：
- Spring AI 的 Structured Output 是怎么工作的？跟手写 prompt + JSON 解析比有什么优势？
- `validateSchema()` 失败会怎么样？
- 如果本地 LLM 服务不支持 provider-native schema，你怎么降级？
- 你怎么约束 LLM 不输出乱七八糟的标签？

### 1.4 工程化与可维护性

| 能力 | 代码体现 |
|---|---|
| 配置全外化 | `CustomerIntentProperties` + `application.yml` 的 `customer.intent.*` 块 |
| 阈值/开关/泛化词都在 yml | A/B 调优不用改代码 |
| `@Validated` + `@DecimalMin/Max` 参数校验 | `CustomerIntentProperties.java:43-44, 54, 63, 71-72` |
| 5 个核心单测覆盖编排决策 | `HybridIntentRouterTest.java`（RULE_ACCEPTED / UNKNOWN 走 LLM / OVERRIDE 风险保留 / 失败回退 / LLM-UNKNOWN 回退） |
| 完整文档三件套 | summary + reading-guide + 注释代码，符合 `AGENTS.md` 硬性要求 |
| `analysisVersion = stage-12.5-hybrid-v1` | `IntentAnalysisService` metadata，线上误判排查能定位到版本 |

**对应面试题**：
- 你怎么保证 LLM 应用的可维护性？
- 意图识别模块上线后误判，你怎么排查？

---

## 第二部分：面试应对矩阵

> 评分标准：
> - ✅ **能正面答**：项目里有真实代码体现，能讲清"做了什么 + 为什么 + 怎么验证"
> - ⚠️ **能答但会被深挖**：能讲思路，但深问细节会露怯，需要补强或准备话术
> - ❌ **答不出**：项目里没有，必须靠通用知识硬撑，容易被识破

### 2.1 架构 / 系统设计类

| 面试题 | 状态 | 你能讲到什么程度 |
|---|---|---|
| 设计一个生产级 LLM 意图识别系统 | ✅ | 三层拆分 + Hybrid 编排 + 风险保守合并，能画白板 |
| 规则系统和 LLM 系统各自的优缺点 | ✅ | 规则：快、稳、可解释、可回放；LLM：泛化、理解变体、补盲区 |
| 什么时候该用规则，什么时候该用 LLM？ | ✅ | 高风险强确定性走规则，自然语言变体走 LLM，本项目用 `ruleDirectAcceptConfidence` + `forceLlmIntents` 控制 |
| LLM 系统怎么做降级和兜底？ | ✅ | try/catch + 规则回退，分析源标 `HYBRID_RULE_FALLBACK` |
| 怎么做 LLM 应用的版本演进？ | ⚠️ | 有 `analysisVersion` 标记，但没有 A/B 实测数据，深问"v1 vs v2 准确率对比"会卡 |
| 多租户 SaaS 怎么做意图识别差异化？ | ❌ | `tenantId` 是占位，规则全租户共享，prompt 没注入租户上下文 |
| 怎么做意图识别的成本控制？ | ❌ | 没缓存、没 batch、没 embedding 预筛，深问会露 |

### 2.2 Spring AI / LLM 工程类

| 面试题 | 状态 | 你能讲到什么程度 |
|---|---|---|
| Spring AI 2.0 的 ChatClient 怎么用？ | ✅ | `.prompt().user().options().call().entity()` 全链路有真实代码 |
| Structured Output 原理是什么？ | ✅ | record → JSON Schema → 模型按 schema 输出 → 反序列化 |
| `validateSchema()` 和 `useProviderStructuredOutput()` 区别？ | ✅ | 一个响应侧校验重试，一个请求侧强制 schema；本地兼容服务默认关后者 |
| enum 在 schema 里起什么作用？ | ✅ | 自动收敛标签集，避免野值 |
| LLM 输出后还要做后端规范化吗？为什么？ | ✅ | 必须做，"结构合法 ≠ 业务可信"，举 HIGH risk + SELF_SERVICE 的例子 |
| Spring AI 1.x → 2.0 有哪些 breaking change？ | ⚠️ | 知道 ChatMemory 和 ToolCalling 有变，但本项目没用到 ChatMemory Advisor，没踩过坑 |
| LLM 应用的可观测性怎么做？token / latency / 错误率怎么埋？ | ❌ | 项目里只有 `log.warn`，没有 micrometer / 自定义 metrics |

### 2.3 Java / Spring 类

| 面试题 | 状态 | 你能讲到什么程度 |
|---|---|---|
| `@Primary` 解决什么问题？ | ✅ | 同接口多实现时指定默认注入 |
| `@ConfigurationProperties` 怎么用？ | ✅ + `@Validated` + JSR-303 校验注解，规范 |
| record 在你项目里怎么用？ | ✅ | DTO / 诊断快照 / LLM 结构化输出都用了 record |
| Spring Bean 依赖注入循环依赖怎么避免？ | ✅ | 三层 Router 通过构造器注入，依赖方向单向 |
| switch 表达式（Java 17） | ✅ | `riskRank / sentimentRank / routeRank` 用了 switch 表达式 + yield |
| 文本块（text block） | ✅ | system prompt 用 `"""..."""` |

### 2.4 业务 / 产品类

| 面试题 | 状态 | 你能讲到什么程度 |
|---|---|---|
| 客服场景的意图识别有什么特殊点？ | ✅ | 多意图纠缠 + 风险信号 + 情绪，必须分层处理 |
| 用户说"我要投诉"和"再不处理我投诉"区别？ | ✅ | 一个主诉是投诉，一个主诉是业务异常 + 风险信号——这是项目最大亮点 |
| 投诉 / 监管 / 曝光场景怎么处理？ | ✅ | 风险词命中 → HIGH risk → ESCALATION_QUEUE + shouldEscalate=true |
| 你怎么平衡 AI 自主性和业务安全？ | ✅ | 主意图听 LLM，风险/路由/升级听更保守一侧——硬规则不让模型降级 |
| 客服系统有哪些核心指标？ | ⚠️ | 项目里有质检/绩效模块（stage-24），但意图识别本身的指标没埋 |

### 2.5 项目深挖类（最可能被追问，要重点准备）

| 追问 | 状态 | 危险等级 |
|---|---|---|
| 你这个 0.88 的阈值怎么来的？怎么验证？ | ⚠️ | 中——是经验值，会被追问"怎么调出来的" |
| 意图识别准确率多少？ | ❌ | **高——这是必问题，没评测集就是硬伤** |
| 规则层用什么做匹配？分词了吗？ | ⚠️ | 中——`String.contains`，没分词，中文场景下"退"会误命中"消退" |
| 用户输入"我不是来退款的"会怎样？ | ❌ | 高——会被命中 REFUND，规则层没否定处理 |
| LLM 调用失败率多少？平均延迟多少？ | ❌ | 中——没埋 metrics |
| 如果一句话有多个意图怎么办？ | ⚠️ | 中——快照里有 `candidateIntentCodes`，但最终输出只有单 `intentCode` |
| 你怎么知道模型是不是真的比规则准？ | ❌ | **高——没 A/B 数据** |

---

## 第三部分：薄弱点（按严重程度分级）

### 3.1 P0 严重硬伤（面试现场会被戳穿，必须修）

#### 硬伤 1：没有评测集，"准确率多少"答不出来

**现状**：

```text
5 个单测（HybridIntentRouterTest）验证的是"编排决策"，
用 mock 模拟 LLM 输出——没有任何测试验证真实分类准确率。

docs/sql/customer-service-seed.sql 有 3500 会话 / 9000 工单事件，
但没有给它们打 intent 标签做 ground truth。
```

**为什么是硬伤**：

```text
面试官问"准确率多少 / 怎么验证 / v1 vs v2 哪个好"，
你能给出 3 个 demo case，但给不出 87% 这种数字。
任何严肃的意图识别模块都应该有：
1. 一份 ≥200 条的人工标注集（text → 正确 intent）
2. 离线评测脚本：跑规则层 / Hybrid / 纯 LLM，输出 precision / recall / confusion matrix
3. 误判 case 库
```

**补强方向**：

```text
1. 从 seed 数据抽 200-500 条 cs_message，人工标 intent
2. 写 IntentEvaluationRunner / CLI，输出准确率和混淆矩阵
3. 把当前 3 个 demo case 扩成 30-50 条回归集
4. 面试时能说"我的 Hybrid 版本相对纯规则版本，准确率从 X% 提升到 Y%"
```

#### 硬伤 2：`mergeConfidence` 不自洽（逻辑 bug）

**现状**：`HybridIntentRouter.java:215`

```java
Math.max(ruleResult.confidence(), llmResult.confidence()),
```

**问题**：

```text
规则说 COMPLAINT@0.95
LLM 说 LOGISTICS@0.86
最终选 LOGISTICS，但 confidence 写成 0.95

这个 0.95 是规则对 COMPLAINT 的置信度，不是对 LOGISTICS 的。
下游如果用 confidence > 0.9 才自动处理，会被骗。
```

**为什么是硬伤**：

```text
这不是调参问题，是逻辑漏洞。
"主意图听 LLM 的、置信度听规则的"——统计上不自洽。
面试官懂 ML 基础的话一眼能看出来。
```

**补强方向**：

```text
选了 LLM 主意图，就用 LLM 的 confidence；
或者用融合公式（加权 / Bayes），但权重需要评测集校准。
```

#### 硬伤 3：规则层是裸 `String.contains`，中文场景脆弱

**现状**：`RuleBasedIntentRouter.java:151-168`

```java
List<String> matchedKeywords = rule.keywords()
        .stream()
        .filter(keyword -> normalizedText.contains(keyword.toLowerCase(Locale.ROOT)))
        .toList();
```

**问题**：

```text
1. toLowerCase 对中文是 no-op，"标准化"对中文消息没生效
2. 没有分词：
   "退" 会命中 "消退" "退化" "退货"
   现在没炸只是因为关键词恰好都是两字以上
3. 没有否定/条件处理：
   "我不是来退款的，是想问物流" → 命中"退款"被分到 REFUND
4. 没有标点 / 全角 / 繁简归一化
```

**为什么是硬伤**：

```text
面试官随手举一个反例（"我不需要退款"）就能让你演示误判。
"规则层"听起来稳，但实际只是关键词子串匹配，达不到"生产规则引擎"水准。
```

**补强方向（任选其一）**：

```text
方案 A：引入 HanLP / jieba 分词，匹配基于 token 而不是子串
方案 B：加否定词检测（"不 / 没 / 别" + 业务词）
方案 C：干脆承认规则层只做"硬信号兜底"，把语义全交 LLM
        ——这个口径反而诚实，面试官不会因此扣分
```

### 3.2 P1 中度缺口（面试可能追问，影响深度）

#### 缺口 1：置信度是"伪装的魔法数字"

```text
baseConfidence 是手填的：
  REFUND 0.88 / COUPON 0.78 / COMPLAINT 0.92

直通阈值 ruleDirectAcceptConfidence = 0.88

本质上是"用置信度数字反向控制路由"：
  想让 COMPLAINT 直通，就写 0.92
  想让 COUPON 进 LLM，就写 0.78

面试官问"这个 0.88 怎么来的"，答"经验值"会扣分。
```

**应对口径**（修复前可用）：

```text
承认是 heuristic，并说：
"如果做 v2，会用人工标注数据算每个规则的概率校准
（Platt scaling / isotonic regression），
或者干脆用 embedding 相似度替代关键词计数。"
这个回答能直接拉满。
```

#### 缺口 2：单意图输出，丢掉了 `candidateIntentCodes`

```text
RuleIntentAnalysisSnapshot.candidateIntentCodes 在快照里有，
但最终 IntentAnalysisResponse 只输出一个 intentCode。

真实客服消息经常是多意图：
  "我要退款，顺便查下物流"

下游 agent/chat 也只能看到一个意图。
项目里已经算了多候选，最后却扔掉，很可惜。
```

**补强方向**：

```text
在 IntentAnalysisResponse 加 secondaryIntentCodes 字段，
让下游 agent / tool calling 能感知到副诉求。
```

#### 缺口 3：情绪 vs 风险被绑死，与设计文档自相矛盾

**现状**：`HybridIntentRouter.java:268-273` 和 `LlmIntentRouter.java:226-234`

```java
if (RISK_HIGH.equals(mergedRisk) || RISK_CRITICAL.equals(mergedRisk)) {
    return SENTIMENT_ANGRY;
}
```

**问题**：

```text
设计文档强调"主诉求 vs 风险要解耦"，
但情绪 vs 风险却被绑死了。

反例：
  用户说 "您好，我的理赔材料还缺哪些？
          另外如果不能按时赔付我会向监管反映"

这条消息礼貌、情绪平稳，但命中"监管" → HIGH risk → 被强行标 ANGRY。

情绪和风险是两个独立维度（投诉可以是冷静的、咨询也可以是愤怒的）。
```

**补强方向**：

```text
拆成两个独立字段，由模型分别判；
或者至少给"礼貌 + 高风险"留个出口（POLITE_ANGRY / FIRM）。
```

#### 缺口 4：Prompt 缺 few-shot 示例

```text
当前 system prompt 是纯零样本（zero-shot）：
  列了分类原则和可选标签，没给任何例子。

LLM 分类任务加 5-10 条高质量 few-shot，
准确率通常会明显提升（尤其对小模型 / 本地模型）。
```

**补强方向**：

```text
从评测集里挑 5-10 条最容易误判的 case，
按 "用户消息 → 正确分类" 的格式塞进 system prompt。
注意脱敏和多样性。
```

#### 缺口 5：`HYBRID_LLM_CONFIRMED` 分支没有单测

```text
5 个测试覆盖：
  RULE_ACCEPTED / OVERRIDE / OVERRIDE+风险保留 / 失败回退 / LLM-UNKNOWN 回退

但"规则和 LLM 都认为是 REFUND"（CONFIRMED）这个分支没单测。

而 summary 里写的"材料"场景正好走 CONFIRMED——
demo 跑通了，单测却漏了。
```

**补强方向**：

```text
补一条测试，10 分钟的事。
```

### 3.3 P2-P3 长期演进项（面试聊到再说）

| 项 | 现状 | 补强方向 |
|---|---|---|
| LLM 结果缓存 | 无 | 同文本（归一化后）走 Caffeine 缓存 5-15 分钟，省 token |
| LLM 调用监控 | 只有 `log.warn` | 接 Micrometer，埋 latency / token / error rate / fallback rate |
| 多租户意图 | `tenantId` 占位 | 按租户从 DB 加载差异化规则集，prompt 注入租户上下文 |
| `validateSchema` 重试次数 / 超时 | 默认值 | 外化到 properties |
| Embedding 预筛 | 无 | 用 embedding 相似度先筛 top-K 意图，再交 LLM 精判 |
| 主动学习闭环 | 无 | 把线上低置信度 case 收集起来，人工标注后回流评测集 |
| 多语言 | 无 | 当前只支持中文关键词 |

---

## 第四部分：补强路线图（建议优先级）

> 按你"一次只推一个阶段"的原则，建议作为一个独立小阶段推进，**不要回头动 stage-12.5 的代码**，而是新增评测和修复模块。

### 阶段 12.6 建议范围（1-2 周）

```text
P0-1: 评测集脚手架（2-3 天）
  - 从 cs_message 抽 200-500 条
  - 人工标注 intent（可以借助 LLM 辅助初标，再人工校正）
  - 写 IntentEvaluationRunner
  - 跑出 baseline 准确率 + 混淆矩阵
  - 面试能说"准确率 X%"

P0-2: 修 mergeConfidence 不自洽（半天）
  - 选 LLM 主意图时用 LLM confidence
  - 补单测验证

P0-3: 补 CONFIRMED 单测（10 分钟）

P1-1: Prompt 加 few-shot（半天）
  - 投入产出比最高的提升手段
  - 从评测集挑易误判 case

P1-2: 单意图 → 多意图输出（1 天）
  - IntentAnalysisResponse 加 secondaryIntentCodes
  - 下游 agent 感知副诉求

P1-3: 修情绪 vs 风险耦合（半天）
  - 拆成两个独立维度
```

### 阶段 12.7（可选，长期）

```text
- HanLP / jieba 分词接入
- LLM 结果缓存
- Micrometer 监控埋点
- 多租户规则从 DB 加载
```

### 修复后再评估面试应对矩阵

```text
完成 P0 后：
  "准确率多少" → ✅ 能正面答
  "0.88 怎么来的" → ✅ "用评测集校准过"
  "怎么知道模型比规则准" → ✅ "A/B 跑过，提升 X%"

完成 P1 后：
  "多个意图怎么办" → ✅ 多意图输出
  "情绪 vs 风险" → ✅ 解耦
  "本地模型效果" → ✅ few-shot 提升明显
```

---

## 第五部分：面试现场应对话术（修复前可用）

> 在补强完成前，遇到硬伤题怎么诚实但不丢分地回答。

### Q1：你的意图识别准确率多少？

**❌ 错误回答**：大概 90% 吧（编数字）

**✅ 推荐回答**：

```text
目前我没有跑过完整的离线评测集，准确率数字我说不出口，
这是我已经识别出来要补的 P0 项，下一步会做。

我能讲清楚的是机制层面：
规则层覆盖了 10 个高频意图的关键词匹配，
LLM 层补盲区，最后做保守合并。

我从 demo case 验证了三个核心场景：
规则直通 / LLM 确认 / LLM 改写 + 风险保留。

如果你感兴趣，我可以讲一下我准备怎么做评测集——
这也是我下个阶段的重点。
```

**为什么这样说**：诚实承认 + 展示方法论 + 主动引导话题，比硬编数字强。

### Q2：你这个 0.88 阈值怎么来的？

**✅ 推荐回答**：

```text
坦白说，当前版本是经验值，不是数据驱动校准的。
我在代码注释里也写明了这一点。

设计上是把它外化到 application.yml，
目的就是后续用评测集做参数搜索时不用改代码。

如果做 v2，我会用 Platt scaling 或 isotonic regression
对每个规则的 baseConfidence 做概率校准，
让置信度真正反映 P(intent | keywords)。
```

### Q3：用户输入"我不是来退款"会怎样？

**✅ 推荐回答**（直接承认局限）：

```text
这个 case 当前规则层会误判到 REFUND，
因为我是用 String.contains 做的关键词匹配，
没做否定词检测，也没分词。

我在评估文档里把它列为 P1 缺口，
有两个修复方向：
1. 引入中文分词，让"退款"作为 token 匹配
2. 加否定窗口（前后 N 个字内出现"不 / 没 / 别"则降权）

之所以当前没做，是因为我把规则层定位为"硬信号兜底"，
真正的语义理解交给 LLM 层。
所以即便规则误判到 REFUND，
Hybrid 层会因为只命中一个关键词触发 LLM 二次判断。
```

---

## 第六部分：自测题（验证你能不能讲清楚）

> 能用自己的话答出来才算掌握。建议在面试前过一遍。

### 架构类

1. 为什么 HybridIntentRouter 要标 `@Primary`，而不是让 Service 直接注入具体实现？
2. `RuleIntentAnalysisSnapshot` 解决了什么问题？没有它行不行？
3. 如果让你把 LlmIntentRouter 换成 embedding 分类器，要改哪些地方？接口需要动吗？

### Spring AI 类

4. `.entity(Class, spec -> spec.validateSchema())` 这一行背后 Spring AI 做了什么？
5. `validateSchema()` 和 `useProviderStructuredOutput()` 区别是什么？为什么本项目默认关后者？
6. enum 在 JSON Schema 里长什么样？为什么比 String 安全？

### 业务类

7. "物流三天没更新，再不处理我就投诉到12315" 这条消息，规则层、LLM 层、合并层分别输出什么？为什么最终是 `LOGISTICS + HIGH + ESCALATION_QUEUE`？
8. 为什么 `mergeRuleAndLlm` 里主意图听 LLM 的，但风险听更保守一侧？
9. `HYBRID_LLM_CONFIRMED` 和 `HYBRID_LLM_OVERRIDE` 区别？这个区分对线上排查有什么用？

### 工程类

10. LLM 调用失败时，主链路会 500 吗？为什么？
11. 如果要给一个租户做差异化规则，要改哪些地方？
12. `analysisVersion = stage-12.5-hybrid-v1` 这个字段为什么重要？

### 反思类（验证你看完了本文）

13. 当前模块最大的硬伤是什么？为什么是硬伤？
14. `Math.max(ruleResult.confidence(), llmResult.confidence())` 为什么不对？
15. 情绪 vs 风险的耦合设计为什么和你的"主诉求 vs 风险解耦"原则自相矛盾？

---

## 附录：与已有文档的引用关系

```text
本文（面试就绪度）
  ├─ 引用 stage-12.5-intent-hybrid-summary.md
  │   （做了什么 + 为什么 + 设计取舍 + 验收 + 八股文）
  ├─ 引用 stage-12.5-intent-hybrid-code-reading-guide.md
  │   （执行顺序 + 断点 + 自测题）
  └─ 引用代码
      ├─ HybridIntentRouter.java（编排层）
      ├─ LlmIntentRouter.java（语义层）
      ├─ RuleBasedIntentRouter.java（规则层）
      ├─ RuleIntentAnalysisSnapshot.java（诊断快照）
      ├─ CustomerIntentProperties.java（参数面板）
      └─ HybridIntentRouterTest.java（编排决策测试）
```

阅读顺序建议：

```text
第一次读：summary → reading-guide → 代码 → 本文（评估）
面试前：本文（复习能讲什么）→ 自测题（验证掌握度）→ 话术（应对硬伤）
补强时：本文（按 P0/P1 路线图推进）→ 完成后回来更新本矩阵
```
