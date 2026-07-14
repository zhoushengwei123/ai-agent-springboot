# Apache Tika 在企业 RAG 中的定位（速读笔记）

## 一句话结论

Tika 是 RAG 文档解析的"入门标准 + 面试基线"。
中小企业直接用，大厂用作基础层再套 OCR/Unstructured。
简历写 Tika 是加分项，但要能讲清楚它的局限和扩展方向。

---

## Tika 在 RAG 链路中的位置

```text
用户上传 PDF
    ↓
[Tika 解析] ← 你现在会的能力，负责"二进制 → 纯文本"
    ↓
文本清洗（去乱码、剥离 YAML front matter）
    ↓
[智能切分] ← 步骤 3 要学的，决定检索质量
    ↓
Embedding 向量化
    ↓
存入 pgvector
```

**Tika 只负责第一步**。它的产出是"纯文本"，后面切分、向量化都是另一回事。

---

## 企业里 4 种文档解析方案对比

| 方案 | 适用场景 | 成本 | 你的掌握情况 |
|------|---------|------|-----------|
| **Apache Tika** | 中小企业，文本型文档 | 免费，Java 原生 | ✅ 已掌握 |
| **Unstructured** | 需要保留表格/标题结构 | 免费，Python | ⏳ 知道概念 |
| **PaddleOCR V6** | 扫描件 PDF / 图片 | 免费，Python | ✅ 你有现成项目 |
| **LlamaParse / 商业 OCR** | 复杂版式 PDF | 付费 API | ⏳ 知道概念 |

**企业实战的"解析链"架构**（按文档类型路由）：

```text
上传文档
    ↓
Tika 解析
    ↓
文本长度 > 0？
    ├── 是 → 文本型文档 → 走正常切分流程
    └── 否 → 扫描件 → 调 PaddleOCR V6 → 拿到文本 → 走切分流程
                ↓
            （可选）检测到复杂表格 → 调 Unstructured 保留结构
```

这是你后续可以做的扩展，当前步骤 2 用 Tika 走通主链路就够了。

---

## Tika 的 3 个关键设计（面试可能问）

### 1. AutoDetectParser（自动识别文件类型）

```java
AutoDetectParser parser = new AutoDetectParser();
```

原理：不看文件扩展名（容易伪造），看文件头的 **magic bytes**（魔数）：
- PDF 文件头：`%PDF-`
- Word 文件头：`PK`（其实是 ZIP 格式，docx 是 ZIP 压缩的 XML）
- PNG 文件头：`\x89PNG`

**为什么用 magic bytes**：用户把 `.exe` 改名成 `.pdf` 上传，扩展名骗得了你，骗不了 magic bytes。这是安全防御的一环。

### 2. BodyContentHandler（只取正文）

```java
BodyContentHandler handler = new BodyContentHandler(writeLimit);
```

作用：解析 HTML 时去掉 `<script>`、`<style>`、HTML 标签，只保留正文文本。
PDF/Word 没有"标签"概念，handler 直接收所有文本。

**writeLimit 参数**：限制最大解析字符数，防止恶意上传超大文件导致 OOM。
生产环境一般设 10MB 文本（约 1000 万字符）。

### 3. Metadata（文档元数据）

```java
Metadata metadata = new Metadata();
parser.parse(stream, handler, metadata, context);
String author = metadata.get("Author");        // 作者
String title = metadata.get("title");          // 标题
String created = metadata.get("dc:created");   // 创建时间
```

**为什么元数据重要**：
- 存到 PG 的 JSONB 字段
- 后续检索可以按元数据过滤（"只搜张三写的文档"）
- 这是企业 RAG 的"权限隔离"基础

---

## 面试问答模板

### Q：你们 RAG 系统怎么解析文档？

> "我们用 Apache Tika 做基础解析，它能一个 API 处理 PDF/Word/Markdown 等 1000+ 种格式。对文本型文档完全够用。
>
> 但 Tika 有局限——不理解表格结构、扫描件 PDF 提取空文本。所以我们设计了'按文档类型路由'的架构：Tika 解析失败（文本为空）时，会调 PaddleOCR 服务处理扫描件。复杂版式 PDF 后续会引入 Unstructured 保留表格结构。
>
> 解析后的文本会经过 7 步清洗（去 BOM、统一换行、剥 YAML front matter 等），再进入切分流程。"

### Q：为什么用 Tika 不直接用 PDFBox？

> "PDFBox 只能解析 PDF。Word 要换 POI，HTML 要换 Jsoup，每个格式一套 API，维护成本高。
>
> Tika 是门面模式（Facade），底层封装了 PDFBox + POI + 其他解析器，对外只暴露一个 parse() API。新增格式支持不用改业务代码。
>
> 当然，如果某个格式需要精细控制（比如 PDF 表格还原），可以绕过 Tika 直接用 PDFBox 的底层 API。"

### Q：Tika 有什么局限？

> "三个局限：
> 1. 不理解文档结构——表格被压成乱文本，标题层级丢失
> 2. 扫描件 PDF 提取空文本——文字是图片，需要 OCR
> 3. 复杂版式（多栏、嵌套表格）解析质量差
>
> 解决方案是'解析链'：Tika 负责基础，PaddleOCR 处理扫描件，Unstructured 处理复杂结构。"

---

## 结论：Tika 不用深挖，但要懂定位

```text
你现在的能力已经够了：
  ✅ 知道 Tika 是什么、怎么用
  ✅ 知道它的 3 个局限
  ✅ 知道企业里的扩展方案（OCR/Unstructured）
  ✅ 有自己的 PaddleOCR V6 可以集成

不用再深挖 Tika 的 API 细节（自定义解析器、TikaConfig 等）。
把时间花在步骤 3（智能切分）上——那才是 RAG 检索质量的核心。
```
