# AgentForge Python OCR Implementation Roadmap

## 1. 目标

实现一个可被 Java 主服务稳定调用的 Python OCR sidecar，负责复杂 PDF/DOCX/图片解析，输出结构化 Markdown、blocks、tables、pages 和 confidence。

## 2. 阶段 1：服务骨架

实现：

```text
FastAPI
Uvicorn
Pydantic v2
/health
/ready
统一错误响应
基础日志
环境变量读取
```

验收：

```text
GET /health 返回 UP
GET /ready 返回模型加载状态
pytest 通过
```

## 3. 阶段 2：请求 Schema 与安全校验

实现：

```text
ParseRequest
ParseResponse
错误码
X-Service-Name
X-Request-Timestamp
X-Request-Signature
HMAC 校验
timestamp 5 分钟过期
```

验收：

```text
缺少 Header 返回 401 MISSING_SERVICE_AUTH
签名错误返回 401 INVALID_SIGNATURE
timestamp 过期返回 401 REQUEST_TIMESTAMP_EXPIRED
```

## 4. 阶段 3：下载与文件校验

实现：

```text
sourceUrl 下载
协议限制 http/https
Content-Length 校验
流式下载
文件大小限制
taskId 临时目录隔离
临时文件清理
MIME + 文件头双重校验
```

验收：

```text
file:// 被拒绝
超大文件返回 FILE_TOO_LARGE
下载超时返回 DOWNLOAD_TIMEOUT
任务结束后临时目录被清理
```

## 5. 阶段 4：PDF / DOCX / 图片解析

实现：

```text
PyMuPDF 打开 PDF
文本层质量判断
Docling 解析 PDF/DOCX
OpenCV 图片解码
pageRange 校验
```

验收：

```text
可复制 PDF 返回 DOCLING_TEXT
DOCX 返回标题、段落、表格
非法 pageRange 返回 INVALID_PAGE_RANGE
```

## 6. 阶段 5：PaddleOCR 模型接入

实现：

```text
PP-OCRv6_medium
PaddleOCR-VL-1.6
PP-DocLayoutV3
PP-StructureV3
模型预加载
GPU/CPU 配置
```

验收：

```text
扫描 PDF 可解析
复杂表格输出 markdown/html
低置信度页面返回 warning
模型未就绪返回 MODEL_NOT_READY
```

## 7. 阶段 6：同步与异步接口

实现：

```text
POST /v1/documents/parse
POST /v1/documents/parse-tasks
GET /v1/documents/parse-tasks/{taskId}
POST /v1/documents/parse-tasks/{taskId}/cancel
内存任务队列
并发限制
取消任务
TASK_NOT_FOUND
Java 持久化任务状态兜底
```

验收：

```text
小文件同步返回结果
大文件异步返回 QUEUED
轮询可查 RUNNING / COMPLETED
取消 QUEUED 成功
队列满返回 QUEUE_FULL
服务重启后查询丢失任务返回 TASK_NOT_FOUND
```

## 8. 阶段 7：大结果 resultUrl

实现：

```text
OCR_MAX_RESPONSE_MB
结果超过限制写入 MinIO
返回 resultStorage=MINIO
返回 resultUrl
正式禁止共享目录作为对接契约
```

验收：

```text
大文档不撑大 HTTP body
Java 可通过 resultUrl 拉取 JSON
```

## 9. 阶段 8：监控、测试、Docker

实现：

```text
GPU Dockerfile
NVIDIA Container Toolkit
模型缓存 /models
临时目录 /tmp/agentforge-ocr
pytest 完整覆盖
基础指标日志
```

验收：

```text
docker compose 可启动
/health UP
/ready true
pytest 通过
```
