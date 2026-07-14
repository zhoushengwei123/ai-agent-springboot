# Intent 02 模型接入代码阅读指南

## 阅读前整体认知

本阶段新增两条线：

```text
Python 推理线：
  model.safetensors
    -> intent_inference_service.py
    -> POST /api/v1/intent/predict

Java 接入线：
  IntentAnalysisController
    -> IntentAnalysisService
    -> ModelBackedIntentRouter
    -> IntentModelClient
    -> IntentDecisionPolicy
    -> IntentAnalysisResponse
```

旧链路没有删除：

```text
HybridIntentRouter = 规则 + LLM 旧主链路
ModelBackedIntentRouter = 新总入口，按配置决定是否调用训练模型
```

## 基础知识

### 1. 为什么要有推理服务

训练模型是 Python / PyTorch / Transformers 生态产物，Java 直接加载成本高。

所以第一版采用：

```text
Java Spring Boot
  -> HTTP
  -> Python FastAPI
  -> GPU Transformer
```

### 2. 为什么 riskLevel 不由模型直接输出

模型只负责：

```text
text -> primaryIntent / confidence / scores
```

Java 负责：

```text
primaryIntent + 高风险关键词
  -> riskLevel / routeTarget / shouldEscalate
```

这样投诉、监管、12315、起诉等高风险词不会被模型漏判直接放行。

## 文件 1：`scripts/intent/intent_inference_service.py`

**作用**：加载训练好的 Transformer 模型，提供 HTTP 推理接口。

关键代码：

```python
tokenizer = AutoTokenizer.from_pretrained(model_dir, local_files_only=True)
model = AutoModelForSequenceClassification.from_pretrained(
    model_dir,
    local_files_only=True,
    attn_implementation="eager",
).to("cuda")
model.eval()
```

逐块讲解：

- `local_files_only=True`：推理服务启动时只读本地模型目录，不再临时下载，避免线上启动卡住。
- `attn_implementation="eager"`：绕开当前环境中 cuDNN SDPA 的兼容问题。
- `.to("cuda")`：明确使用 GPU。
- `model.eval()`：关闭 dropout，让推理结果稳定。

预测接口：

```python
@app.post("/api/v1/intent/predict", response_model=PredictResponse)
@torch.no_grad()
def predict(request: PredictRequest = Body(...)) -> PredictResponse:
```

逐块讲解：

- `Body(...)`：明确请求来自 JSON body，不让 FastAPI 误判为 query。
- `torch.no_grad()`：推理不需要梯度，节省显存和计算。
- 返回 `primaryIntent/confidence/scores/modelVersion/datasetVersion/latencyMs`，供 Java trace 使用。

## 文件 2：`IntentModelProperties.java`

**作用**：绑定模型服务配置。

关键配置：

```java
@ConfigurationProperties(prefix = "customer.intent.model")
public class IntentModelProperties {
    private IntentModelMode mode = IntentModelMode.HYBRID;
    private String baseUrl = "http://127.0.0.1:18081";
    private double minConfidence = 0.55;
}
```

逐块讲解：

- `mode=HYBRID`：默认不改变原行为。
- `baseUrl`：Python FastAPI 服务地址。
- `minConfidence`：模型低置信阈值，低于它归为 `UNKNOWN`。

## 文件 3：`IntentModelClient.java`

**作用**：Java 调 Python 模型服务。

关键代码：

```java
SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
requestFactory.setConnectTimeout(properties.getConnectTimeout());
requestFactory.setReadTimeout(properties.getReadTimeout());
this.restClient = restClientBuilder
        .clone()
        .baseUrl(properties.getBaseUrl())
        .requestFactory(requestFactory)
        .build();
```

逐块讲解：

- `connectTimeout/readTimeout`：模型服务不能拖垮主流程。
- `restClientBuilder.clone()`：复用项目全局 Jackson 2 转换器，避免 Boot 4 Jackson 2/3 双轨问题。
- `baseUrl`：固定模型服务根地址，调用时只传 path。

预测：

```java
IntentPredictionResult result = restClient.post()
        .uri(properties.getPredictPath())
        .contentType(MediaType.APPLICATION_JSON)
        .body(request)
        .retrieve()
        .body(IntentPredictionResult.class);
```

## 文件 4：`IntentDecisionPolicy.java`

**作用**：把模型结果转成业务决策。

关键代码：

```java
String intentCode = normalizeIntent(prediction.primaryIntent(), prediction.confidence(), properties.getMinConfidence());
String riskLevel = detectRiskLevel(messageText, intentCode);
boolean shouldEscalate = shouldEscalate(intentCode, riskLevel);
String routeTarget = shouldEscalate ? ROUTE_ESCALATION_QUEUE : routeFor(intentCode);
```

逐块讲解：

- `normalizeIntent`：低置信归 `UNKNOWN`。
- `detectRiskLevel`：Java 侧高风险兜底。
- `shouldEscalate`：投诉和高风险强制升级。
- `routeFor`：不同 intent 进入自助、人工或升级队列。

## 文件 5：`ModelBackedIntentRouter.java`

**作用**：模型接入后的唯一主入口。

关键代码：

```java
return switch (modelProperties.getMode()) {
    case MODEL -> analyzeWithModelFallback(tenantId, messageText);
    case SHADOW -> analyzeWithShadow(tenantId, messageText);
    case HYBRID -> hybridIntentRouter.analyze(tenantId, messageText);
};
```

逐块讲解：

- `HYBRID`：完全旧链路。
- `MODEL`：模型主决策，异常回退旧链路。
- `SHADOW`：旧链路真实生效，模型只旁路记录。

为什么这里是 `@Primary`：

```text
IntentAnalysisService 只注入 IntentRouter。
Spring 会选择 @Primary 的 ModelBackedIntentRouter。
这样 Controller 和 Service 不需要知道底层到底是规则、LLM 还是模型。
```

## 阶段总流程图

```text
POST /api/v1/cs/intent/analyze-text
  -> IntentAnalysisController
  -> IntentAnalysisService.analyzeText
  -> IntentRouter(ModelBackedIntentRouter)
     ├─ HYBRID  -> HybridIntentRouter
     ├─ SHADOW  -> HybridIntentRouter + IntentModelClient(旁路)
     └─ MODEL   -> IntentModelClient
                  -> Python FastAPI /api/v1/intent/predict
                  -> IntentDecisionPolicy
                  -> IntentAnalysisResponse
```

## 阅读完成自测题

### 题 1：为什么 `ModelBackedIntentRouter` 要作为外层总入口？

答：为了保留旧 Hybrid 链路职责清晰，同时把模型灰度、回退、shadow 对比放在外层编排。

### 题 2：为什么默认模式是 `HYBRID`？

答：新增代码不能默认改变线上行为。测试或灰度时显式切 `MODEL` 或 `SHADOW`。

### 题 3：为什么 Python 服务要 `local_files_only=True`？

答：防止服务启动时临时访问 Hugging Face，避免网络问题让启动卡死。

### 题 4：模型返回 `COMPLAINT` 时 Java 还要做什么？

答：Java 还要派生 `riskLevel=HIGH`、`routeTarget=ESCALATION_QUEUE`、`shouldEscalate=true`。

### 题 5：模型服务异常怎么办？

答：`MODEL` 模式下 `ModelBackedIntentRouter` 捕获异常并回退 `HybridIntentRouter`，主流程不 500。

### 题 6：为什么要保留 `modelVersion/datasetVersion`？

答：线上误判排查必须知道是哪版模型、哪批数据训练出来的。
