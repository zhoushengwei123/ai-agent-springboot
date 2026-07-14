# Intent 01 分类模型训练阶段总结

## 1. 本阶段做了什么

执行顺序：

```text
1. 阅读 docs/intent-classifier-training-and-integration-plan.md，确认本专项目标是训练 intent classifier baseline。
2. 检查 data/ 目录，确认当前没有 WWW2025 / Bitext 原始数据。
3. 固定当前可接入 Java 主链路的 11 类 intentCode。
4. 新增 seed 数据生成、切分、训练、评估脚本。
5. 生成 1320 条中文 seed 数据和 10 条 stress 样本。
6. 分层切分 train/dev/test。
7. 训练 intent-cls-v0.1 baseline 模型。
8. 输出 seed baseline 的 metrics、eval report、error cases。
9. 追加下载 Hugging Face Bitext Customer Support 与 Bitext Retail/eCommerce 公开 CSV。
10. 新增公开标签映射和标准化脚本，保留可稳定映射的 13,495 条公开样本。
11. 混入 1,320 条中文 seed，训练 `intent-cls-v0.2-public`。
12. 输出 v0.2 public 评估报告和错误样本。
```

文件清单：

```text
docs/intent/intent-label-spec-v0.1.md
data/intent/label_schema_v0.1.json
scripts/intent/build_seed_intent_dataset.py
scripts/intent/split_intent_dataset.py
scripts/intent/train_intent_model.py
scripts/intent/evaluate_intent_model.py
scripts/intent/download_public_intent_dataset.py
scripts/intent/normalize_public_intent_dataset.py
data/intent/labeled/ecommerce-intent-seed-v0.1.0.jsonl
data/intent/raw/bitext_customer_support.csv
data/intent/raw/bitext_retail_ecommerce.csv
data/intent/normalized/ecommerce-intent-public-seed-v0.2.0.jsonl
data/intent/splits/train.jsonl
data/intent/splits/dev.jsonl
data/intent/splits/test.jsonl
data/intent/splits/stress.jsonl
models/intent/intent-cls-v0.1/
models/intent/intent-cls-v0.2-public/
docs/intent/intent-model-v0.1-eval-report.md
docs/intent/intent-model-v0.2-public-eval-report.md
data/intent/exports/error_cases_v0.1.jsonl
data/intent/exports/error_cases_v0.2-public.jsonl
```

## 2. 为什么要做

当前 `chatWithGraph` 的 `intent_risk` 节点依赖 `IntentAnalysisService`，而现有实现主要是规则 + LLM hybrid。

如果没有一个独立训练出来的分类模型，会有三个问题：

```text
1. 意图识别能力无法离线评估，只能靠接口体验判断。
2. 规则命中边界不清楚，后续很难做数据闭环。
3. 接入模型服务时没有 modelVersion / datasetVersion / metrics 这些生产必需物料。
```

本阶段先把“数据 -> 训练 -> 评估 -> 模型产物”的闭环跑通，为后续公开数据、真实客服标注数据、Python 推理服务、Java SHADOW 接入打基础。

## 3. 这么做的原因（设计取舍）

| 设计点 | 本阶段选择 | 没选的方案 | 原因 |
|---|---|---|---|
| 标签空间 | 当前 Java 主链路 11 类 | 专项计划里的 25 类细标签 | 仓库没有公开原始数据，先对齐现有 `IntentAnalysisService` 才能接入 |
| 数据来源 | Bitext 公开数据 + 本地中文 seed 数据 | 只用 WWW2025 | WWW2025 涉及天池 / ModelScope 登录许可；Bitext 可直接下载并审计 |
| 模型 | `TfidfVectorizer + LogisticRegression` | MacBERT / RoBERTa 微调 | 本机可快速复现，不依赖 GPU；先完成 baseline 闭环 |
| 指标解读 | 明确标注 seed baseline | 宣称生产可用 | seed 数据模板化，test 分数只能证明脚本链路正确，不能证明真实泛化 |
| 错误分析 | 导出 test + stress 错误样本 | 只看 accuracy | stress 错误更能暴露混淆边界 |

