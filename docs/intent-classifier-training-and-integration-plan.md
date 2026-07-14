# 意图识别分类模型训练与接入实施计划

> 文档状态：已完成公开 Bitext 数据 baseline 训练；Java SHADOW 接入待继续  
> 适用项目：`ai-agent-springboot`  
> 专项编号：Intent Classifier Track  
> 目标模块：`customer/intent`  
> 目标链路：`chatWithGraph` 的 `intent_risk` 节点  
> 核心目标：先用公开数据训练一个可迭代的电商客服意图识别 baseline，再接入当前意图识别模块。

> 2026-07-07 执行记录：已下载 Hugging Face 上的 Bitext Customer Support 与 Bitext Retail/eCommerce
> 公开 CSV，映射到当前 Java `IntentAnalysisService` 的 11 类标签空间，并训练 `intent-cls-v0.2-public`。
> 产物见 `models/intent/intent-cls-v0.2-public/`，评估报告见
> `docs/intent/intent-model-v0.2-public-eval-report.md`。WWW2025 仍需天池 / ModelScope 登录许可后再接入。

---

## 1. 结论

本专项只解决一件事：

```text
训练一个电商客服意图识别分类模型，并接入当前 IntentAnalysisService / AgentGraph。
```

它不是全链路评估系统。它是全链路 AgentGraph 里的一个“零件”：

```text
用户 query
  -> Intent Classifier
  -> primaryIntent / confidence / riskLevel / slots
  -> IntentDecisionPolicy
  -> AgentGraph 后续节点
```

当前项目还没有生产线上真实数据，所以第一阶段采用：

```text
公开数据冷启动
  -> public label 映射成本项目 intentCode
  -> 手写中文 seed/test/stress 样本
  -> 训练 baseline classifier
  -> 离线评估
  -> 接入 Spring Boot shadow / 可切换模式
```

---

## 2. 本专项边界

### 2.1 本专项负责

```text
1. 定义 intentCode 标签体系。
2. 下载/整理公开客服与电商数据。
3. 建 public label -> project intentCode 映射。
4. 构造 train/dev/test/stress 数据集。
5. 训练 intent classifier baseline。
6. 评估 accuracy / macroF1 / OOS recall / high-risk recall。
7. 部署推理服务。
8. 接入 IntentAnalysisService。
9. 在 chatWithGraph 的 intent_risk 节点使用模型结果。
```

### 2.2 本专项不负责

```text
1. 不评估完整 AgentGraph 每个节点是否正确。
2. 不做 RAG Recall/MRR/NDCG 全链路报告。
3. 不做工具调用、审批、最终回答的系统级打分。
4. 不替代后续 AgentGraph Eval。
```

一句话：

```text
本专项训练“意图识别零件”，不评估“整台机器”。
```

---

## 3. 推荐目录结构

```text
data/
  intent/
    raw/                         # 原始公开数据
    mapping/                     # 外部标签到项目标签的映射
    normalized/                  # 统一 schema 后的数据
    labeled/                     # 手写 seed / test / stress 样本
    splits/                      # train/dev/test/stress
    exports/                     # 训练导出文件

scripts/
  intent/
    download_public_intent_dataset.py
    map_public_labels.py
    normalize_intent_dataset.py
    split_intent_dataset.py
    train_intent_model.py
    evaluate_intent_model.py
    export_intent_model.py

models/
  intent/
    intent-cls-v0.1/

docs/
  intent/
    intent-label-spec-v0.1.md
    intent-model-v0.1-eval-report.md
```

---

## 4. 阶段拆分

## 阶段 A：标签体系与输出协议

### 目标

固定第一版电商客服 intent 标签，不然后续数据和模型都会反复返工。

### 交付物

```text
docs/intent/intent-label-spec-v0.1.md
data/intent/label_schema_v0.1.json
```

### 第一版 intentCode

售前：

```text
PRODUCT_INFO
PRICE_PROMOTION
STOCK_AVAILABILITY
DELIVERY_TIME
SHIPPING_FEE
PRODUCT_RECOMMENDATION
PRODUCT_COMPARISON
PAYMENT_METHOD
COUPON_PROMOTION
```

售后：

```text
ORDER_STATUS
LOGISTICS_TRACKING
LOGISTICS_DELAY
RETURN_REFUND_POLICY
RETURN_REFUND_APPLY
EXCHANGE_APPLY
QUALITY_ISSUE
INVOICE_REQUEST
COUPON_COMPENSATION
CANCEL_ORDER
WARRANTY_AFTER_SALES
```

风险与兜底：

```text
COMPLAINT_RISK
HUMAN_AGENT
CHITCHAT
UNKNOWN_OOS
```

### 输出协议

模型第一版只直接预测：

