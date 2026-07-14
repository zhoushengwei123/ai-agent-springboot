# WWW2025 电商意图识别训练指南

> 目标：用 WWW2025 公开数据集，先跑通一条**最小可复现**的中文电商意图识别训练链路。  
> 适用范围：学习项目、论文复现、离线实验。  
> 不做的事：本指南**不直接微调 GLM 4.7**，也**不直接替换 Java 主链路**。

---

## 1. 先给结论

最推荐的训练顺序不是：

```text
直接微调 GLM 4.7
```

而是：

```text
1. 先用 WWW2025 的标注数据训练一个“小模型意图分类器”
2. 跑通数据清洗、标签映射、训练、评估、导出
3. 看清楚哪些意图能学到、哪些学不到
4. 再决定要不要上 LLM 微调 / 蒸馏 / 弱监督补数
```

原因很简单：

```text
1. WWW2025 标注量不大，先做小模型更稳。
2. 你当前项目的核心是“工程化意图识别模块”，不是“训练一个特别大的模型”。
3. 先把训练闭环跑通，后面才能讲清楚：规则、分类器、LLM 三者如何协作。
```

---

## 2. 本项目里推荐的训练目标

### 2.1 第一阶段目标

先训练：

```text
WWW2025 原始标签空间
```

而不是一上来强行映射到：

```text
REFUND / LOGISTICS / INVOICE / COUPON / COMPLAINT / ...
```

原因：

```text
1. WWW2025 的原始 intent label 和你项目标签体系不一定一一对应。
2. 如果没看清标签就先硬映射，很容易把数据质量搞坏。
3. 先训练原始标签，你能先看到：
   - 哪些标签样本特别少
   - 哪些标签容易混淆
   - 这个数据集到底更偏售前还是售后
```

### 2.2 第二阶段目标

等第一阶段跑通后，再做：

```text
WWW2025 原始标签 -> 项目标签 的映射
```

例如：

```text
物流查询类标签    -> LOGISTICS
退货退款类标签    -> REFUND
投诉维权类标签    -> COMPLAINT
商品属性/商品咨询  -> 可以先归到 POLICY_CONSULT 或新建 PRESALES_PRODUCT
```

提醒：

```text
WWW2025 很可能更偏商品问答/多模态客服，而你项目现在更偏售后客服。
所以它适合做“训练起点”，不适合直接当最终生产标签金标准。
```

---

## 3. 目录约定

本次新增脚手架使用下面目录：

```text
data/
  intent-www2025/
    raw/         # 你手工下载下来的原始数据
    prepared/    # 清洗和标签映射后的训练数据
    artifacts/   # 训练输出：模型、label 映射、metrics

scripts/
  intent_www2025/
    requirements.txt
    prepare_www2025_dataset.py
    train_intent_classifier.py
    label_mapping.example.json
```

---

## 4. 环境准备

建议新建一个独立 Python 环境，不要污染你现在的 OCR 或 Java 相关环境。

PowerShell：

```powershell
conda create -n intent-www2025 python=3.11 -y
conda activate intent-www2025
pip install -r .\scripts\intent_www2025\requirements.txt
```

如果你没有 conda，也可以直接：

```powershell
py -3.11 -m venv .venv-intent-www2025
.\.venv-intent-www2025\Scripts\activate
pip install -r .\scripts\intent_www2025\requirements.txt
```

---

## 5. 下载与放置数据

### 5.1 手工下载

WWW2025 数据集是比赛数据，通常需要你自己登录后下载。

链接：

```text
https://tianchi.aliyun.com/competition/entrance/532277
https://www.modelscope.cn/datasets/smau0441/www2025-train
```

### 5.2 数据使用提醒

风险提醒：

```text
比赛数据往往有使用范围限制。
在把它接到项目仓库、做公开发布、写成可分发训练集之前，
你必须先确认它是否允许比赛外训练、二次分发和商用。
```

### 5.3 放置方式

把你下载后的原始文件放到：

```text
data/intent-www2025/raw/
```

例如：

```text
data/intent-www2025/raw/train.csv
data/intent-www2025/raw/train.jsonl
```

---

## 6. 第一步：先观察字段和标签

你当前最先要做的不是训练，而是：

```text
先看清楚原始数据到底有哪些字段、有哪些标签
```

如果是 CSV，先用 Excel / pandas 看：

```text
哪一列是用户文本
哪一列是标签
是否有图片字段 / 商品字段 / 对话上下文
标签总共有多少类
每一类有多少样本
```

常见情况：

```text
text 字段名可能不是 text，而是 query / user_utterance / instruction / sentence
label 字段名可能不是 label，而是 intent / category / target
```

---

## 7. 第二步：清洗和标准化

运行准备脚本：

CSV 示例：

```powershell
python .\scripts\intent_www2025\prepare_www2025_dataset.py `
  --input .\data\intent-www2025\raw\train.csv `
  --text-field text `
  --label-field label `
  --output-dir .\data\intent-www2025\prepared
```

JSONL 示例：

