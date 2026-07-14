# AgentForge Python OCR Service

## 1. 服务定位

AgentForge Python OCR Service 是 AgentForge 的文档视觉解析 sidecar，专门负责 OCR、复杂 PDF/DOCX 解析、版面分析、表格结构化和统一解析结果输出。

服务边界固定：

```text
Java 主服务：业务编排、权限、租户、Agent、RAG、chunk、embedding、检索、监控。
Python OCR 服务：文档下载、文本层判断、OCR、版面分析、表格结构化、解析结果输出。
```

Python 服务只接受 Java 主服务通过内网 HTTP 调用，不直接接收公网用户请求。

## 2. 技术栈定版

固定技术栈：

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

固定服务名：

```text
agentforge-ocr-service
```

固定端口：

```text
8090
```

## 3. 职责边界

Python 服务只做：

```text
下载 Java 提供的 MinIO presigned GET URL 文件
校验文件类型、大小、页数
判断 PDF 文本层质量
执行 Docling / PaddleOCR / PaddleOCR-VL / PP-Structure 解析
生成 Markdown、blocks、tables、pages、confidence、warnings、metrics
必要时将大结果写入 MinIO
解析完成后清理临时文件
```

Python 服务不做：

```text
不做用户鉴权
不做租户权限判断
不做业务状态流转
不做 chunk
不做 embedding
不写 pgvector
不写 Elasticsearch
不调用 Agent
不调用 GPT / GLM / Qwen
不保存永久业务数据
不接受用户直接上传文件
```

安全边界：

```text
Python 只信任 Java 侧请求来源，不信任 sourceUrl 内容本身。
sourceUrl 只能用于下载原文件，不能写入日志明文。
Python 临时目录按 taskId 隔离，任务结束后必须清理。
模型缓存目录只用于模型文件，不存业务文件。
正式对接只允许 resultStorage=MINIO。
共享结果目录只能用于本地调试，不进入 Java 集成契约。
Java 调用必须携带 X-Service-Name、X-Request-Timestamp、X-Request-Signature。
Python 必须校验 timestamp 和 HMAC 签名，签名错误返回 401。
```

## 4. 接口模式

第一版同时支持同步接口和异步任务接口。

默认推荐：

```text
小文件 / 少页文档：同步接口
大文件 / 扫描 PDF / 复杂版面：异步任务接口
```

同步接口用于快速集成，但不得依赖它处理所有大文件。超过以下任一条件时，Java 必须走异步任务：

```text
文件大小 > 30MB
页数 > 50
parseMode = VL_STRUCTURE
预估解析时间 > 120 秒
```

## 5. API 设计

### 5.1 健康检查

```text
GET /health
```

响应：

```json
{
  "status": "UP",
  "service": "agentforge-ocr-service",
  "paddleocrVersion": "3.7.0",
  "modelsReady": true,
  "device": "gpu"
}
```

### 5.2 模型就绪检查

```text
GET /ready
```

响应：

```json
{
  "ready": true,
  "loadedModels": [
    "PP-OCRv6_medium",
    "PaddleOCR-VL-1.6",
    "PP-DocLayoutV3",
    "PP-StructureV3"
  ]
}
```

### 5.3 同步解析

```text
POST /v1/documents/parse
Content-Type: application/json
```

同步接口直接返回解析结果。该接口只适合小文件和短任务。

### 5.4 创建异步解析任务

```text
POST /v1/documents/parse-tasks
Content-Type: application/json
```

响应：

```json
{
  "taskId": "task_10001",
  "status": "QUEUED",
  "pollUrl": "/v1/documents/parse-tasks/task_10001"
}
```

### 5.5 查询异步解析任务

```text
GET /v1/documents/parse-tasks/{taskId}
```

状态固定支持：

```text
QUEUED
RUNNING
COMPLETED
PARTIAL
FAILED
CANCELLED
```

### 5.6 取消异步解析任务

```text
POST /v1/documents/parse-tasks/{taskId}/cancel
```

取消规则：

```text
QUEUED 任务必须可取消。
RUNNING 任务尽力取消，当前模型推理不可中断时，在当前页结束后停止。
已 COMPLETED / PARTIAL / FAILED 的任务不可取消。
```

