# Intent Classifier intent-cls-v0.3-bert-gpu Transformer 评估报告

## 1. 结论

- 模型目录：`models/intent/intent-cls-v0.3-bert-gpu`
- Test accuracy：`0.9996`
- Test macroF1：`0.9998`
- OOS recall：`1.0000`
- COMPLAINT recall：`1.0000`

## 2. 每类指标

| intent | precision | recall | f1 | support |
|---|---:|---:|---:|---:|
| `APPOINTMENT` | 1.0000 | 1.0000 | 1.0000 | 18 |
| `COMPLAINT` | 1.0000 | 1.0000 | 1.0000 | 393 |
| `COUPON` | 1.0000 | 1.0000 | 1.0000 | 168 |
| `INSURANCE_CLAIM` | 1.0000 | 1.0000 | 1.0000 | 18 |
| `INVOICE` | 1.0000 | 1.0000 | 1.0000 | 393 |
| `LOGISTICS` | 0.9975 | 1.0000 | 0.9987 | 393 |
| `POLICY_CONSULT` | 1.0000 | 1.0000 | 1.0000 | 18 |
| `PROACTIVE_NOTICE` | 1.0000 | 1.0000 | 1.0000 | 18 |
| `REFUND` | 1.0000 | 1.0000 | 1.0000 | 393 |
| `TECH_SUPPORT` | 1.0000 | 0.9975 | 0.9987 | 393 |
| `UNKNOWN` | 1.0000 | 1.0000 | 1.0000 | 18 |

## 3. Stress 集

- Stress accuracy：`0.9000`
- Stress macroF1：`0.8000`
- Stress errors：`1`

## 4. 错误样本

- Test errors：`1`
- Test + Stress 错误样本见导出的 error JSONL。
