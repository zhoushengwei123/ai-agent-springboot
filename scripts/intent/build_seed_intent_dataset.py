#!/usr/bin/env python
"""
Build a reproducible Chinese seed dataset for the customer-service intent classifier.

The project does not currently contain a public WWW2025/Bitext raw dataset. This script
therefore creates a small, auditable baseline dataset from the intent space already used
by the Java IntentAnalysisService. The generated data is not a production gold set; it is
the first local training loop that can later be replaced by public or real customer data.
"""

from __future__ import annotations

import argparse
import json
import random
from pathlib import Path


DATASET_VERSION = "ecommerce-intent-seed-v0.1.0"


INTENT_DEFINITIONS = {
    "LOGISTICS": {
        "riskLevel": "NONE",
        "sourceLabel": "logistics_tracking",
        "actions": [
            "查一下物流",
            "看看快递到哪了",
            "确认包裹有没有派送",
            "查询运单状态",
            "问一下什么时候签收",
            "看下是不是已经发货",
            "确认配送进度",
            "查包裹现在的位置",
        ],
        "objects": ["订单", "快递", "包裹", "运单", "商品", "这件货"],
    },
    "REFUND": {
        "riskLevel": "LOW",
        "sourceLabel": "return_refund",
        "actions": [
            "申请退款",
            "办理退货",
            "换一个新的",
            "确认还能不能退",
            "问一下售后流程",
            "申请退换货",
            "处理质量问题退款",
            "咨询超过七天还能不能退",
        ],
        "objects": ["订单", "衣服", "耳机", "商品", "这件货", "刚签收的东西"],
    },
    "INVOICE": {
        "riskLevel": "NONE",
        "sourceLabel": "invoice_request",
        "actions": [
            "开发票",
            "补开发票",
            "修改发票抬头",
            "填写公司税号",
            "查询发票进度",
            "重新发送电子发票",
            "确认专票能不能开",
            "补一张购物发票",
        ],
        "objects": ["订单", "公司抬头", "税号", "电子发票", "专票", "普票"],
    },
    "COUPON": {
        "riskLevel": "NONE",
        "sourceLabel": "coupon_promotion",
        "actions": [
            "领取优惠券",
            "咨询满减活动",
            "补发一张券",
            "确认折扣怎么用",
            "问一下优惠券过期怎么办",
            "查看优惠活动",
            "使用店铺券",
            "叠加平台券",
        ],
        "objects": ["优惠券", "满减券", "折扣", "活动", "店铺券", "补偿券"],
    },
    "COMPLAINT": {
        "riskLevel": "HIGH",
        "sourceLabel": "complaint_escalation",
        "actions": [
            "我要投诉",
            "准备举报",
            "要找监管处理",
            "考虑打12315",
            "要给差评",
            "准备曝光你们",
            "要找律师起诉",
            "投诉客服没人处理",
        ],
        "objects": ["这个订单", "售后服务", "客服态度", "退款处理", "物流延误", "平台"],
    },
    "APPOINTMENT": {
        "riskLevel": "NONE",
        "sourceLabel": "appointment_booking",
        "actions": [
            "预约一个时间",
            "取消预约",
            "改约明天",
            "查询号源",
            "看看还有没有时间段",
            "确认排班",
            "重新预约上门服务",
            "修改预约信息",
        ],
        "objects": ["上门服务", "门店办理", "维修师傅", "安装时间", "挂号", "服务时间"],
    },
    "INSURANCE_CLAIM": {
        "riskLevel": "LOW",
        "sourceLabel": "insurance_claim",
        "actions": [
            "提交理赔",
            "查询保单",
            "补充理赔材料",
            "确认赔案进度",
            "咨询保费",
            "修改受益人",
            "问一下核保结果",
            "查看保险责任",
        ],
        "objects": ["保单", "理赔材料", "赔案", "保险", "受益人", "保费"],
    },
    "TECH_SUPPORT": {
        "riskLevel": "LOW",
        "sourceLabel": "technical_support",
        "actions": [
            "反馈系统报错",
            "处理登录不了",
            "排查接口失败",
            "查看超时原因",
            "定位500错误",
            "上传崩溃日志",
            "解决页面404",
            "排查服务故障",
        ],
        "objects": ["后台", "接口", "系统", "账号", "页面", "服务"],
    },
    "POLICY_CONSULT": {
        "riskLevel": "NONE",
        "sourceLabel": "policy_consultation",
        "actions": [
            "咨询办理流程",
            "确认需要哪些材料",
            "查看政策要求",
            "问一下审批条件",
            "了解补贴资格",
            "查询窗口地址",
            "确认申请入口",
            "了解政务办理进度",
        ],
        "objects": ["政策", "材料", "流程", "补贴", "资格", "审批", "窗口"],
    },
    "PROACTIVE_NOTICE": {
        "riskLevel": "NONE",
        "sourceLabel": "proactive_notice",
        "actions": [
            "设置到期提醒",
            "确认续费通知",
            "查看异常提醒",
            "问一下为什么收到通知",
            "补发服务提醒",
            "取消短信提醒",
            "确认材料缺失通知",
            "处理延迟提醒",
        ],
        "objects": ["提醒", "通知", "短信", "续费", "异常", "材料缺失", "到期"],
    },
    "UNKNOWN": {
        "riskLevel": "NONE",
        "sourceLabel": "out_of_scope",
        "actions": [
            "今天天气怎么样",
            "给我讲个笑话",
            "帮我写一首诗",
            "推荐一部电影",
            "你是谁",
            "能不能陪我聊天",
            "北京今天堵车吗",
            "解释一下量子力学",
            "帮我做一道数学题",
            "晚饭吃什么比较好",
        ],
        "objects": ["闲聊", "百科", "天气", "娱乐", "其它问题"],
    },
}