## 6. 请求 Schema

同步和异步接口使用同一请求结构：

```json
{
  "taskId": "task_10001",
  "tenantId": "tenant_demo",
  "documentId": "doc_10001",
  "documentVersionId": "ver_10001",
  "filename": "售后政策.pdf",
  "mimeType": "application/pdf",
  "sourceUrl": "https://minio-presigned-url",
  "parseMode": "AUTO",
  "pageRange": {
    "from": 1,
    "to": 200
  },
  "options": {
    "returnMarkdown": true,
    "returnBlocks": true,
    "returnTables": true,
    "returnPageImages": false,
    "preferResultUrl": true
  }
}
```

字段约束：

| 字段 | 必填 | 说明 |
|---|---|---|
| taskId | 是 | Java 侧解析任务 ID，必须全局唯一 |
| tenantId | 是 | 仅用于日志、隔离临时目录和回传，不做权限判断 |
| documentId | 是 | Java 文档 ID |
| documentVersionId | 是 | Java 文档版本 ID |
| filename | 是 | 原始文件名 |
| mimeType | 是 | Java 侧识别的 MIME 类型 |
| sourceUrl | 是 | MinIO presigned GET URL |
| parseMode | 是 | AUTO / TEXT_ONLY / OCR_ONLY / VL_STRUCTURE |
| pageRange | 否 | 1-based 页码范围 |
| options | 是 | 返回内容控制 |

`parseMode` 固定支持：

```text
AUTO：自动判断文本层和版面复杂度。
TEXT_ONLY：只走文本层 / Docling，不做 OCR。
OCR_ONLY：强制 OCR，不信任文本层。
VL_STRUCTURE：强制复杂结构化解析，适合表格、图表、公式、印章和混排文档。
```

## 7. 响应 Schema

### 7.1 内联结果响应

```json
{
  "taskId": "task_10001",
  "status": "COMPLETED",
  "engine": "PADDLEOCR_VL",
  "textLayer": {
    "detected": false,
    "qualityScore": 0.18
  },
  "document": {
    "title": "售后政策",
    "pageCount": 12,
    "language": "zh",
    "markdown": "# 售后政策\n\n..."
  },
  "pages": [
    {
      "pageNo": 1,
      "width": 2480,
      "height": 3508,
      "rotation": 0,
      "ocrConfidence": 0.93
    }
  ],
  "blocks": [
    {
      "id": "b_1",
      "pageNo": 1,
      "type": "title",
      "text": "退款政策",
      "markdown": "## 退款政策",
      "bbox": [120, 80, 960, 140],
      "confidence": 0.96,
      "readingOrder": 1,
      "lowConfidence": false
    }
  ],
  "tables": [
    {
      "id": "t_1",
      "pageNo": 3,
      "bbox": [80, 300, 2100, 1200],
      "markdown": "| 条件 | 处理方式 |\n|---|---|",
      "html": "<table>...</table>",
      "confidence": 0.91,
      "lowConfidence": false
    }
  ],
  "warnings": [],
  "metrics": {
    "downloadMs": 320,
    "inspectMs": 180,
    "parseMs": 8200,
    "totalMs": 8700
  }
}
```

### 7.2 大结果响应

当响应体预估超过 `OCR_MAX_RESPONSE_MB`，Python 不直接返回完整结果，必须返回 `resultUrl`。

```json
{
  "taskId": "task_10001",
  "status": "COMPLETED",
  "engine": "MIXED",
  "resultStorage": "MINIO",
  "resultUrl": "https://minio-presigned-result-url",
  "resultContentType": "application/json",
  "resultSizeBytes": 18432000,
  "warnings": [],
  "metrics": {
    "downloadMs": 520,
    "inspectMs": 260,
    "parseMs": 132000,
    "totalMs": 132780
  }
}
```

Java 侧必须同时支持内联结果和 `resultUrl` 结果。

### 7.3 部分成功响应

