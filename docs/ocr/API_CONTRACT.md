# AgentForge Python OCR API Contract

## 1. Base URL

```text
http://agentforge-ocr-service:8090
```

## 2. Service Auth

除 `/health` 和 `/ready` 外，所有解析接口必须校验：

```text
X-Service-Name: agentforge-java
X-Request-Timestamp: epoch_millis
X-Request-Signature: hmac_sha256(body + timestamp)
```

签名规则：

```text
body 使用原始 JSON 请求体 UTF-8 字节。
timestamp 使用 X-Request-Timestamp 原始字符串。
签名内容为 body + timestamp。
签名密钥来自 OCR_SERVICE_SECRET。
timestamp 允许偏差最大 5 分钟。
```

错误：

```text
MISSING_SERVICE_AUTH
INVALID_SIGNATURE
REQUEST_TIMESTAMP_EXPIRED
```

## 3. Health

```text
GET /health
GET /ready
```

/health 响应：

```json
{
  "status": "UP",
  "service": "agentforge-ocr-service",
  "paddleocrVersion": "3.7.0",
  "modelsReady": true,
  "device": "gpu"
}
```

/ready 响应：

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

## 4. Sync Parse

```text
POST /v1/documents/parse
```

用于小文件和短任务。

## 5. Async Parse

```text
POST /v1/documents/parse-tasks
GET  /v1/documents/parse-tasks/{taskId}
POST /v1/documents/parse-tasks/{taskId}/cancel
```

必须异步：

```text
文件大小 > 30MB
页数 > 50
parseMode = VL_STRUCTURE
预估解析时间 > 120 秒
```

## 6. Request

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

```text
taskId：Java 侧全局唯一任务 ID，重复请求必须幂等。
tenantId：只用于日志、临时目录隔离和回传，不做权限判断。
documentId：Java 文档 ID。
documentVersionId：Java 文档版本 ID。
sourceUrl：MinIO presigned GET URL，只允许 http / https。
parseMode：AUTO / TEXT_ONLY / OCR_ONLY / VL_STRUCTURE。
pageRange：1-based 页码范围。
preferResultUrl=true：结果过大时必须返回 resultUrl。
```

## 7. Inline Response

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

## 8. Result URL Response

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
    "totalMs": 132780
  }
}
```

正式对接只允许：

```text
resultStorage=MINIO
```

## 9. Partial Response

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
    "totalMs": 8700
  }
}
```

## 10. Failed Response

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

## 11. Status

```text
QUEUED
RUNNING
COMPLETED
PARTIAL
FAILED
CANCELLED
```

异步查询规则：

```text
POST /v1/documents/parse-tasks 返回 QUEUED 和 pollUrl。
GET /v1/documents/parse-tasks/{taskId} 返回 QUEUED / RUNNING / COMPLETED / PARTIAL / FAILED / CANCELLED。
如果 OCR 服务重启导致内存任务丢失，返回 404 TASK_NOT_FOUND，Java 使用同一个 taskId 重新提交。
```

## 12. Error Codes

```text
INVALID_REQUEST
MISSING_SERVICE_AUTH
INVALID_SIGNATURE
REQUEST_TIMESTAMP_EXPIRED
INVALID_PAGE_RANGE
UNSUPPORTED_FILE_TYPE
FILE_TOO_LARGE
PAGE_LIMIT_EXCEEDED
DOWNLOAD_FAILED
DOWNLOAD_TIMEOUT
PDF_OPEN_FAILED
DOCX_OPEN_FAILED
IMAGE_OPEN_FAILED
DOCLING_FAILED
OCR_FAILED
MODEL_NOT_READY
MODEL_LOAD_FAILED
MODEL_INFERENCE_FAILED
RESULT_TOO_LARGE
TEMP_STORAGE_FULL
QUEUE_FULL
PARSE_TIMEOUT
TASK_NOT_FOUND
CANCELLED
INTERNAL_ERROR
```
