# AgentForge Python OCR Testing and Deployment

## 1. 测试命令

```powershell
pytest
```

## 2. 必测用例

```text
JSON schema 测试
服务间签名测试
timestamp 过期测试
PDF 文本层判断测试
parseMode 路由测试
置信度规则测试
低置信度 PARTIAL 测试
不支持文件类型测试
sourceUrl 下载失败测试
文件大小限制测试
超页数测试
pageRange 非法测试
resultUrl 大结果测试
异步任务状态测试
取消任务测试
临时文件清理测试
模型未就绪测试
队列满 429 测试
TASK_NOT_FOUND 测试
日志不输出 sourceUrl 明文测试
```

## 3. 验收样例

```text
可复制文字 PDF：DOCLING_TEXT
扫描 PDF：PADDLEOCR_VL 或 PP_OCR_V6
复杂表格 PDF：tables markdown/html
印章/图表 PDF：blocks 不乱序
DOCX：标题、段落、表格
图片截图：PP-OCRv6_medium
低清晰度扫描件：PARTIAL + LOW_OCR_CONFIDENCE
大文档：resultUrl
```

## 4. 性能验收

```text
10 页普通 PDF：60 秒内
50 页扫描 PDF：10 分钟内
单文件最大 100MB
单任务最大 200 页
并发任务限制 2
异步查询接口 P95 < 200ms
```

## 5. Docker 要求

```text
Python 3.11
PaddleOCR 3.7.0
GPU Dockerfile
NVIDIA Container Toolkit
/models 模型缓存
/tmp/agentforge-ocr 临时目录
8090 端口
```

## 6. 环境变量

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
```

## 7. 健康检查

```text
GET /health
GET /ready
```

## 8. 部署验收

```text
容器启动成功
/health 返回 UP
/ready 返回 ready=true
模型目录挂载成功
GPU 可用
Java 可访问 http://agentforge-ocr-service:8090
```