```json
{
  "taskId": "task_10001",
  "status": "PARTIAL",
  "engine": "PADDLEOCR_VL",
  "textLayer": {
    "detected": false,
    "qualityScore": 0.18
  },
  "document": {
    "title": "售后政策",
    "pageCount": 12,
    "language": "zh",
    "markdown": "# 售后政策\n\n..."
  },
  "pages": [],
  "blocks": [],
  "tables": [],
  "warnings": [
    {
      "pageNo": 7,
      "code": "LOW_OCR_CONFIDENCE",
      "message": "Page OCR confidence below threshold",
      "confidence": 0.62
    }
  ],
  "metrics": {
    "downloadMs": 320,
    "inspectMs": 180,
    "parseMs": 8200,
    "totalMs": 8700
  }
}
```

### 7.4 失败响应

```json
{
  "taskId": "task_10001",
  "status": "FAILED",
  "error": {
    "code": "UNSUPPORTED_FILE_TYPE",
    "message": "Unsupported mimeType: application/zip"
  },
  "metrics": {
    "totalMs": 120
  }
}
```

## 8. 文档解析流程

### 8.1 PDF 解析流程

固定流程：

```text
1. 校验请求参数
2. 校验 sourceUrl 协议、大小、下载超时
3. 下载文件到 task 临时目录
4. 用文件头和 MIME 双重判断文件类型
5. 用 PyMuPDF 打开 PDF
6. 校验页数和 pageRange
7. 抽样检查文本层质量
8. 根据 parseMode 和文本层质量选择主引擎
9. 按页解析，并记录 page-level warnings
10. 合并 readingOrder
11. 生成 Markdown、blocks、tables、pages、confidence
12. 根据结果大小选择内联返回或 resultUrl
13. 清理临时文件
```

文本层质量规则：

```text
平均每页可抽取字符数 >= 120
图片面积占比 < 60%
乱码比例 < 10%
文本块顺序基本连续
```

满足文本层质量：

```text
engine = DOCLING_TEXT
```

不满足文本层质量：

```text
engine = PADDLEOCR_VL 或 MIXED
```

### 8.2 DOCX 解析流程

固定流程：

```text
1. 使用 Docling 解析 DOCX
2. 提取标题、段落、列表、表格
3. 抽出内嵌图片
4. 内嵌图片走 PP-OCRv6_medium
5. 合并成 Markdown + blocks + tables
```

### 8.3 图片解析流程

固定流程：

```text
普通文字图片：PP-OCRv6_medium
文档截图：PP-DocLayoutV3 + PP-OCRv6_medium
复杂版面截图：PP-DocLayoutV3 + PaddleOCR-VL-1.6
表格截图：PaddleOCR-VL-1.6 + PP-StructureV3
```

## 9. 模型执行策略

固定模型：

```text
通用 OCR：PP-OCRv6_medium
复杂文档解析：PaddleOCR-VL-1.6
版面分析：PP-DocLayoutV3
结构化表格兜底：PP-StructureV3
文本层结构化：Docling
```

使用规则：

| 场景 | 主引擎 | 补充/兜底 |
|---|---|---|
| 可复制文字 PDF | Docling | Docling 失败后切 PaddleOCR-VL |
| DOCX | Docling | 内嵌图片走 PP-OCRv6_medium |
| 普通扫描文字 | PP-OCRv6_medium | 低置信度页切 PaddleOCR-VL |
| 图片型 PDF | PaddleOCR-VL-1.6 | 普通文字区可用 PP-OCRv6_medium |
| 复杂表格 | PaddleOCR-VL-1.6 | PP-StructureV3 结构化兜底 |
| 图文混排 | PP-DocLayoutV3 + PaddleOCR-VL-1.6 | PP-OCRv6_medium 补普通文字 |
| 公式/图表/印章 | PaddleOCR-VL-1.6 | 不做 LLM 二次解释 |

不使用 Qwen3.5 多模态作为 OCR 正式链路。

执行约束：

```text
同一页只允许一个主引擎。
补充引擎只能处理主引擎低置信度区域或特定结构区域。
不得对全部页面无条件重复跑多个大模型。
每页必须记录最终 sourceEngine。
最终文档 engine 可以是 MIXED。
```

## 10. 置信度与降级规则

固定阈值：

```text
页面 OCR 置信度 >= 0.80：正常输出。
页面 OCR 置信度 0.65 ~ 0.80：输出 PARTIAL warning。
页面 OCR 置信度 < 0.65：该页 blocks 标记 lowConfidence=true，warning 必须返回。
表格置信度 < 0.75：表格保留，但 warning 标记 TABLE_LOW_CONFIDENCE。
```

