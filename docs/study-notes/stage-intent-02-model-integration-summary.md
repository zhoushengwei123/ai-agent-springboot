# Intent 02 模型推理服务与 Java 接入阶段总结

## 1. 本阶段做了什么

执行顺序：

```text
1. 确认 GPU 训练产物 models/intent/intent-cls-v0.3-bert-gpu 已生成。
2. 新增 Python FastAPI 推理服务，加载 Transformer 模型并暴露 /api/v1/intent/predict。
3. 新增 Java IntentModelClient，负责调用 Python 推理服务。
4. 新增 IntentDecisionPolicy，把模型 primaryIntent 转成 riskLevel / routeTarget / shouldEscalate。
5. 新增 ModelBackedIntentRouter，支持 HYBRID / MODEL / SHADOW 三种接入模式。
6. 修改 HybridIntentRouter，去掉 @Primary，让 ModelBackedIntentRouter 成为唯一主入口。
7. 修改 application.yml，加入 customer.intent.model 配置。
8. 启动 Python 推理服务、Kafka、Spring Boot，并用 /api/v1/cs/intent/analyze-text 完成接口验证。
```

## 2. 为什么要做

训练出的模型如果只停在 `model.safetensors`，不能服务 `chatWithGraph` 的 `intent_risk` 节点。

必须补齐接入层：

```text
用户消息
  -> Java IntentRouter
  -> Python 模型推理服务
  -> primaryIntent / confidence / scores
  -> Java IntentDecisionPolicy
  -> IntentAnalysisResponse
  -> IntentAnalysisService / AgentGraph
```

不这样做的代价：

```text
1. 模型无法被现有 Java 接口调用，只能离线评估。
2. 风险升级、人工路由等业务规则会散落到 Python，破坏 Java 主链路可控性。
3. 没有 SHADOW 模式，无法安全对比旧 Hybrid 和新模型。
```

## 3. 这么做的原因（设计取舍）

| 设计点 | 本阶段选择 | 没选的方案 | 原因 |
|---|---|---|---|
| 推理形态 | Python FastAPI 服务 | Java 直接加载 PyTorch | Java 直接跑 Transformer 成本高，Python 推理最直接 |
| Java 主入口 | 新增 `ModelBackedIntentRouter` | 直接改 `HybridIntentRouter` | 保留旧链路清晰职责，模型接入只做外层编排 |
| 接入模式 | `HYBRID / MODEL / SHADOW` | 只有 boolean 开关 | 生产灰度至少需要真实决策和旁路观察分开 |
| 风险决策 | Java `IntentDecisionPolicy` 派生 | 模型直接预测风险 | 高风险规则必须可解释、可兜底、可快速修改 |
| 默认模式 | `HYBRID` | 默认 `MODEL` | 新代码上线不改变现有行为，测试时显式切换 |

## 4. 改动文件清单

| 文件路径 | 改动类型 | 一句话作用 |
|---|---|---|
| `scripts/intent/intent_inference_service.py` | 新增 | Python FastAPI 推理服务 |
| `src/main/java/com/example/aiagent/customer/intent/IntentModelMode.java` | 新增 | 定义 HYBRID / MODEL / SHADOW 模式 |
| `src/main/java/com/example/aiagent/customer/intent/IntentModelProperties.java` | 新增 | 绑定 `customer.intent.model.*` 配置 |
| `src/main/java/com/example/aiagent/customer/intent/IntentPredictionResult.java` | 新增 | 承接 Python 模型响应 |
| `src/main/java/com/example/aiagent/customer/intent/IntentModelClient.java` | 新增 | 调用 Python 模型服务 |
| `src/main/java/com/example/aiagent/customer/intent/IntentDecisionPolicy.java` | 新增 | 将模型输出派生为业务决策 |
| `src/main/java/com/example/aiagent/customer/intent/ModelBackedIntentRouter.java` | 新增 | 模型接入后的唯一 `@Primary` 总入口 |
| `src/main/java/com/example/aiagent/customer/intent/HybridIntentRouter.java` | 修改 | 去掉 `@Primary`，作为旧链路兜底 |
| `src/main/resources/application.yml` | 修改 | 新增模型接入配置 |

