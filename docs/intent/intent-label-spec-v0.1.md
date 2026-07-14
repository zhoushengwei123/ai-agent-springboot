# Intent Label Spec v0.1

## 1. 结论

本轮训练先使用当前 Java `IntentAnalysisService` 已经在线使用的标签空间，不直接采用专项计划里的完整 25 类标签。

原因：

```text
1. 仓库里还没有 WWW2025 / Bitext 原始公开数据。
2. 当前接入目标是已有 customer.intent 模块，生产链路实际识别的是 LOGISTICS / REFUND / COMPLAINT 等 11 类。
3. 先训当前标签空间，可以最快得到一个可运行、可评估、可替换数据源的 baseline。
```

## 2. 标签清单

| intentCode | 中文定义 | 风险默认值 |
|---|---|---|
| `LOGISTICS` | 物流、快递、发货、配送、签收、包裹位置查询 | `NONE` |
| `REFUND` | 退款、退货、换货、售后、质量问题和补偿申请 | `LOW` |
| `INVOICE` | 发票开具、补开、抬头、税号、专票和普票问题 | `NONE` |
| `COUPON` | 优惠券、满减、折扣、补券和活动咨询 | `NONE` |
| `COMPLAINT` | 投诉、举报、监管、12315、曝光、起诉等高风险升级诉求 | `HIGH` |
| `APPOINTMENT` | 预约、改约、取消预约、号源、排班和时间段咨询 | `NONE` |
| `INSURANCE_CLAIM` | 保险保单、理赔、赔案、材料、核保、保费和受益人问题 | `LOW` |
| `TECH_SUPPORT` | 系统报错、登录失败、接口失败、超时、500、404、日志和故障排查 | `LOW` |
| `POLICY_CONSULT` | 政策、材料、办理流程、政务窗口、审批、补贴资格咨询 | `NONE` |
| `PROACTIVE_NOTICE` | 提醒、通知、续费、到期、异常、延迟和缺材料通知 | `NONE` |
| `UNKNOWN` | 不属于当前客服业务范围的闲聊、百科、娱乐或其它 OOS 问题 | `NONE` |

## 3. 混淆判定规则

| 混淆对 | 判定规则 |
|---|---|
| `REFUND` vs `COMPLAINT` | 用户主要在申请退货退款时判 `REFUND`；出现投诉、监管、12315、起诉、曝光等升级动作时判 `COMPLAINT` |
| `LOGISTICS` vs `PROACTIVE_NOTICE` | 主动问快递位置、派送、签收判 `LOGISTICS`；问系统通知、到期提醒、异常提醒判 `PROACTIVE_NOTICE` |
| `INVOICE` vs `POLICY_CONSULT` | 发票抬头、税号、专票普票判 `INVOICE`；材料、资格、审批、补贴判 `POLICY_CONSULT` |
| `TECH_SUPPORT` vs `UNKNOWN` | 系统、接口、登录、报错、日志判 `TECH_SUPPORT`；普通百科、闲聊、生活问题判 `UNKNOWN` |

## 4. 输出协议

```json
{
  "primaryIntent": "REFUND",
  "confidence": 0.91,
  "scores": {
    "REFUND": 0.91,
    "COMPLAINT": 0.12
  },
  "modelVersion": "intent-cls-v0.1",
  "datasetVersion": "ecommerce-intent-seed-v0.1.0"
}
```

## 5. 后续扩展

拿到公开数据或真实客服标注后，再把本标签空间扩展到专项计划里的更细粒度标签，例如 `RETURN_REFUND_POLICY`、`RETURN_REFUND_APPLY`、`LOGISTICS_DELAY`、`HUMAN_AGENT`。