失败降级：

```text
Docling 失败：自动切换 PaddleOCR-VL-1.6。
PaddleOCR-VL-1.6 单页失败：尝试 PP-OCRv6_medium 输出该页纯文本。
PP-OCRv6_medium 单页失败：该页失败并返回 warning。
单页失败：整体返回 PARTIAL。
全部页面失败：整体返回 FAILED。
```

Java 侧处理约定：

```text
COMPLETED：正常 chunk 和入库。
PARTIAL：允许入库，Java 必须在 chunk metadata 中设置 lowConfidence=true。
FAILED：Java 将 knowledge_ingest_task 标记 FAILED，不进入 RAG。
CANCELLED：Java 将任务标记为取消，不进入 RAG。
```

## 11. 安全与下载规则

服务间鉴权规则：

```text
Header: X-Service-Name: agentforge-java
Header: X-Request-Timestamp: epoch_millis
Header: X-Request-Signature: hmac_sha256(body + timestamp)
timestamp 允许偏差最大 5 分钟。
签名密钥来自 OCR_SERVICE_SECRET。
签名 body 必须使用原始 JSON 请求体字节。
签名错误返回 401 INVALID_SIGNATURE。
timestamp 过期返回 401 REQUEST_TIMESTAMP_EXPIRED。
缺少必要 Header 返回 401 MISSING_SERVICE_AUTH。
/health 和 /ready 可以不校验签名，但解析接口必须校验。
```

sourceUrl 下载规则：

```text
只允许 http / https。
禁止 file://、ftp://、data: 等协议。
禁止下载到非 task 临时目录。
必须校验 Content-Length。
下载过程必须流式写入并限制最大字节数。
下载超时必须中断。
sourceUrl 不允许写入普通日志。
```

文件校验规则：

```text
mimeType 只作为初筛，最终以文件头和解析器打开结果为准。
PDF 必须能被 PyMuPDF 打开。
DOCX 必须能被 Docling 打开。
图片必须能被 OpenCV 解码。
文件大小超过 OCR_MAX_FILE_MB 直接拒绝。
页数超过 OCR_MAX_PAGES 直接拒绝。
pageRange 超出实际页数直接拒绝。
```

临时文件规则：

```text
每个 taskId 使用独立临时目录。
任务完成、失败、取消、超时后必须清理临时目录。
清理失败必须记录 warning 日志，不影响业务响应。
```

## 12. 资源限制与并发

第一版资源策略：

```text
并发解析任务数：2
单任务最大页数：200
单文件最大大小：100MB
同步接口最大建议页数：50
同步接口最大建议文件：30MB
单任务解析超时：600 秒
单文件下载超时：60 秒
```

GPU 规则：

```text
OCR_DEVICE=gpu：正式环境默认配置。
OCR_DEVICE=cpu：只允许开发、调试和小文件验证。
模型启动时预加载，/ready 必须反映模型是否加载完成。
GPU 显存不足时返回 MODEL_INFERENCE_FAILED 或 MODEL_NOT_READY，不允许进程静默退出。
```

队列规则：

```text
超过并发限制的异步任务进入 QUEUED。
队列长度超过 OCR_MAX_QUEUE_SIZE 返回 429。
同步接口超过并发限制时返回 429。
```

## 13. 环境变量

固定环境变量：

```text
OCR_HOST=0.0.0.0
OCR_PORT=8090
OCR_DEVICE=gpu
OCR_MAX_PAGES=200
OCR_MAX_FILE_MB=100
OCR_MAX_RESPONSE_MB=10
OCR_MAX_QUEUE_SIZE=20
OCR_MAX_CONCURRENT_TASKS=2
OCR_DOWNLOAD_TIMEOUT_SECONDS=60
OCR_PARSE_TIMEOUT_SECONDS=600
OCR_MODEL_CACHE_DIR=/models
OCR_OUTPUT_DIR=/tmp/agentforge-ocr
OCR_RESULT_STORAGE=minio
OCR_SERVICE_SECRET=change-me
OCR_ENABLE_DOCLING=true
OCR_ENABLE_PADDLEOCR_VL=true
OCR_ENABLE_PP_STRUCTURE=true
```