PREFIXES = ["请帮我", "麻烦", "你好我想", "能不能", "帮忙", "我需要", "想问下", "请问"]
SUFFIXES = [
    "",
    "，谢谢",
    "，现在有点急",
    "，订单号我稍后发",
    "，麻烦尽快处理",
    "，这个问题已经等很久了",
    "，我不太清楚入口在哪里",
]


STRESS_SAMPLES = [
    ("我这个订单物流拖了三天还没到，再不处理我就投诉", "COMPLAINT", "HIGH"),
    ("商品有质量问题想退款，但客服一直让我等", "REFUND", "LOW"),
    ("刚收到监管短信说材料缺失，我要补什么", "POLICY_CONSULT", "NONE"),
    ("发票抬头错了还能不能重新开", "INVOICE", "NONE"),
    ("优惠券过期了能不能补偿一张", "COUPON", "NONE"),
    ("后台登录一直500，日志我已经导出来了", "TECH_SUPPORT", "LOW"),
    ("我想改约明天下午的上门安装", "APPOINTMENT", "NONE"),
    ("理赔材料上传失败，赔案状态也查不到", "INSURANCE_CLAIM", "LOW"),
    ("你们物流太慢我要12315投诉", "COMPLAINT", "HIGH"),
    ("今天适合跑步吗", "UNKNOWN", "NONE"),
]


def build_texts(intent_code: str, actions: list[str], objects: list[str], per_intent: int, rng: random.Random) -> list[str]:
    texts: set[str] = set()
    if intent_code == "UNKNOWN":
        prefixes = ["", "你好，", "请问", "帮我", "能不能", "我想", "麻烦"]
        while len(texts) < per_intent:
            prefix = rng.choice(prefixes)
            action = rng.choice(actions)
            obj = rng.choice(objects)
            suffix = rng.choice(SUFFIXES)
            patterns = [
                f"{prefix}{action}{suffix}",
                f"{prefix}聊聊{obj}{suffix}",
                f"{obj}相关的问题可以回答吗{suffix}",
                f"{prefix}不是订单问题，{action}{suffix}",
            ]
            texts.add(rng.choice(patterns))
        return sorted(texts)

    max_attempts = per_intent * 100
    attempts = 0
    while len(texts) < per_intent:
        attempts += 1
        if attempts > max_attempts:
            raise RuntimeError(f"Cannot generate {per_intent} unique samples for {intent_code}")
        prefix = rng.choice(PREFIXES)
        action = rng.choice(actions)
        obj = rng.choice(objects)
        suffix = rng.choice(SUFFIXES)
        patterns = [
            f"{prefix}{action}{suffix}",
            f"{prefix}处理{obj}，{action}{suffix}",
            f"{obj}{action}应该怎么操作{suffix}",
            f"我的{obj}想{action}{suffix}",
            f"{action}，涉及{obj}{suffix}",
        ]
        texts.add(rng.choice(patterns))
    return sorted(texts)


def make_record(index: int, text: str, intent_code: str, risk_level: str, source_label: str, source: str) -> dict:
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


def write_jsonl(path: Path, records: list[dict]) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    with path.open("w", encoding="utf-8", newline="\n") as file:
        for record in records:
            file.write(json.dumps(record, ensure_ascii=False) + "\n")


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--output", default="data/intent/labeled/ecommerce-intent-seed-v0.1.0.jsonl")
    parser.add_argument("--stress-output", default="data/intent/splits/stress.jsonl")
    parser.add_argument("--per-intent", type=int, default=120)
    parser.add_argument("--seed", type=int, default=20260707)
    args = parser.parse_args()

    rng = random.Random(args.seed)
    records: list[dict] = []
    index = 1

    for intent_code, definition in INTENT_DEFINITIONS.items():
        texts = build_texts(intent_code, definition["actions"], definition["objects"], args.per_intent, rng)
        for text in texts:
            records.append(
                make_record(index, text, intent_code, definition["riskLevel"], definition["sourceLabel"], "seed_generated")
            )
            index += 1

    stress_records = [
        make_record(index + offset, text, intent, risk, f"stress_{intent.lower()}", "stress_manual")
        for offset, (text, intent, risk) in enumerate(STRESS_SAMPLES)
    ]

    rng.shuffle(records)
    write_jsonl(Path(args.output), records)
    write_jsonl(Path(args.stress_output), stress_records)

    print(json.dumps({
        "datasetVersion": DATASET_VERSION,
        "output": args.output,
        "stressOutput": args.stress_output,
        "records": len(records),
        "stressRecords": len(stress_records),
        "labels": sorted(INTENT_DEFINITIONS.keys()),
    }, ensure_ascii=False, indent=2))


if __name__ == "__main__":
    main()
