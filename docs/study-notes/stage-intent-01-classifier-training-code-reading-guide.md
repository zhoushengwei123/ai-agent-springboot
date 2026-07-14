# Intent 01 分类模型训练代码阅读指南

阅读时间：约 60-90 分钟  
阅读方法：按“数据生成 -> 切分 -> 训练 -> 评估”的真实执行顺序阅读。

---

## 阅读前整体认知

本阶段代码只有一条离线训练线：

```text
标签规范
  -> 生成 seed JSONL
  -> 分层切分 train/dev/test
  -> 训练 TF-IDF + LogisticRegression
  -> 输出 model.joblib / label_map / metrics
  -> 评估 test + stress
  -> 导出 Markdown 报告和错误样本
```

入口文件：

```text
scripts/intent/build_seed_intent_dataset.py
scripts/intent/download_public_intent_dataset.py
scripts/intent/normalize_public_intent_dataset.py
scripts/intent/split_intent_dataset.py
scripts/intent/train_intent_model.py
scripts/intent/evaluate_intent_model.py
```

这条线暂时不改 Java 主链路。它先提供一个可复现的离线模型产物，后续再通过 Python 推理服务和 Java `IntentModelClient` 接入。

v0.2 追加了一条公开数据线：

```text
Hugging Face Bitext CSV
  -> download_public_intent_dataset.py
  -> normalize_public_intent_dataset.py
  -> data/intent/normalized/ecommerce-intent-public-seed-v0.2.0.jsonl
  -> split/train/evaluate
```

---

## 基础知识

### 1. 什么是 JSONL

```text
JSONL = 一行一个 JSON 对象
```

本项目训练数据采用 JSONL，是因为：

```text
1. 大数据集可以逐行读取，不需要一次性读完整文件。
2. 每条样本可以保留 text、primaryIntent、riskLevel、sourceLabel 等审计字段。
3. Python、Java、Spark、Flink 都容易处理。
```

样例：

```json
{"text":"我要申请退款","primaryIntent":"REFUND","riskLevel":"LOW"}
{"text":"快递到哪了","primaryIntent":"LOGISTICS","riskLevel":"NONE"}
```

### 2. 什么是分层切分

普通随机切分可能导致某些小类完全不进 test。

分层切分的目标是：

```text
每个 intent 在 train/dev/test 中都按相近比例出现。
```

这样每个类别的 recall / precision 才能被评估。

### 3. 什么是 TF-IDF + LogisticRegression

本阶段模型不是大模型，而是一个传统文本分类 baseline：

```text
文本
  -> 字符 n-gram 特征
  -> TF-IDF 权重
  -> LogisticRegression 多分类
  -> intentCode
```

为什么中文这里用字符 n-gram：

```text
中文没有天然空格分词。
字符 2-4 gram 可以覆盖 “退款”、“申请退款”、“12315投诉” 这类局部模式。
```

---

## 按执行顺序逐文件精读

## 文件 1：`data/intent/label_schema_v0.1.json`

**文件位置**：`data/intent/label_schema_v0.1.json`

**关键代码块**：

```json
{
  "datasetVersion": "ecommerce-intent-seed-v0.1.0",
  "labelSpace": "current-java-intent-router-v0.1",
  "labels": [
    {
      "intentCode": "LOGISTICS",
      "description": "物流、快递、发货、配送、签收、包裹位置查询。"
    }
  ]
}
```

**逐块讲解**：

- `datasetVersion`：这批数据的版本。模型训练时会写入 `metadata.json`，后续线上 trace 可以知道模型来自哪批数据。
- `labelSpace`：说明本轮不是专项计划里的 25 类细标签，而是当前 Java 主链路已有的 11 类标签。
- `labels`：每个 `intentCode` 的中文定义，避免训练样本和 Java 规则各说各话。

**和其它文件的关系**：

```text
label_schema_v0.1.json
  -> docs/intent/intent-label-spec-v0.1.md 的机器可读版本
  -> build_seed_intent_dataset.py 生成数据时遵循同一标签空间
```

---

## 文件 2：`scripts/intent/build_seed_intent_dataset.py`