## 14. Docker 部署

必须提供 GPU 版 Dockerfile。

容器要求：

```text
暴露 8090 端口
启动后 /health 返回 UP
模型加载完成后 /ready 返回 ready=true
模型缓存目录挂载到 /models
临时目录挂载到 /tmp/agentforge-ocr
支持 NVIDIA Container Toolkit
容器停止时尽量清理未完成任务临时目录
```

Docker Compose 服务名：

```text
agentforge-ocr-service
```

Java 内网调用地址：

```text
http://agentforge-ocr-service:8090
```

推荐健康检查：

```text
GET http://agentforge-ocr-service:8090/health
GET http://agentforge-ocr-service:8090/ready
```

## 15. 错误码设计

固定错误码：

| code | HTTP | 说明 |
|---|---:|---|
| INVALID_REQUEST | 400 | 请求参数非法 |
| MISSING_SERVICE_AUTH | 401 | 缺少服务间鉴权 Header |
| INVALID_SIGNATURE | 401 | 服务间签名错误 |
| REQUEST_TIMESTAMP_EXPIRED | 401 | 请求时间戳过期 |
| INVALID_PAGE_RANGE | 400 | pageRange 非法 |
| UNSUPPORTED_FILE_TYPE | 400 | 不支持的文件类型 |
| FILE_TOO_LARGE | 413 | 文件超过限制 |
| PAGE_LIMIT_EXCEEDED | 400 | 页数超过限制 |
| DOWNLOAD_FAILED | 502 | sourceUrl 下载失败 |
| DOWNLOAD_TIMEOUT | 504 | sourceUrl 下载超时 |
| PDF_OPEN_FAILED | 422 | PDF 打开失败 |
| DOCX_OPEN_FAILED | 422 | DOCX 打开失败 |
| IMAGE_OPEN_FAILED | 422 | 图片打开失败 |
| DOCLING_FAILED | 500 | Docling 解析失败 |
| OCR_FAILED | 500 | OCR 失败 |
| MODEL_NOT_READY | 503 | 模型未加载完成 |
| MODEL_LOAD_FAILED | 503 | 模型加载失败 |
| MODEL_INFERENCE_FAILED | 500 | 模型推理失败 |
| RESULT_TOO_LARGE | 413 | 结果过大且无法写入结果存储 |
| TEMP_STORAGE_FULL | 507 | 临时目录空间不足 |
| QUEUE_FULL | 429 | 队列已满 |
| PARSE_TIMEOUT | 504 | 解析超时 |
| TASK_NOT_FOUND | 404 | 异步任务不存在或服务重启后内存任务丢失 |
| CANCELLED | 499 | 任务被取消 |
| INTERNAL_ERROR | 500 | 未知错误 |

错误响应格式：

```json
{
  "taskId": "task_10001",
  "status": "FAILED",
  "error": {
    "code": "DOWNLOAD_FAILED",
    "message": "Failed to download sourceUrl"
  }
}
```

## 16. 项目目录结构

项目名：

```text
agentforge-ocr-service
```

目录结构：

```text
agentforge-ocr-service/
  app/
    main.py
    api/
      routes.py
      task_routes.py
    core/
      config.py
      logging.py
      errors.py
      concurrency.py
    schemas/
      parse_request.py
      parse_response.py
      task_status.py
    storage/
      downloader.py
      result_writer.py
      temp_files.py
    inspectors/
      pdf_text_layer_inspector.py
      file_type_detector.py
    parsers/
      docling_parser.py
      pdf_page_renderer.py
    pipelines/
      parse_pipeline.py
      pp_ocr_v6_pipeline.py
      paddleocr_vl_pipeline.py
      pp_structure_v3_pipeline.py
      layout_pipeline.py
    postprocess/
      markdown_builder.py
      reading_order.py
      table_normalizer.py
      confidence.py
    workers/
      task_queue.py
      task_runner.py
    tests/
      test_pdf_text_layer.py
      test_response_schema.py
      test_confidence_rules.py
      test_error_codes.py
      test_download_limits.py
      test_task_queue.py
      test_temp_cleanup.py
  Dockerfile
  requirements.txt
  README.md
```

