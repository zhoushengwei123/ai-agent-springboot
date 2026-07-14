#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
B00 契约冻结阶段 — 验证脚本

校验 6 份契约文档 + 5 个 Mock JSON 是否满足 B00 验收条件：
  1. openapi.yaml 可被 YAML 解析，且为合法 OpenAPI 3.1 结构
  2. 5 个 Mock JSON 可被 JSON 解析
  3. 前端硬约束逐字存在（SSE 7 事件 / 幂等头 / 枚举值 / 阈值）

运行方式（任选其一，在 python-agent/ 目录下执行）：
  conda activate base && python scripts/verify_b00_contracts.py
  D:/anaconda3/python.exe scripts/verify_b00_contracts.py
  python scripts/verify_b00_contracts.py

退出码：0=全部通过；1=有失败项。
"""
from __future__ import annotations

import json
import sys
from pathlib import Path

try:
    import yaml
except ImportError:
    print("ERROR: PyYAML 未安装。请运行: conda install pyyaml", file=sys.stderr)
    sys.exit(1)

# ----------------------------------------------------------------------------
# 路径定位（脚本位于 python-agent/scripts/，契约文档位于 python-agent/docs/）
# PROJECT_ROOT 指向 python-agent/（Python 后端独立根目录）
# ----------------------------------------------------------------------------
PROJECT_ROOT = Path(__file__).resolve().parent.parent
DOCS = PROJECT_ROOT / "docs"

OPENAPI_PATH = DOCS / "api" / "openapi.yaml"
ERROR_CODES_PATH = DOCS / "api" / "error-codes.md"
SSE_EVENTS_PATH = DOCS / "api" / "sse-events.md"
EXAMPLES_DIR = DOCS / "api" / "examples"
EVENT_ENVELOPE_PATH = DOCS / "events" / "event-envelope.md"
TOPICS_PATH = DOCS / "events" / "topics.md"
DATA_CLASSIFICATION_PATH = DOCS / "security" / "data-classification.md"


# ----------------------------------------------------------------------------
# 前端硬约束（逐字对齐前端文档）
# ----------------------------------------------------------------------------
SSE_EVENT_TYPES = ["queued", "running", "token", "tool", "interrupt", "completed", "failed"]
PENDING_ACTION_STATUSES = [
    "PENDING_APPROVAL", "APPROVED", "REJECTED", "EXPIRED", "EXECUTING", "UNKNOWN", "COMPLETED",
]
SCENE_STATUSES = ["DRAFT", "REVIEWING", "PUBLISHED", "RETIRED"]
DATA_SCOPES = ["SELF", "DEPARTMENT", "CITY", "TENANT", "PLATFORM"]
DATA_CLASSIFICATIONS = ["PUBLIC", "INTERNAL", "CONFIDENTIAL", "RESTRICTED", "GOV_INTERNAL"]
TOKEN_THRESHOLDS = [140000000, 170000000, 200000000, 220000000, 240000000]
EXPECTED_EXAMPLE_FILES = [
    "01-login.json",
    "02-create-run-sse.json",
    "03-approval.json",
    "04-upload-task.json",
    "05-scene-publish.json",
]


class Result:
    """单项检查结果。"""

    def __init__(self, name: str, ok: bool, detail: str = "") -> None:
        self.name = name
        self.ok = ok
        self.detail = detail

    def __str__(self) -> str:
        mark = "PASS" if self.ok else "FAIL"
        line = f"[{mark}] {self.name}"
        if self.detail:
            line += f" — {self.detail}"
        return line


def check_file_exists(path: Path, name: str) -> Result:
    ok = path.exists() and path.is_file()
    return Result(name, ok, str(path.relative_to(PROJECT_ROOT)) if ok else f"文件不存在: {path}")


def check_openapi_parses() -> tuple[Result, dict | None]:
    """校验 openapi.yaml 可解析 + 基本结构。"""
    try:
        with OPENAPI_PATH.open(encoding="utf-8") as f:
            spec = yaml.safe_load(f)
    except Exception as e:  # noqa: BLE001
        return Result("openapi.yaml YAML 解析", False, str(e)), None

    # OpenAPI 3.1 基本结构校验
    structural_issues = []
    if spec.get("openapi") != "3.1.0":
        structural_issues.append(f"openapi 版本应为 3.1.0，实际 {spec.get('openapi')}")
    if "paths" not in spec or not isinstance(spec["paths"], dict):
        structural_issues.append("缺少 paths 或非 dict")
    if "components" not in spec or "schemas" not in spec.get("components", {}):
        structural_issues.append("缺少 components.schemas")
    if "securitySchemes" not in spec.get("components", {}):
        structural_issues.append("缺少 components.securitySchemes")

    detail = (
        f"paths={len(spec.get('paths', {}))}, schemas={len(spec.get('components', {}).get('schemas', {}))}, "
        f"tags={len(spec.get('tags', []))}"
    )
    if structural_issues:
        detail += "; 结构问题: " + "; ".join(structural_issues)
    return Result("openapi.yaml 结构校验", not structural_issues, detail), spec


def check_idempotency_header(spec: dict) -> Result:
    """校验 Idempotency-Key 头定义存在（x-idempotency-key）。"""
    params = spec.get("components", {}).get("parameters", {})
    found = any(
        p.get("name", "").lower() == "x-idempotency-key" and p.get("in") == "header"
        for p in params.values()
        if isinstance(p, dict)
    )
    return Result("幂等头 x-idempotency-key 定义", found)


def check_enum_in_schema(spec: dict, schema_name: str, expected_values: list[str]) -> Result:
    """校验某 schema 的 enum 字段包含全部期望值。"""
    schema = spec.get("components", {}).get("schemas", {}).get(schema_name)
    if not schema:
        return Result(f"枚举 {schema_name}", False, f"schema {schema_name} 不存在")
    enum = schema.get("enum")
    if not enum:
        return Result(f"枚举 {schema_name}", False, f"schema {schema_name} 无 enum 字段")
    missing = [v for v in expected_values if v not in enum]
    extra = [v for v in enum if v not in expected_values]
    ok = not missing
    detail = f"enum={enum}"
    if missing:
        detail += f"; 缺失 {missing}"
    if extra:
        detail += f"; 多余 {extra}"
    return Result(f"枚举 {schema_name}", ok, detail)


def check_token_thresholds(spec: dict) -> Result:
    """校验 Token 阈值 1.4亿/1.7亿/2亿/2.2亿/2.4亿 在 openapi 示例中存在。"""
    # 序列化 spec 为文本，搜索阈值数字
    text = json.dumps(spec, ensure_ascii=False)
    missing = []
    for t in TOKEN_THRESHOLDS:
        if str(t) not in text:
            missing.append(t)
    ok = not missing
    detail = "全部阈值存在" if ok else f"缺失阈值: {missing}"
    return Result("Token 阈值 1.4亿/1.7亿/2亿/2.2亿/2.4亿", ok, detail)


def check_sse_events_in_markdown() -> Result:
    """校验 sse-events.md 包含全部 7 类事件类型。"""
    text = SSE_EVENTS_PATH.read_text(encoding="utf-8")
    missing = [e for e in SSE_EVENT_TYPES if f"`{e}`" not in text and f"event: {e}" not in text]
    ok = not missing
    return Result("SSE 7 类事件类型", ok, f"缺失: {missing}" if missing else "queued/running/token/tool/interrupt/completed/failed 齐全")


def check_examples_parse() -> list[Result]:
    """校验 5 个 Mock JSON 可解析 + 文件齐全。"""
    results = []
    for fname in EXPECTED_EXAMPLE_FILES:
        path = EXAMPLES_DIR / fname
        if not path.exists():
            results.append(Result(f"Mock {fname}", False, "文件不存在"))
            continue
        try:
            data = json.loads(path.read_text(encoding="utf-8"))
            step_count = len(data.get("steps", [])) if isinstance(data, dict) else 0
            results.append(Result(f"Mock {fname}", True, f"steps={step_count}"))
        except Exception as e:  # noqa: BLE001
            results.append(Result(f"Mock {fname}", False, f"JSON 解析失败: {e}"))
    return results


def check_error_codes_coverage() -> Result:
    """校验 error-codes.md 覆盖关键错误码。"""
    text = ERROR_CODES_PATH.read_text(encoding="utf-8")
    required_codes = [
        "AUTH_TOKEN_EXPIRED",
        "FORBIDDEN",
        "IDEMPOTENCY_CONFLICT",
        "RUN_THREAD_BUSY",
        "TOOL_APPROVAL_REQUIRED",
        "TOOL_TIMEOUT_UNKNOWN",
        "BUDGET_HARD_LIMIT_EXCEEDED",
        "RATE_LIMITED",
    ]
    missing = [c for c in required_codes if c not in text]
    ok = not missing
    return Result("error-codes.md 关键错误码", ok, f"缺失: {missing}" if missing else "全部关键码存在")


def check_event_envelope_fields() -> Result:
    """校验 event-envelope.md 包含信封全部字段。"""
    text = EVENT_ENVELOPE_PATH.read_text(encoding="utf-8")
    required_fields = [
        "event_id", "event_type", "schema_version", "occurred_at",
        "trace_id", "tenant_id", "partition_key", "producer",
        "data_classification", "payload",
    ]
    missing = [f for f in required_fields if f not in text]
    ok = not missing
    return Result("event-envelope.md 信封字段", ok, f"缺失: {missing}" if missing else "全部 10 字段存在")


def check_topics_count() -> Result:
    """校验 topics.md 包含 10 个 topic。"""
    text = TOPICS_PATH.read_text(encoding="utf-8")
    required_topics = [
        "agent.run.requested.v1",
        "agent.run.events.v1",
        "agent.run.cancelled.v1",
        "memory.extract.requested.v1",
        "rag.document.ingest.requested.v1",
        "rag.document.parsed.v1",
        "rag.chunks.created.v1",
        "rag.index.updated.v1",
        "audit.events.v1",
        "billing.usage.v1",
    ]
    missing = [t for t in required_topics if t not in text]
    ok = not missing
    return Result("topics.md 10 个 Topic", ok, f"缺失: {missing}" if missing else "全部 10 topic 存在")


def check_data_classification_levels() -> Result:
    """校验 data-classification.md 包含 5 级分级。"""
    text = DATA_CLASSIFICATION_PATH.read_text(encoding="utf-8")
    missing = [c for c in DATA_CLASSIFICATIONS if c not in text]
    ok = not missing
    return Result("data-classification.md 5 级分级", ok, f"缺失: {missing}" if missing else "5 级齐全")


def main() -> int:
    print("=" * 72)
    print("B00 契约冻结阶段 — 验证脚本")
    print("=" * 72)
    print(f"项目根目录: {PROJECT_ROOT}")
    print()

    results: list[Result] = []

    # 1. 文件存在性
    for path, name in [
        (OPENAPI_PATH, "openapi.yaml"),
        (ERROR_CODES_PATH, "error-codes.md"),
        (SSE_EVENTS_PATH, "sse-events.md"),
        (EVENT_ENVELOPE_PATH, "event-envelope.md"),
        (TOPICS_PATH, "topics.md"),
        (DATA_CLASSIFICATION_PATH, "data-classification.md"),
    ]:
        results.append(check_file_exists(path, name))

    # 2. openapi.yaml 解析 + 结构
    openapi_result, spec = check_openapi_parses()
    results.append(openapi_result)

    if spec:
        # 3. 幂等头
        results.append(check_idempotency_header(spec))
        # 4. 枚举校验
        results.append(check_enum_in_schema(spec, "PendingActionStatus", PENDING_ACTION_STATUSES))
        results.append(check_enum_in_schema(spec, "SceneStatus", SCENE_STATUSES))
        results.append(check_enum_in_schema(spec, "DataScope", DATA_SCOPES))
        results.append(check_enum_in_schema(spec, "DataClassification", DATA_CLASSIFICATIONS))
        # 5. Token 阈值
        results.append(check_token_thresholds(spec))

    # 6. SSE 7 事件
    results.append(check_sse_events_in_markdown())

    # 7. Mock JSON
    results.extend(check_examples_parse())

    # 8. error-codes 覆盖
    results.append(check_error_codes_coverage())

    # 9. event-envelope 字段
    results.append(check_event_envelope_fields())

    # 10. topics 数量
    results.append(check_topics_count())

    # 11. data-classification 分级
    results.append(check_data_classification_levels())

    # 输出
    print("-" * 72)
    for r in results:
        print(r)
    print("-" * 72)

    passed = sum(1 for r in results if r.ok)
    failed = sum(1 for r in results if not r.ok)
    total = len(results)
    print(f"总计: {passed} 通过 / {failed} 失败 / {total} 项")
    print("=" * 72)

    return 0 if failed == 0 else 1


if __name__ == "__main__":
    sys.exit(main())