**文件位置**：`scripts/intent/build_seed_intent_dataset.py`

### 2.1 标签定义

**关键代码块**：

```python
INTENT_DEFINITIONS = {
    "LOGISTICS": {
        "riskLevel": "NONE",
        "sourceLabel": "logistics_tracking",
        "actions": [
            "查一下物流",
            "看看快递到哪了"
        ],
        "objects": ["订单", "快递", "包裹"]
    }
}
```

**逐块讲解**：

- `INTENT_DEFINITIONS` 是本轮 seed 数据的源头。
- `riskLevel` 不是模型直接训练目标，但会保留到 JSONL，后续 `IntentDecisionPolicy` 可以复用。
- `sourceLabel` 模拟公开数据的外部标签，方便以后替换成 Bitext / WWW2025 的真实标签。
- `actions` 是用户表达动作，例如“查物流”“申请退款”。
- `objects` 是动作涉及的业务对象，例如“订单”“快递”“发票”。

**为什么这样写**：

```text
不用直接手写 1320 行 JSONL，而是把“标签语义”写成可审计的模板。
这样新增 intent 或扩充表达时，只改 actions/objects 就能重建数据。
```

### 2.2 生成文本

**关键代码块**：

```python
patterns = [
    f"{prefix}{action}{suffix}",
    f"{prefix}处理{obj}，{action}{suffix}",
    f"{obj}{action}应该怎么操作{suffix}",
    f"我的{obj}想{action}{suffix}",
    f"{action}，涉及{obj}{suffix}",
]
texts.add(rng.choice(patterns))
```

**逐行讲解**：

- `prefix`：模拟“你好、请问、麻烦”等真实客服开头。
- `action`：核心意图词，是最强监督信号。
- `obj`：业务对象，增加表达多样性。
- `suffix`：模拟“谢谢、比较急、订单号稍后发”等真实尾巴。
- `texts.add(...)`：用 set 去重，避免同一句话重复进入数据集。

**陷阱**：

```text
模板数据容易让 test 分数虚高。
所以本阶段报告明确写了：seed baseline 不等于真实生产泛化能力。
```

### 2.3 输出标准 JSONL

**关键代码块**：

```python
return {
    "id": f"intent-seed-{index:06d}",
    "datasetVersion": DATASET_VERSION,
    "text": text,
    "history": [],
    "primaryIntent": intent_code,
    "secondaryIntents": [],
    "riskLevel": risk_level,
    "isOos": intent_code == "UNKNOWN",
    "source": source,
    "sourceDataset": "project_seed_rules_v0.1",
    "sourceLabel": source_label,
    "labelQuality": "seed",
}
```

**逐行讲解**：

- `id`：稳定样本编号，错误分析时可以定位。
- `datasetVersion`：数据版本进入每条样本，避免后续混用数据。
- `history`：第一版先做单轮分类，所以为空数组；字段先保留，后续可扩展多轮上下文。
- `primaryIntent`：本轮模型唯一训练标签。
- `secondaryIntents`：先保留但不训练，后续可做多标签。
- `riskLevel`：规则派生字段，不让模型第一版直接学风险。
- `isOos`：`UNKNOWN` 的显式标记，用于计算 OOS recall。
- `sourceDataset/sourceLabel/labelQuality`：审计字段，后续接公开数据时非常重要。

---

## 文件 3：`scripts/intent/split_intent_dataset.py`

**文件位置**：`scripts/intent/split_intent_dataset.py`

### 3.1 读取 JSONL

**关键代码块**：

```python
if not record.get("text") or not record.get("primaryIntent"):
    raise ValueError(f"{path}:{line_no} missing text or primaryIntent")
```

**逐行讲解**：

- 训练最小必需字段是 `text` 和 `primaryIntent`。
- 如果缺字段直接失败，不静默跳过。
- 报错带 `path:line_no`，方便修数据。

### 3.2 分层切分

**关键代码块**：

```python
train_dev, test = train_test_split(
    records,
    test_size=args.test_size,
    random_state=args.seed,
    stratify=labels(records),
)
```

**逐行讲解**：

