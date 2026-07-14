# AgentForge Python OCR Docs

本目录只放 Python OCR 服务相关文档，目标是指导实现一个独立的文档视觉解析服务，供 Java Agent 后端通过 HTTP 调用。

## 文档清单

| 文档 | 用途 |
|---|---|
| PYTHON_OCR_SERVICE.md | Python OCR 服务总设计、模型选型、解析流程、部署要求 |
| API_CONTRACT.md | Python OCR 对外接口、请求响应、状态码、错误码 |
| IMPLEMENTATION_ROADMAP.md | Python OCR 分阶段实现计划 |
| TESTING_AND_DEPLOYMENT.md | 测试、性能验收、Docker、部署检查 |

## 固定技术栈

```text
Python 3.11
FastAPI
Uvicorn
Pydantic v2
PaddleOCR 3.7.0
PaddleX 高性能推理插件
PP-OCRv6_medium
PaddleOCR-VL-1.6
PP-DocLayoutV3
PP-StructureV3
PyMuPDF
Docling
OpenCV
pytest
Docker
NVIDIA Container Toolkit
```

## Python 职责

Python 只负责：

```text
下载 MinIO presigned URL 文件
判断 PDF 文本层质量
执行 Docling / PaddleOCR 解析
输出 Markdown
输出 blocks
输出 tables
输出 page metadata
输出 confidence
输出 warnings 和 metrics
必要时把大结果写入 MinIO 并返回 resultUrl
```

Python 不负责：

```text
不做用户鉴权
不做租户权限
不做 chunk
不做 embedding
不写 pgvector
不写 Elasticsearch
不调用 Agent
不调用 GPT / GLM / Qwen
不保存永久业务数据
不直接接收前端上传
```

## 实现顺序

固定顺序：

```text
1. FastAPI 工程骨架、健康检查、配置加载
2. Pydantic 请求响应 Schema
3. HMAC 服务间鉴权
4. sourceUrl 下载、文件类型和大小校验
5. PyMuPDF 文本层检测
6. Docling PDF/DOCX 解析
7. PP-OCRv6_medium 普通 OCR
8. PP-DocLayoutV3 版面分析
9. PaddleOCR-VL-1.6 复杂文档解析
10. PP-StructureV3 表格结构化兜底
11. 同步 / 异步任务接口
12. resultUrl 大结果输出
13. Docker GPU 部署和 pytest 验收
```

## 与 Java 对接固定契约

Python 暴露：

```text
GET  /health
GET  /ready
POST /v1/documents/parse
POST /v1/documents/parse-tasks
GET  /v1/documents/parse-tasks/{taskId}
POST /v1/documents/parse-tasks/{taskId}/cancel
```

Python 必须校验：

```text
X-Service-Name: agentforge-java
X-Request-Timestamp: epoch_millis
X-Request-Signature: hmac_sha256(body + timestamp)
```

Python 返回状态固定为：

```text
QUEUED
RUNNING
COMPLETED
PARTIAL
FAILED
CANCELLED
```

Python 返回结果必须包含：

```text
taskId
status
engine
document.markdown
pages
blocks
tables
warnings
metrics
```

大结果必须返回：

```text
resultStorage=MINIO
resultUrl
resultContentType=application/json
resultSizeBytes
```

## 验收重点

必须能证明：

```text
可复制文字 PDF 走 Docling。
扫描 PDF 能 OCR。
复杂表格 PDF 能输出 tables markdown/html。
DOCX 能输出标题、段落和表格。
低置信度页能返回 PARTIAL 和 warning。
大结果不会直接撑爆 HTTP 响应。
签名错误会被拒绝。
临时文件会清理。
Java 能直接消费返回结果。
```

面试时重点表达：

```text
Python OCR sidecar 解决的是复杂文档视觉解析问题。
Java 主服务保持企业后端边界，负责 Agent、RAG、权限和工程治理。
OCR 输出不是普通字符串，而是带 page、bbox、blockType、confidence 的结构化文档结果。
```