## 17. 测试要求

Python 服务测试：

```text
pytest
JSON schema 测试
PDF 文本层判断测试
parseMode 路由测试
置信度规则测试
低置信度 PARTIAL 测试
不支持文件类型测试
sourceUrl 下载失败测试
presigned URL 过期测试
文件大小限制测试
超页数测试
pageRange 非法测试
结果过大 resultUrl 测试
异步任务 QUEUED / RUNNING / COMPLETED / FAILED 测试
取消任务测试
临时文件清理测试
模型未就绪测试
队列满 429 测试
```

验收样例：

```text
1. 可复制文字 PDF：走 DOCLING_TEXT，输出标题层级 Markdown。
2. 扫描 PDF：走 PADDLEOCR_VL 或 PP_OCR_V6，输出页面文字。
3. 带复杂表格 PDF：输出 tables markdown/html。
4. 带印章/图片/图表 PDF：输出 blocks，不能整页文本乱序。
5. Word DOCX：输出标题、段落、表格。
6. 图片截图：PP-OCRv6_medium 识别文字。
7. 低清晰度扫描件：返回 PARTIAL 和 LOW_OCR_CONFIDENCE warning。
8. 大文档：返回 resultUrl，不直接撑大 HTTP 响应。
```

性能验收：

```text
10 页普通 PDF：60 秒内完成。
50 页扫描 PDF：10 分钟内完成。
单文件最大 100MB。
单任务最大 200 页。
并发任务第一版限制为 2。
异步任务查询接口 P95 < 200ms。
```

## 18. 与 Java 集成说明

集成流程：

```text
1. Java 接收 MultipartFile
2. Java 保存原文件到 MinIO
3. Java 创建 knowledge_ingest_task
4. Java 生成 MinIO presigned GET URL
5. Java 判断同步或异步解析
6. Java 调用 Python OCR 服务
7. Python 下载文件并解析
8. Python 返回内联结果或 resultUrl
9. Java 保存解析结果
10. Java chunk
11. Java embedding
12. Java 写 pgvector
13. Java 同步 Elasticsearch
```

Java 调用超时：

```text
同步接口 connectTimeout：5 秒
同步接口 readTimeout：10 分钟
异步创建任务 connectTimeout：5 秒
异步创建任务 readTimeout：30 秒
异步轮询间隔：2 ~ 5 秒
```

Java 入库 metadata 必须包含：

```json
{
  "tenantId": "tenant_demo",
  "knowledgeBaseId": "kb_10001",
  "documentId": "doc_10001",
  "documentVersionId": "ver_10001",
  "pageNo": 3,
  "sectionTitle": "退款政策",
  "blockType": "table",
  "ocrConfidence": 0.91,
  "lowConfidence": false,
  "sourceEngine": "PADDLEOCR_VL",
  "bbox": [80, 300, 2100, 1200]
}
```

Java 侧必须处理：

```text
COMPLETED：正常入库。
PARTIAL：允许入库，但低置信度内容必须带 lowConfidence=true。
FAILED：任务失败，不进入 RAG。
CANCELLED：任务取消，不进入 RAG。
resultUrl：先下载解析结果，再进入保存和 chunk。
```

## 19. 日志与监控

日志必须包含：

```text
taskId
tenantId
documentId
documentVersionId
filename
mimeType
pageCount
parseMode
engine
status
errorCode
totalMs
```

日志禁止包含：

```text
sourceUrl 明文
完整文档正文
完整 Markdown
用户敏感原文大段内容
```

监控指标：

```text
任务总数
COMPLETED / PARTIAL / FAILED / CANCELLED 数量
平均解析耗时
P95 解析耗时
队列长度
GPU 可用状态
模型加载状态
下载失败数
解析超时数
低置信度页数
```

## 20. 面试讲法

推荐表达：