- `test_size`：默认 15% 样本进入 test。
- `random_state`：固定随机种子，保证每次生成结果一致。
- `stratify=labels(records)`：按 `primaryIntent` 分层，保证每个 intent 在 test 中都有样本。

**和其它文件的关系**：

```text
build_seed_intent_dataset.py
  -> labeled/ecommerce-intent-seed-v0.1.0.jsonl
  -> split_intent_dataset.py
  -> splits/train.jsonl / dev.jsonl / test.jsonl
  -> train_intent_model.py
```

---

## 文件 4：`scripts/intent/train_intent_model.py`

**文件位置**：`scripts/intent/train_intent_model.py`

### 4.1 构建标签映射

**关键代码块**：

```python
label_names = sorted({record["primaryIntent"] for record in train_records})
label_to_id = {label: index for index, label in enumerate(label_names)}
id_to_label = {str(index): label for label, index in label_to_id.items()}
```

**逐行讲解**：

- `label_names`：从训练集提取所有标签。
- `sorted(...)`：固定顺序，避免每次运行 label id 变化。
- `label_to_id`：训练/部署常用映射。
- `id_to_label`：推理输出时把数字类别还原成业务标签。

### 4.2 定义模型

**关键代码块**：

```python
model = Pipeline([
    ("tfidf", TfidfVectorizer(analyzer="char", ngram_range=(2, 4), min_df=1, sublinear_tf=True)),
    ("classifier", LogisticRegression(
        max_iter=args.max_iter,
        class_weight="balanced",
        solver="liblinear",
        random_state=20260707,
    )),
])
```

**逐行讲解**：

- `Pipeline`：把特征提取和分类器打包成一个对象，部署时只加载一个 `model.joblib`。
- `analyzer="char"`：按字符 n-gram 建特征，适合中文短文本。
- `ngram_range=(2, 4)`：使用 2 到 4 字符片段，例如“退款”“申请退款”“12315”。
- `sublinear_tf=True`：降低重复词对权重的过度影响。
- `class_weight="balanced"`：类别不均衡时给小类更高权重。本轮数据均衡，但保留这个生产习惯。
- `solver="liblinear"`：小数据集稳定、速度快。

### 4.3 保存产物

**关键代码块**：

```python
joblib.dump(model, output_dir / "model.joblib")
(output_dir / "label_to_id.json").write_text(...)
(output_dir / "metadata.json").write_text(...)
(output_dir / "dev_metrics.json").write_text(...)
```

**逐行讲解**：

- `model.joblib`：真正的模型文件，包含 TF-IDF 和分类器。
- `label_to_id.json/id_to_label.json`：部署和排查必需。
- `metadata.json`：记录训练数据、模型版本、超参数、训练耗时。
- `dev_metrics.json`：训练后立刻在 dev 集上验收。

---

## 文件 5：`scripts/intent/evaluate_intent_model.py`

**文件位置**：`scripts/intent/evaluate_intent_model.py`

### 5.1 加载模型并预测

**关键代码块**：

```python
model = joblib.load(model_dir / "model.joblib")
labels = sorted(json.loads((model_dir / "label_to_id.json").read_text(encoding="utf-8")).keys())
```

**逐行讲解**：

- `joblib.load(...)`：加载训练阶段保存的完整 Pipeline。
- `label_to_id.json`：评估时使用同一套标签顺序，避免混淆矩阵顺序漂移。

### 5.2 输出概率分数

**关键代码块**：

```python
probabilities = model.predict_proba(texts)
classes = list(model.classes_)
score_rows.append({label: round(float(row[classes.index(label)]), 6) for label in labels if label in classes})
```

**逐行讲解**：

- `predict_proba`：输出每个 intent 的概率分数。
- `classes`：模型内部类别顺序。
- `classes.index(label)`：把业务标签映射到概率矩阵列。
- `round(..., 6)`：错误样本里保留可读分数，便于排查模型为什么错。

### 5.3 错误样本导出

**关键代码块**：

```python
if record["primaryIntent"] != predicted:
    errors.append({
        "id": record.get("id"),
        "text": record["text"],
        "actual": record["primaryIntent"],
        "predicted": str(predicted),
        "scores": scores,
    })
```

