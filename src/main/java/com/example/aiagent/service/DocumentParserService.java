package com.example.aiagent.service;

import com.example.aiagent.dto.ParsedDocument;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.metadata.TikaCoreProperties;
import org.apache.tika.parser.AutoDetectParser;
import org.apache.tika.parser.ParseContext;
import org.apache.tika.sax.BodyContentHandler;
import org.springframework.stereotype.Service;
import org.xml.sax.ContentHandler;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.util.HashMap;
import java.util.Map;

/**
 * 文档解析服务——把用户上传的文档解析成纯文本。
 *
 * <h3>核心能力</h3>
 * 输入：任意格式的文档字节流（PDF/Word/Excel/HTML/Markdown/TXT...）
 * 输出：ParsedDocument（含纯文本 + 元数据）
 *
 * <h3>底层技术：Apache Tika</h3>
 * Tika 用"门面模式"封装了 1000+ 种文档格式的解析器：
 *   - PDF → 底层调 PDFBox
 *   - Word → 底层调 POI
 *   - HTML → 自己的 HtmlParser
 *   ...
 * 我们只调一个 API：parser.parse()，不用关心底层用哪个解析器。
 *
 * <h3>企业实战要点</h3>
 * <ul>
 *   <li>AutoDetectParser 自动识别文件类型（看文件头 magic bytes，不看扩展名）</li>
 *   <li>BodyContentHandler 只取正文（去掉 HTML 标签、CSS、JS）</li>
 *   <li>大文件处理：writeLimit 限制最大解析字符数，防止 OOM</li>
 * </ul>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class DocumentParserService {

    /**
     * 单次解析的最大字符数（-1 表示不限制）。
     *
     * 为什么要限制：
     *   恶意用户可能上传超大文件（如 1GB PDF），
     *   如果不限 Tika 会把全部内容读到内存，导致 OOM。
     *   生产环境一般设 10MB 文本（约 1000 万字符）。
     *
     * 学习阶段设 -1（不限制），方便测试。
     */
    private static final int WRITE_LIMIT = -1;

    /**
     * 解析文档字节流。
     *
     * @param fileName 原始文件名（用于推断类型 + 作为标题备选）
     * @param content  文档字节流
     * @return 解析结果（文本 + 元数据）
     * @throws Exception 解析失败时抛出
     */
    public ParsedDocument parse(String fileName, byte[] content) throws Exception {
        log.info("开始解析文档: {}, 大小: {} 字节", fileName, content.length);
        long start = System.currentTimeMillis();

        // Tika 三件套：Parser + Handler + Metadata
        //
        // Parser：解析器（AutoDetectParser 会根据文件头自动选底层解析器）
        // Handler：接收解析出的内容（BodyContentHandler 只收正文）
        // Metadata：接收文档元数据（作者、创建时间等）
        AutoDetectParser parser = new AutoDetectParser();
        BodyContentHandler handler = new BodyContentHandler(WRITE_LIMIT);
        Metadata metadata = new Metadata();
        ParseContext context = new ParseContext();

        // 把文件名塞进 metadata，AutoDetectParser 会用作类型识别的辅助信息
        // （主要靠 magic bytes，扩展名只是辅助）
        metadata.set(TikaCoreProperties.RESOURCE_NAME_KEY, fileName);

        try (InputStream stream = new ByteArrayInputStream(content)) {
            // 执行解析——这一行就是 Tika 的全部魔法
            // parser 会自动判断文件类型，调对应解析器，把正文塞进 handler，元数据塞进 metadata
            parser.parse(stream, handler, metadata, context);
        }

        String rawText = handler.toString();
        String contentType = metadata.get(Metadata.CONTENT_TYPE);
        String title = extractTitle(metadata, fileName);

        // 把 Tika 的 Metadata 对象转成普通 Map（便于后续 JSON 化）
        Map<String, String> metadataMap = convertMetadata(metadata);

        long cost = System.currentTimeMillis() - start;
        log.info("文档解析完成: {}, 提取字符: {}, 内容类型: {}, 耗时: {}ms",
                fileName, rawText.length(), contentType, cost);

        return new ParsedDocument(rawText, contentType, title, metadataMap);
    }

    /**
     * 提取文档标题。
     *
     * 优先级：
     *   1. 文档内部声明的标题（PDF 的 Title 属性、Word 的标题）
     *   2. 文件名（去掉扩展名）
     *
     * 为什么这样设计：
     *   文档内部标题更准确（"2024 年度财务报告"）
     *   但很多文档没设置内部标题，这时用文件名兜底
     */
    private String extractTitle(Metadata metadata, String fileName) {
        String docTitle = metadata.get(TikaCoreProperties.TITLE);
        if (docTitle != null && !docTitle.isBlank()) {
            return docTitle;
        }
        // 文件名去掉扩展名作为标题
        if (fileName != null && fileName.contains(".")) {
            return fileName.substring(0, fileName.lastIndexOf('.'));
        }
        return fileName;
    }

    /**
     * 把 Tika 的 Metadata 转成 Map<String, String>。
     *
     * Tika 的 Metadata 接口不好序列化成 JSON，
     * 转成普通 Map 后可以方便地存到 PostgreSQL 的 JSONB 字段。
     */
    private Map<String, String> convertMetadata(Metadata metadata) {
        Map<String, String> map = new HashMap<>();
        for (String name : metadata.names()) {
            String value = metadata.get(name);
            if (value != null && !value.isBlank()) {
                map.put(name, value);
            }
        }
        return map;
    }
}