```json
{
  "primaryIntent": "RETURN_REFUND_APPLY",
  "confidence": 0.91,
  "scores": {
    "RETURN_REFUND_APPLY": 0.91,
    "RETURN_REFUND_POLICY": 0.31
  }
}
```

`riskLevel`、`requiresTool`、`requiresApproval` 第一版由规则派生：

```text
primaryIntent
  -> IntentDecisionPolicy
  -> riskLevel / requiresTool / requiresApproval / handoffRequired
```

### 验收标准

```text
1. 每个 intentCode 有明确中文定义。
2. 每个 intentCode 有 5-10 条正例。
3. 混淆标签有判定规则。
4. 输出字段能直接服务 AgentGraph。
```

---

## 阶段 B：公开数据下载与标签映射

### 目标

用公开数据构建 `Public Baseline Dataset v0.1`。

### 推荐数据源

```text
1. Bitext customer support dataset
2. Bitext retail/eCommerce dataset
3. JDDC / JDDC 2.1，用作中文表达与多轮样本参考
4. MCIC，用作中文电商售后意图体系参考
5. 手写 OOS / prompt injection / 投诉风险样本
```

### 交付物

```text
data/intent/raw/
data/intent/mapping/public-label-to-project-intent-v0.1.json
scripts/intent/download_public_intent_dataset.py
scripts/intent/map_public_labels.py
```

### 映射规则示例

```json
{
  "refund_request": {
    "primaryIntent": "RETURN_REFUND_APPLY",
    "riskLevel": "LOW"
  },
  "return_policy": {
    "primaryIntent": "RETURN_REFUND_POLICY",
    "riskLevel": "LOW"
  },
  "track_order": {
    "primaryIntent": "LOGISTICS_TRACKING",
    "riskLevel": "LOW"
  },
  "complaint": {
    "primaryIntent": "COMPLAINT_RISK",
    "riskLevel": "HIGH"
  }
}
```

### 验收标准

```text
1. 公开数据能落到统一 JSONL。
2. 无法稳定映射的外部 label 不进入 train。
3. 每条样本保留 sourceDataset / sourceLabel / mappedIntent。
4. 映射规则可审计、可修改、可版本化。
```

---

## 阶段 C：数据标准化与切分

### 目标

把公开数据、手写中文 seed、OOS 样本统一成训练格式。

### 标准格式

```json
{
  "id": "intent-public-000001",
  "datasetVersion": "ecommerce-intent-public-v0.1.0",
  "text": "我想退货退款",
  "history": [],
  "primaryIntent": "RETURN_REFUND_APPLY",
  "secondaryIntents": [],
  "riskLevel": "LOW",
  "isOos": false,
  "source": "public_dataset",
  "sourceDataset": "bitext_customer_support",
  "sourceLabel": "refund_request",
  "labelQuality": "silver"
}
```

### 交付物

```text
scripts/intent/normalize_intent_dataset.py
scripts/intent/split_intent_dataset.py
data/intent/normalized/ecommerce-intent-public-v0.1.0.jsonl
data/intent/labeled/ecommerce-intent-seed-v0.1.0.jsonl
data/intent/splits/train.jsonl
data/intent/splits/dev.jsonl
data/intent/splits/test.jsonl
data/intent/splits/stress.jsonl
```

### 数据规模

```text
train/dev/test 总量：15,000-30,000
中文 seed/test/stress：1,000-2,000
OOS：2,000+
COMPLAINT_RISK：500+
每个核心 intent test 样本：50+
```

### 验收标准

```text
1. train/dev/test 按 label 分层切分。
2. 同一来源样本或同一改写簇不能同时进 train 和 test。
3. test/stress 集 100% 人工复核。
4. 所有样本都是 UTF-8 JSONL。
```

---

## 阶段 D：训练 baseline 模型

### 目标

训练第一版中文意图分类模型。

### 推荐模型

```text
中文 BERT / RoBERTa / MacBERT base 级别
```

第一版任务：

```text
输入：text
输出：primaryIntent
附加：confidence / scores
```

暂不让模型直接预测：

```text
requiresTool
requiresApproval
expectedActionType
```

这些由 `IntentDecisionPolicy` 派生，更稳定。

### 交付物

```text
scripts/intent/train_intent_model.py
models/intent/intent-cls-v0.1/
```

### 训练硬件

```text
推荐：NVIDIA 12GB+ GPU
可选：云 GPU T4 / L4 / A10
不推荐：纯 CPU 训练
```

### 验收标准

```text
训练脚本能从 splits/train.jsonl 训练模型
模型能保存 tokenizer / config / weights / label_map
训练过程记录 datasetVersion / baseModel / hyperParams
```

---

## 阶段 E：离线评估与错误分析

### 目标

确认 baseline 模型是否可进入 Java 接入阶段。

### 指标