**逐行讲解**：

- 只导出预测错误样本，不把全部预测都塞进报告。
- `actual/predicted` 是错误分析核心。
- `scores` 能看出模型是高置信错，还是几个 intent 分数很接近。

### 5.4 Markdown 报告

**关键代码块**：

```python
Path(args.report_output).write_text(markdown_report(metrics, model_dir, args.test_file, args.stress_file), encoding="utf-8")
```

**逐行讲解**：

- 评估结果不仅写 JSON，也写 Markdown。
- JSON 给程序读，Markdown 给人复盘。
- 这符合本项目“学习导向”的要求：每阶段都要能讲清楚。

---

## 阶段总流程图

```text
docs/intent/intent-label-spec-v0.1.md
data/intent/label_schema_v0.1.json
        |
        v
scripts/intent/build_seed_intent_dataset.py
        |
        +--> data/intent/labeled/ecommerce-intent-seed-v0.1.0.jsonl
        +--> data/intent/splits/stress.jsonl
        |
        v
scripts/intent/split_intent_dataset.py
        |
        +--> data/intent/splits/train.jsonl
        +--> data/intent/splits/dev.jsonl
        +--> data/intent/splits/test.jsonl
        |
        v
scripts/intent/train_intent_model.py
        |
        +--> models/intent/intent-cls-v0.1/model.joblib
        +--> models/intent/intent-cls-v0.1/label_to_id.json
        +--> models/intent/intent-cls-v0.1/metadata.json
        +--> models/intent/intent-cls-v0.1/dev_metrics.json
        |
        v
scripts/intent/evaluate_intent_model.py
        |
        +--> models/intent/intent-cls-v0.1/test_metrics.json
        +--> docs/intent/intent-model-v0.1-eval-report.md
        +--> data/intent/exports/error_cases_v0.1.jsonl
```

---

## 阅读完成自测题

### 题 1：为什么本轮没有直接训练 MacBERT？

答：当前仓库没有公开原始数据，本机也没有明确 GPU 训练前提。先用 scikit-learn baseline 跑通数据、训练、评估、产物闭环，后续拿到公开数据后再替换训练器。

### 题 2：为什么 `primaryIntent` 是训练目标，而 `riskLevel` 暂时不是？

答：第一版模型只负责主意图分类。风险等级更适合由 `IntentDecisionPolicy` 根据主意图、关键词和业务规则派生，避免模型漏掉投诉、监管这类高风险词。

### 题 3：为什么要保留 `sourceDataset/sourceLabel/labelQuality`？

答：后续会混合 seed、公开数据、真实客服标注数据。没有来源字段，就无法审计样本质量，也无法定位某个数据源是否污染模型。

### 题 4：为什么 test accuracy 是 1.0 仍然不能说生产可用？

答：本轮 seed 数据由模板生成，train/test 同分布且表达干净。真实用户会有错别字、省略、多意图、情绪化表达和上下文依赖，必须用人工复核 test/stress 集验证。

### 题 5：stress 集错的样本说明了什么？

答：`刚收到监管短信说材料缺失，我要补什么` 被预测为 `PROACTIVE_NOTICE`，说明“通知/短信/材料缺失”会压过“政策材料咨询”。这类混淆需要补 hard negative 或通过规则优先处理。

### 题 6：为什么中文短文本用字符 n-gram？

答：中文没有天然空格分词，客服短句又很短。字符 n-gram 可以直接学到“退款”“快递”“12315投诉”“开发票”等局部模式，不依赖分词器。

### 题 7：`label_to_id.json` 的作用是什么？

答：它固定业务标签和模型内部类别 id 的映射。部署、排查、评估时都需要同一套映射，避免模型输出数字后无法稳定还原业务 intent。

### 题 8：下一步接入 Java 前还缺什么？

答：还缺 Python FastAPI 推理服务、Java `IntentModelClient`、`IntentDecisionPolicy`、MODEL/RULE/SHADOW 三模式配置，以及模型异常时回退当前规则链路的逻辑。