```powershell
python .\scripts\intent_www2025\prepare_www2025_dataset.py `
  --input .\data\intent-www2025\raw\train.jsonl `
  --format jsonl `
  --text-field text `
  --label-field label `
  --output-dir .\data\intent-www2025\prepared
```

它会做：

```text
1. 去空文本
2. 去空标签
3. 统一输出 train.jsonl
4. 生成 label_to_id.json
5. 生成 dataset_summary.json
```

输出目录：

```text
data/intent-www2025/prepared/
  train.jsonl
  label_to_id.json
  dataset_summary.json
```

---

## 8. 第三步：如果需要，再做标签映射

如果你已经看清楚 WWW2025 的标签，并且准备把它们映射到你项目标签，可以新建一个 mapping 文件。

先复制：

```text
scripts/intent_www2025/label_mapping.example.json
```

例如改成：

```json
{
  "物流轨迹查询": "LOGISTICS",
  "发货时效咨询": "LOGISTICS",
  "退货退款申请": "REFUND",
  "售后政策咨询": "REFUND",
  "投诉维权": "COMPLAINT"
}
```

再重新执行准备脚本：

```powershell
python .\scripts\intent_www2025\prepare_www2025_dataset.py `
  --input .\data\intent-www2025\raw\train.csv `
  --text-field text `
  --label-field label `
  --mapping-file .\scripts\intent_www2025\label_mapping.json `
  --output-dir .\data\intent-www2025\prepared
```

提醒：

```text
这一步不要着急。
如果你还没完全理解原始标签语义，就先不要映射到项目标签。
```

---

## 9. 第四步：训练一个小模型分类器

运行训练脚本：

```powershell
python .\scripts\intent_www2025\train_intent_classifier.py `
  --train-file .\data\intent-www2025\prepared\train.jsonl `
  --output-dir .\data\intent-www2025\artifacts\macbert-www2025 `
  --model-name hfl/chinese-macbert-base `
  --epochs 8 `
  --batch-size 16 `
  --learning-rate 2e-5
```

默认做法：

```text
1. 按标签分层切分 train / val
2. 用 Hugging Face Transformers 做 sequence classification
3. 指标输出 accuracy / macro-f1 / weighted-f1
4. 保存 best checkpoint、label_to_id.json、metrics.json
```

为什么默认是 `hfl/chinese-macbert-base`：

```text
1. 中文分类任务常用
2. 比直接微调 GLM 4.7 简单很多
3. 数据少时更适合先做基线
```

---

## 10. 训练完成后你要看什么

不要只看：

```text
accuracy
```

你更应该看：

```text
1. macro-f1
   样本不均衡时更重要

2. 每类样本数
   小样本标签可能根本学不动

3. confusion matrix
   哪些类总是互相混淆

4. 售前 vs 售后
   数据是否天然偏某一侧
```

如果结果很差，先不要怀疑模型，先查：

```text
1. 标签是不是太碎
2. 样本量是不是太少
3. 你是不是把多轮上下文拆坏了
4. 原始标签是否和项目目标不一致
```

---

## 11. 你这个项目里最推荐的训练路线

### 路线 A：先只做离线实验

```text
WWW2025 原始标签
  -> 小模型训练
  -> 输出分类指标
  -> 看是否值得继续做标签映射
```

这是最推荐的第一步。

### 路线 B：再做项目标签映射

```text
WWW2025 原始标签
  -> 映射到 REFUND / LOGISTICS / COMPLAINT / ...
  -> 再训一个“项目标签版本”的小模型
```

### 路线 C：最后才考虑和 Java 主链路融合

可以做成：

```text
规则层
  -> 小模型分类器
  -> LLM Hybrid
```

也就是：

```text
规则拦高风险
小模型做低成本主分类
LLM 只处理冲突和疑难样本
```

这比你现在直接让所有模糊样本都走 LLM 更有工程味。

---

## 12. 当前不建议你做的事

### 12.1 不建议一上来微调 GLM 4.7

原因：

```text
1. 数据不大
2. 成本高
3. 训练和部署复杂
4. 你现在最缺的不是“大模型训练”，而是“训练闭环认知”
```

### 12.2 不建议一开始就追求接入 Java 在线推理

原因：

```text
先把数据、标签、训练、评估弄清楚，再谈部署。
否则很容易变成“模型没训明白，就开始纠结怎么接 Controller”。
```

---

## 13. 训练完成后的下一步

你把第一轮训练跑通后，下一步最推荐的是：

```text
1. 抽 100 条 WWW2025 样本
2. 人工看标签
3. 设计“原始标签 -> 项目标签”的映射表
4. 再训一版项目标签模型
5. 和你当前 HybridIntentRouter 做对比实验
```

对比重点：

```text
规则直通样本
规则冲突样本
“材料/流程/通知”这种泛化词样本
物流 + 投诉威胁这种复合样本
```

---

## 14. 一句话建议

最推荐的起步方式：

```text
先把 WWW2025 当成“训练闭环练习数据集”，
训练一个中文小模型意图分类器，
不要一上来就微调 GLM，也不要马上替换 Java 主链路。
```