主纲决策对应：

```text
公开数据冷启动 -> train/dev/test/stress -> 训练 baseline classifier -> 离线评估
```

本阶段因为没有公开数据，先用项目 seed 数据替代公开数据完成冷启动。

## 4. 改动文件清单

| 文件路径 | 改动类型 | 一句话作用 |
|---|---|---|
| `docs/intent/intent-label-spec-v0.1.md` | 新增 | 定义本轮训练使用的 11 类 intentCode |
| `data/intent/label_schema_v0.1.json` | 新增 | 机器可读标签 schema |
| `scripts/intent/build_seed_intent_dataset.py` | 新增 | 生成中文 seed 数据和 stress 样本 |
| `scripts/intent/split_intent_dataset.py` | 新增 | 按 intent 分层切分 train/dev/test |
| `scripts/intent/train_intent_model.py` | 新增 | 训练 TF-IDF + LogisticRegression baseline |
| `scripts/intent/evaluate_intent_model.py` | 新增 | 输出离线指标、混淆矩阵、错误样本和 Markdown 报告 |
| `scripts/intent/download_public_intent_dataset.py` | 新增 | 下载 Hugging Face Bitext 公开 CSV |
| `scripts/intent/normalize_public_intent_dataset.py` | 新增 | 将公开 intent 映射到项目 intentCode 并输出统一 JSONL |
| `data/intent/mapping/public-label-to-project-intent-v0.1.json` | 新增 | 公开标签到项目标签的审计映射表 |
| `data/intent/labeled/ecommerce-intent-seed-v0.1.0.jsonl` | 新增 | 1320 条 seed 标注样本 |
| `data/intent/splits/*.jsonl` | 新增 | 训练、验证、测试、stress 数据集 |
| `models/intent/intent-cls-v0.1/*` | 新增 | 模型、标签映射、metadata、metrics |
| `models/intent/intent-cls-v0.2-public/*` | 新增 | 公开数据混合版模型和指标 |
| `docs/intent/intent-model-v0.1-eval-report.md` | 新增 | 离线评估报告 |
| `docs/intent/intent-model-v0.2-public-eval-report.md` | 新增 | 公开数据混合版离线评估报告 |
| `data/intent/exports/error_cases_v0.1.jsonl` | 新增 | test + stress 错误样本 |

## 5. 验收结果

### 5.1 生成数据

```powershell
python scripts\intent\build_seed_intent_dataset.py --per-intent 120
```

真实输出：

```json
{
  "datasetVersion": "ecommerce-intent-seed-v0.1.0",
  "output": "data/intent/labeled/ecommerce-intent-seed-v0.1.0.jsonl",
  "stressOutput": "data/intent/splits/stress.jsonl",
  "records": 1320,
  "stressRecords": 10
}
```

### 5.2 分层切分

```powershell
python scripts\intent\split_intent_dataset.py
```

真实输出：

```json
{
  "total": 1320,
  "train": 924,
  "dev": 198,
  "test": 198
}
```

### 5.3 训练模型

```powershell
python scripts\intent\train_intent_model.py
```

真实输出：

```json
{
  "modelVersion": "intent-cls-v0.1",
  "trainSamples": 924,
  "devSamples": 198,
  "devAccuracy": 1.0,
  "devMacroF1": 1.0
}
```

### 5.4 离线评估

```powershell
python scripts\intent\evaluate_intent_model.py
```

真实输出：

```json
{
  "testAccuracy": 1.0,
  "testMacroF1": 1.0,
  "testErrors": 0,
  "stressErrors": 1,
  "stressAccuracy": 0.9
}
```

### 5.5 推理抽检

```powershell
python -c "import json, joblib; m=joblib.load('models/intent/intent-cls-v0.1/model.joblib'); samples=['我要申请退款','快递到哪了','你们再不处理我就打12315投诉','帮我写一首诗']; print(json.dumps(list(zip(samples, m.predict(samples))), ensure_ascii=False, indent=2))"
```