```text
accuracy
macroF1
perIntentPrecision
perIntentRecall
confusionMatrix
OOS recall
COMPLAINT_RISK recall
```

### baseline v0.1 验收门槛

```text
overall accuracy >= 0.82
macroF1 >= 0.75
OOS recall >= 0.80
COMPLAINT_RISK seed recall >= 0.90
```

### 必看混淆对

```text
RETURN_REFUND_POLICY vs RETURN_REFUND_APPLY
LOGISTICS_TRACKING vs LOGISTICS_DELAY
QUALITY_ISSUE vs COMPLAINT_RISK
UNKNOWN_OOS vs CHITCHAT
```

### 交付物

```text
scripts/intent/evaluate_intent_model.py
docs/intent/intent-model-v0.1-eval-report.md
data/intent/exports/error_cases_v0.1.jsonl
```

### 验收标准

```text
1. 输出整体指标。
2. 输出每个 intent 的 precision/recall/F1。
3. 输出混淆矩阵。
4. 输出错误样本，用于下一轮补数据。
```

---

## 阶段 F：推理服务

### 目标

把模型变成 Spring Boot 可调用的推理服务。

### 第一版推荐

```text
Python FastAPI intent inference service
```

接口：

```http
POST /api/v1/intent/predict
```

请求：

```json
{
  "text": "我这个订单要退款",
  "history": []
}
```

响应：

```json
{
  "primaryIntent": "RETURN_REFUND_APPLY",
  "confidence": 0.91,
  "scores": {
    "RETURN_REFUND_APPLY": 0.91,
    "RETURN_REFUND_POLICY": 0.32
  },
  "modelVersion": "intent-cls-v0.1",
  "datasetVersion": "ecommerce-intent-public-v0.1.0",
  "latencyMs": 28
}
```

### 验收标准

```text
p95 latency <= 150ms，不含网络
服务支持健康检查
服务支持模型版本返回
错误时返回可识别 errorCode
```

---

## 阶段 G：Spring Boot 接入

### 目标

让当前 `IntentAnalysisService` 可以调用新模型，但保留规则兜底和可切换能力。

### 建议新增类

```text
src/main/java/com/example/aiagent/customer/intent/IntentModelClient.java
src/main/java/com/example/aiagent/customer/intent/IntentPredictionResult.java
src/main/java/com/example/aiagent/customer/intent/IntentDecisionPolicy.java
src/main/java/com/example/aiagent/config/IntentModelProperties.java
```

### 接入结构

```text
IntentAnalysisService
  -> IntentModelClient
  -> IntentDecisionPolicy
  -> IntentAnalysisResponse
  -> CustomerServiceAgentGraphService.intent_risk
```

### 兜底策略

```text
1. 模型超时：回退当前规则版 IntentAnalysisService。
2. confidence 太低：UNKNOWN_OOS 或 LOW_CONFIDENCE。
3. 命中高风险关键词：规则覆盖为 COMPLAINT_RISK。
4. 模型服务异常：记录 fallbackReason。
```

### 验收标准

```text
1. chatWithGraph 可配置使用 MODEL / RULE / SHADOW 三种模式。
2. SHADOW 模式下模型只记录结果，不影响真实决策。
3. trace 里记录 modelVersion / datasetVersion / confidence / fallbackReason。
4. 模型异常不影响 chatWithGraph 可用性。
```

---

## 5. 最小执行顺序

```text
1. 固定 intent 标签体系
2. 建 public label 映射
3. 下载 Bitext 数据
4. 标准化 JSONL
5. 手写中文 seed/test/stress
6. 切分 train/dev/test/stress
7. 训练 baseline
8. 输出评估报告
9. 做 Python 推理服务
10. Spring Boot 接入 SHADOW 模式
```

---

## 6. 关键风险

| 风险 | 应对 |
|---|---|
| 公开数据和本项目标签不一致 | 必须做 label mapping，不直接照搬外部标签 |
| 中文表达不足 | 手写中文 seed + JDDC 表达参考 + 翻译改写 |
| OOS 能力弱 | 单独建设 OOS/stress 集 |
| 高风险漏判 | 规则兜底覆盖模型输出 |
| 模型置信度不准 | 用 dev/test 校准阈值 |
| 接入后影响 AgentGraph | 先 SHADOW，再灰度切换 |

---

## 7. 与全链路评估系统的关系

本专项产物会被全链路评估系统使用。

```text
Intent Classifier
  -> 接入 chatWithGraph
  -> AgentGraph Eval 评估 intent_risk 节点
  -> 如果意图误判导致工具/审批/回答错误
  -> 反向补数据、改标签、重训模型
```

不要把两个系统混在一起：

```text
意图模型训练：解决分类模型怎么训、怎么接入。
全链路评估：解决接入后整条 AgentGraph 是否真的变好。
```
