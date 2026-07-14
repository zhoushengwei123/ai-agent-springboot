# Intent Classifier intent-cls-v0.2-public 离线评估报告

## 1. 结论

- 模型目录：`models/intent/intent-cls-v0.2-public`
- 测试集：`data\intent\splits-public-v0.2\test.jsonl`
- Test accuracy：`0.9978`
- Test macroF1：`0.9876`
- OOS recall：`1.0000`
- COMPLAINT recall：`1.0000`

提醒：本报告只证明当前离线数据集上的分类效果；线上真实泛化仍需要人工复核样本和 SHADOW 流量验证。

## 2. 每类指标

| intent | precision | recall | f1 | support |
|---|---:|---:|---:|---:|
| `APPOINTMENT` | 1.0000 | 1.0000 | 1.0000 | 18 |
| `COMPLAINT` | 1.0000 | 1.0000 | 1.0000 | 393 |
| `COUPON` | 1.0000 | 1.0000 | 1.0000 | 168 |
| `INSURANCE_CLAIM` | 0.8571 | 1.0000 | 0.9231 | 18 |
| `INVOICE` | 1.0000 | 1.0000 | 1.0000 | 393 |
| `LOGISTICS` | 1.0000 | 0.9975 | 0.9987 | 393 |
| `POLICY_CONSULT` | 0.9000 | 1.0000 | 0.9474 | 18 |
| `PROACTIVE_NOTICE` | 1.0000 | 1.0000 | 1.0000 | 18 |
| `REFUND` | 1.0000 | 0.9924 | 0.9962 | 393 |
| `TECH_SUPPORT` | 1.0000 | 0.9975 | 0.9987 | 393 |
| `UNKNOWN` | 1.0000 | 1.0000 | 1.0000 | 18 |

## 3. 混淆矩阵

标签顺序：

```text
APPOINTMENT, COMPLAINT, COUPON, INSURANCE_CLAIM, INVOICE, LOGISTICS, POLICY_CONSULT, PROACTIVE_NOTICE, REFUND, TECH_SUPPORT, UNKNOWN
```

矩阵：

```text
 18   0   0   0   0   0   0   0   0   0   0
  0 393   0   0   0   0   0   0   0   0   0
  0   0 168   0   0   0   0   0   0   0   0
  0   0   0  18   0   0   0   0   0   0   0
  0   0   0   0 393   0   0   0   0   0   0
  0   0   0   1   0 392   0   0   0   0   0
  0   0   0   0   0   0  18   0   0   0   0
  0   0   0   0   0   0   0  18   0   0   0
  0   0   0   1   0   0   2   0 390   0   0
  0   0   0   1   0   0   0   0   0 392   0
  0   0   0   0   0   0   0   0   0   0  18
```

## 4. Stress 集结果

- Stress 集：`data\intent\splits\stress.jsonl`
- Stress accuracy：`0.9000`
- Stress macroF1：`0.8000`
- Stress 错误数：`1`

## 5. 错误样本

- Test 错误数：`5`
- Test + Stress 错误明细已导出到命令指定的 error output 文件。