真实输出：

```json
[
  ["我要申请退款", "REFUND"],
  ["快递到哪了", "LOGISTICS"],
  ["你们再不处理我就打12315投诉", "COMPLAINT"],
  ["帮我写一首诗", "UNKNOWN"]
]
```

验收结论：

```text
训练闭环已完成，公开 Bitext baseline 产物可复现。
但 v0.2 仍混有英文公开数据和中文 seed 数据，线上真实泛化仍需要人工复核样本和 SHADOW 流量验证。
```

### 5.6 公开数据下载、标准化与 v0.2 训练

```powershell
python scripts\intent\download_public_intent_dataset.py
python scripts\intent\normalize_public_intent_dataset.py
python scripts\intent\split_intent_dataset.py --input data\intent\normalized\ecommerce-intent-public-seed-v0.2.0.jsonl --output-dir data\intent\splits-public-v0.2
python scripts\intent\train_intent_model.py --train-file data\intent\splits-public-v0.2\train.jsonl --dev-file data\intent\splits-public-v0.2\dev.jsonl --output-dir models\intent\intent-cls-v0.2-public --model-version intent-cls-v0.2-public --dataset-version ecommerce-intent-public-seed-v0.2.0
python scripts\intent\evaluate_intent_model.py --model-dir models\intent\intent-cls-v0.2-public --test-file data\intent\splits-public-v0.2\test.jsonl --stress-file data\intent\splits\stress.jsonl --metrics-output models\intent\intent-cls-v0.2-public\test_metrics.json --report-output docs\intent\intent-model-v0.2-public-eval-report.md --error-output data\intent\exports\error_cases_v0.2-public.jsonl
```

真实结果：

```json
{
  "publicRecords": 13495,
  "seedRecords": 1320,
  "combinedRecords": 14815,
  "train": 10369,
  "dev": 2223,
  "test": 2223,
  "devAccuracy": 0.9986504723346828,
  "devMacroF1": 0.9968103008946433,
  "testAccuracy": 0.9977507872244714,
  "testMacroF1": 0.9876423778003997,
  "testErrors": 5,
  "stressErrors": 1,
  "stressAccuracy": 0.9
}
```

## 6. ★ 一道面试常问八股文题目

### 题目

为什么意图识别分类任务不能只看 accuracy，还要看 macro-F1、混淆矩阵和高风险召回？

### 标准答案

1. `accuracy` 是整体预测正确率，样本类别均衡时有参考价值；但客服意图通常长尾严重，热门类别会掩盖小类问题。
2. `macro-F1` 会先算每个类别的 F1 再平均，每个类别权重相同，更能暴露少样本类别学不好。
3. 混淆矩阵可以看出模型把哪些类别互相误判，例如退款申请和退款政策、物流查询和物流延迟。
4. 高风险召回比整体准确率更重要，因为投诉、监管、起诉等漏判会直接影响风控和人工升级。
5. OOS recall 也很关键，模型不能把所有闲聊和无关问题硬塞进业务流程。

### 本项目如何体现

本阶段输出：

```text
accuracy
macroF1
per-intent precision/recall/F1
confusionMatrix
OOS recall
COMPLAINT recall
error_cases_v0.1.jsonl
```

并且 stress 集专门放了“物流 + 投诉”“监管短信 + 材料缺失”等混合表达，用来观察模型边界。

### 加分点 / 深挖追问

追问 1：如果 `COMPLAINT` recall 很低怎么办？

答：不能只靠模型重训，生产上要加规则兜底。模型预测前或预测后，只要命中 `投诉/12315/监管/起诉/曝光` 等高风险词，就强制提升风险等级并进入升级队列。

追问 2：为什么 seed test 1.0 不能代表生产可用？

答：因为 seed 数据和训练模板同源，分布太干净。真实客服消息有错别字、复合诉求、省略上下文、情绪表达和业务黑话，必须引入公开数据、真实标注数据、人工复核 test/stress 集后再判断生产可用性。