```text
我把文档解析从 Java 主系统中拆成 Python OCR sidecar。Java 负责业务编排、权限、RAG、Agent 和检索，Python 负责复杂文档视觉解析。

普通 PDF/DOCX 优先用 Docling 做结构化解析；扫描件和图片型 PDF 使用 PaddleOCR 系列模型；复杂表格、公式、图表、印章和混合版面使用 PaddleOCR-VL，并结合 PP-DocLayoutV3 和 PP-StructureV3 输出 Markdown/JSON。

OCR 结果不会直接当纯文本入库，而是带 page、bbox、blockType、confidence、readingOrder、documentVersion 等 metadata，再进入 chunk、pgvector 和 Elasticsearch。这样后续 RAG 可以追溯页码、解释命中来源，也能过滤低置信度内容。

工程上我会把大文件和扫描件走异步任务，限制并发和结果大小；大结果写回结果存储，Java 再拉取入库，避免 HTTP 长连接和响应体过大导致不稳定。
```

可回答的面试题：

```text
为什么 Java 不直接做 OCR
为什么拆 Python sidecar
同步解析和异步解析怎么取舍
复杂 PDF 怎么处理
扫描件为什么需要 OCR
OCR 低置信度怎么处理
表格内容怎么进入 RAG
为什么 OCR 结果要保留 bbox 和 page metadata
OCR 服务失败时 Java 怎么降级
为什么要限制 OCR 并发
大文档为什么不直接通过 HTTP 返回完整结果
Docling、PP-OCRv6、PaddleOCR-VL、PP-StructureV3 分别负责什么
```

## 21. Python / Java 对接校验清单

Python 侧实现完成前，必须逐项检查：

```text
1. 解析接口必须校验 X-Service-Name、X-Request-Timestamp、X-Request-Signature。
2. /health 和 /ready 可以不校验签名，但不能暴露敏感配置。
3. sourceUrl 只允许 http / https，不允许 file://、ftp://、data:。
4. 下载文件必须校验 Content-Length，并在流式下载时限制最大字节数。
5. 临时目录必须按 taskId 隔离，任务结束后清理。
6. parseMode=AUTO 时必须先判断文本层质量。
7. TEXT_ONLY 不调用 OCR 模型。
8. OCR_ONLY 不信任 PDF 文本层。
9. VL_STRUCTURE 必须走复杂文档解析策略，默认建议异步。
10. 每页输出 pageNo、width、height、rotation、ocrConfidence。
11. 每个 block 输出 type、text、markdown、bbox、confidence、readingOrder。
12. 每个 table 输出 markdown、html、bbox、confidence。
13. 低置信度页必须返回 warning，不能静默当作正常文本。
14. 大结果必须写入 MinIO 并返回 resultUrl，不直接撑大 HTTP 响应。
15. 错误响应必须包含 taskId、status=FAILED、error.code、error.message。
```

与 Java 联调必须通过：

```text
Java 生成 presigned URL -> Python 能下载。
Java 签名请求 -> Python 能验签。
Python 返回 COMPLETED -> Java 能保存、chunk、embedding、索引。
Python 返回 PARTIAL -> Java 能入库并标记 lowConfidence。
Python 返回 resultUrl -> Java 能下载结果 JSON。
Python 返回 FAILED -> Java 不写 chunk。
Python 返回 CANCELLED -> Java 任务状态同步取消。
Python 返回 TASK_NOT_FOUND -> Java 使用同一个 taskId 重新提交。
```

## 22. OCR 服务实现底线

第一版可以先实现最小可运行闭环，但不能破坏最终契约：

```text
可以先用 Docling + PyMuPDF 跑通文本层解析。
可以先用 mock blocks 验证 Java chunk 和检索链路。
可以后续再接入完整 PaddleOCR-VL 和 PP-StructureV3。
第一版 Python 异步队列固定为单实例内存队列，持久化状态由 Java 的 knowledge_ingest_task 负责。
如果 Python 服务重启导致任务丢失，GET task 返回 TASK_NOT_FOUND，Java 重新提交同一个 taskId。
不能改请求响应字段。
不能让 Java 直接读取 Python 本地文件。
不能用共享目录替代 resultUrl 作为正式对接方案。
不能把租户鉴权、chunk、embedding、pgvector、Elasticsearch 放进 Python 服务。
```

最小闭环验收：

```text
1. POST /v1/documents/parse 能处理一个可复制文字 PDF。
2. 返回 document.markdown、pages、blocks、metrics。
3. Java 能将返回结果切片并写入检索系统。
4. 失败时返回固定错误格式。
5. 日志中能通过 taskId 找到完整解析过程。
```
