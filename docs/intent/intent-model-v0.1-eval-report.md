# Intent Classifier v0.1 离线评估报告

## 1. 结论

- 模型目录：`models/intent/intent-cls-v0.1`
- 测试集：`data/intent/splits/test.jsonl`
- Test accuracy：`1.0000`
- Test macroF1：`1.0000`
- OOS recall：`1.0000`
- COMPLAINT recall：`1.0000`

提醒：本轮使用项目 seed 数据训练，不等同于真实生产泛化能力；公开数据或线上标注数据接入后必须重训。

## 2. 每类指标

| intent | precision | recall | f1 | support |
|---|---:|---:|---:|---:|
| `APPOINTMENT` | 1.0000 | 1.0000 | 1.0000 | 18 |
| `COMPLAINT` | 1.0000 | 1.0000 | 1.0000 | 18 |
| `COUPON` | 1.0000 | 1.0000 | 1.0000 | 18 |
| `INSURANCE_CLAIM` | 1.0000 | 1.0000 | 1.0000 | 18 |
| `INVOICE` | 1.0000 | 1.0000 | 1.0000 | 18 |
| `LOGISTICS` | 1.0000 | 1.0000 | 1.0000 | 18 |
| `POLICY_CONSULT` | 1.0000 | 1.0000 | 1.0000 | 18 |
| `PROACTIVE_NOTICE` | 1.0000 | 1.0000 | 1.0000 | 18 |
| `REFUND` | 1.0000 | 1.0000 | 1.0000 | 18 |
| `TECH_SUPPORT` | 1.0000 | 1.0000 | 1.0000 | 18 |
| `UNKNOWN` | 1.0000 | 1.0000 | 1.0000 | 18 |

## 3. 混淆矩阵

标签顺序：

```text
APPOINTMENT, COMPLAINT, COUPON, INSURANCE_CLAIM, INVOICE, LOGISTICS, POLICY_CONSULT, PROACTIVE_NOTICE, REFUND, TECH_SUPPORT, UNKNOWN
```

矩阵：

```text
 18   0   0   0   0   0   0   0   0   0   0
  0  18   0   0   0   0   0   0   0   0   0
  0   0  18   0   0   0   0   0   0   0   0
  0   0   0  18   0   0   0   0   0   0   0
  0   0   0   0  18   0   0   0   0   0   0
  0   0   0   0   0  18   0   0   0   0   0
  0   0   0   0   0   0  18   0   0   0   0
  0   0   0   0   0   0   0  18   0   0   0
  0   0   0   0   0   0   0   0  18   0   0
  0   0   0   0   0   0   0   0   0  18   0
  0   0   0   0   0   0   0   0   0   0  18
```

## 4. Stress 集结果

- Stress 集：`data/intent/splits/stress.jsonl`
- Stress accuracy：`0.9000`
- Stress macroF1：`0.8000`
- Stress 错误数：`1`

## 5. 错误样本

- Test 错误数：`0`
- Test + Stress 错误明细已导出：`data/intent/exports/error_cases_v0.1.jsonl`