## 5. 验收结果

### 5.1 编译

```powershell
mvn -q -DskipTests compile
```

真实结果：

```text
compile 通过，无 Java 编译错误。
```

### 5.2 Python 推理服务健康检查

```powershell
Invoke-RestMethod -Uri http://127.0.0.1:18081/health
```

真实输出：

```json
{
  "status": "UP",
  "modelVersion": "intent-cls-v0.3-bert-gpu",
  "datasetVersion": "ecommerce-intent-public-seed-v0.2.0",
  "device": "NVIDIA GeForce RTX 4070 Ti SUPER"
}
```

### 5.3 Python 模型预测

```powershell
POST http://127.0.0.1:18081/api/v1/intent/predict
```

真实输出核心字段：

```json
{
  "primaryIntent": "COMPLAINT",
  "confidence": 0.992805,
  "modelVersion": "intent-cls-v0.3-bert-gpu"
}
```

### 5.4 Java 意图接口 MODEL 模式

启动命令：

```powershell
set CUSTOMER_INTENT_MODEL_MODE=MODEL&&mvn spring-boot:run
```

测试接口：

```powershell
POST http://127.0.0.1:8081/api/v1/cs/intent/analyze-text
```

真实输出核心字段：

```json
{
  "intentCode": "COMPLAINT",
  "businessType": "COMPLAINT",
  "sentiment": "ANGRY",
  "riskLevel": "HIGH",
  "routeTarget": "ESCALATION_QUEUE",
  "shouldEscalate": true,
  "confidence": 0.9928,
  "analysisSource": "MODEL"
}
```

批量测试结果：

```json
[
  {"text": "我要申请退款", "intent": "REFUND", "source": "MODEL", "confidence": 0.9853, "risk": "LOW", "route": "HUMAN_QUEUE"},
  {"text": "快递到哪了", "intent": "LOGISTICS", "source": "MODEL", "confidence": 0.9798, "risk": "NONE", "route": "SELF_SERVICE"},
  {"text": "帮我开一下发票", "intent": "INVOICE", "source": "MODEL", "confidence": 0.9956, "risk": "NONE", "route": "SELF_SERVICE"},
  {"text": "帮我写一首诗", "intent": "UNKNOWN", "source": "MODEL", "confidence": 0.8762, "risk": "NONE", "route": "HUMAN_QUEUE"}
]
```

## 6. ★ 一道面试常问八股文题目

### 题目

为什么模型意图识别上线时要先做 SHADOW 模式，而不是直接全量替换旧规则？

### 标准答案

1. 规则链路是已验证的稳定基线，模型虽然离线指标高，但线上分布可能不同。
2. SHADOW 模式可以让模型旁路预测，不影响真实业务决策。
3. 通过对比 `Hybrid result` 和 `Model result`，可以收集误判样本、低置信样本和高风险冲突样本。
4. 高风险意图不能只看模型，必须保留规则兜底，例如投诉、监管、12315、起诉。
5. 只有在线上 shadow 数据证明收益稳定后，才适合灰度切 `MODEL`。

### 本项目如何体现

本项目新增：

```text
customer.intent.model.mode = HYBRID / MODEL / SHADOW
ModelBackedIntentRouter
IntentDecisionPolicy
IntentModelClient
```

`SHADOW` 模式下真实结果仍来自 `HybridIntentRouter`，模型结果只写入 explanation 观察。

### 加分点 / 深挖追问

追问：模型低置信怎么办？

答：`IntentDecisionPolicy` 会把低于 `customer.intent.model.min-confidence` 的预测归为 `UNKNOWN`，再由路由策略进入人工队列或回退旧链路，避免低置信硬猜业务流程。
