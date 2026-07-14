package com.example.aiagent.springai.rag.jtb;

import com.example.aiagent.springai.rag.jtb.model.OcrBlock;
import com.example.aiagent.springai.rag.jtb.model.OcrPage;
import com.example.aiagent.springai.rag.jtb.model.RagChunkDraft;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 把 PaddleOCR 版面块转换成结构化 RAG chunk。
 *
 * <p>这个类是本次 RAG 补强的核心：它不按固定字符数切片，而是根据标题、正文、
 * 表题、表格和接口章节来生成不同类型的 chunk。这样做的原因是接口协议文档的知识
 * 主要存在于“标题 + 业务描述 + 接口定义表 + 请求字段表”的组合里，固定长度切片
 * 会把这些内容拆散。</p>
 *
 * <p>职责边界：本类只生成 {@link RagChunkDraft}，不写数据库、不调 embedding。
 * 这样后续要调整切片策略时，不需要动入库和检索代码。</p>
 */
@Component
public class LayoutAwareChunkTransformer {

    /**
     * 普通章节正文 chunk。
     *
     * <p>这类 chunk 对应 {@code rag_chunk.chunk_type = section_text}，主要保存标题下面的普通段落。
     * 它适合回答“某个章节讲了什么”“某段制度说明是什么”这类问题。</p>
     *
     * <p>注意：接口协议文档里的字段表、接口定义表不会只放在 section_text 里，
     * 因为普通正文视图无法稳定回答“字段是否必填、URL 是什么、HTTP 方法是什么”。</p>
     */
    public static final String TYPE_SECTION_TEXT = "section_text";

    /**
     * 接口聚合 chunk。
     *
     * <p>这类 chunk 对应 {@code rag_chunk.chunk_type = interface_spec}，会把同一个接口章节里的
     * 标题、业务描述、接口定义表、请求报文字段表聚合成一个“接口卡片”。</p>
     *
     * <p>它解决的是接口文档里最常见的生产问题：用户问“某接口怎么调用”时，
     * 答案通常同时依赖 {@code interface_code、url、http_method、字段表}，
     * 如果只按固定长度切片，这些信息很容易被拆散。</p>
     */
    public static final String TYPE_INTERFACE_SPEC = "interface_spec";

    /**
     * 表格字段 chunk。
     *
     * <p>这类 chunk 对应 {@code rag_chunk.chunk_type = table_schema}，用于单独保存 JTB 文档里的
     * 接口定义表、请求报文字段表、数据结构表等。</p>
     *
     * <p>它适合回答“字段是否必填”“字段长度是多少”“某张表有哪些字段”。
     * 单独拆出表格视图后，检索时可以用 {@code chunk_type = table_schema} 做过滤，
     * 比纯向量 topK 更稳定。</p>
     */
    public static final String TYPE_TABLE_SCHEMA = "table_schema";

    /**
     * 公共代码 / 返回码 / 枚举引用 chunk。
     *
     * <p>这类 chunk 对应 {@code rag_chunk.chunk_type = code_reference}。
     * 在 JTB 文档里，返回码、通用报文、基本功能配置等表格不是某一个业务接口的字段，
     * 而是多个接口共同引用的公共知识。</p>
     *
     * <p>把它和 table_schema 分开，是为了后续检索时能区分“我要找接口字段”
     * 还是“我要找返回码/枚举解释”。</p>
     */
    public static final String TYPE_CODE_REFERENCE = "code_reference";

    /**
     * 图片上下文 chunk。
     *
     * <p>这类 chunk 对应 {@code rag_chunk.chunk_type = image_context}。
     * 当前阶段不直接解析图片内容，只保留图片标题、所属章节、页码和 OCR 原始 block，
     * 方便后续接入多模态模型或人工溯源。</p>
     */
    public static final String TYPE_IMAGE_CONTEXT = "image_context";

    /**
     * 章节标题识别规则。
     *
     * <p>用于从 OCR 的 {@code doc_title/paragraph_title} 文本中解析章节号和标题，
     * 例如：</p>
     *
     * <pre>
     * 6.2.1 平台功能
     * A.4.1 网约车平台公司基本信息接口
     * B.7.2 车辆定位信息接口
     * # A.4.1 网约车平台公司基本信息接口
     * </pre>
     *
     * <p>解析结果会写入 {@code section_no、section_title、section_path}。
     * 这些字段是结构化检索和答案溯源的基础。</p>
     */
    private static final Pattern HEADING_PATTERN =
            Pattern.compile("^(?:#+\\s*)?([A-Z]?\\.?\\s*\\d+(?:\\.\\s*\\d+)*|\\d+(?:\\.\\d+)*)[.、\\s]*(.*)$");

    /**
     * 表号识别规则。
     *
     * <p>用于从 PaddleOCR 输出的 figure_title 中提取表号，例如：</p>
     *
     * <pre>
     * 表 A.3 网约车平台公司基本信息接口定义
     * 表 B.24 驾驶员定位信息请求报文格式
     * 表 6-1 业务代码定义
     * </pre>
     *
     * <p>提取出的值会写入 {@code rag_chunk.table_no}。
     * 表号是字段级问答的重要溯源信息，回答时可以明确引用“见表 A.3”。</p>
     */
    private static final Pattern TABLE_NO_PATTERN = Pattern.compile("表\\s*([A-Z]?\\.\\d+|\\d+[—-]\\d+)");

    /**
     * 接口业务代码识别规则。
     *
     * <p>JTB 接口定义表里通常会出现：</p>
     *
     * <pre>
     * 业务接口代码(IPCType) 必选 baseInfoCompany
     * </pre>
     *
     * <p>这里提取 {@code baseInfoCompany} 并写入 {@code rag_chunk.interface_code}。
     * 这个字段非常关键：当用户问“baseInfoCompany 接口怎么调用”时，
     * 检索可以先按 interface_code 精确过滤，再做向量相似度排序。</p>
     */
    private static final Pattern INTERFACE_CODE_PATTERN = Pattern.compile("业务接口代码\\(IPCType\\)\\s*必选\\s*([^\\s]+)");

    /**
     * 接口 URL 识别规则。
     *
     * <p>用于从接口定义表中提取 URL，例如：</p>
     *
     * <pre>
     * URL 必选 /baseinfo/company
     * </pre>
     *
     * <p>提取出的值会写入 {@code rag_chunk.url}。
     * 这样回答接口调用问题时，可以直接返回结构化 URL，而不是完全依赖 LLM 从正文里抽取。</p>
     */
    private static final Pattern URL_PATTERN = Pattern.compile("URL\\s*必选\\s*([^\\s]+)");

    /**
     * HTTP 方法识别规则。
     *
     * <p>用于从接口定义表中提取 HTTP 方法，例如：</p>
     *
     * <pre>
     * HTTP 方法 必选 POST
     * </pre>
     *
     * <p>这里开启 {@link Pattern#CASE_INSENSITIVE}，是为了兼容 OCR 或源文档里可能出现的
     * {@code post/Post/POST}。最终入库前会统一转成大写，便于过滤和展示。</p>
     */
    private static final Pattern HTTP_METHOD_PATTERN = Pattern.compile("HTTP\\s*方法\\s*必选\\s*([A-Z]+)", Pattern.CASE_INSENSITIVE);

    private final ObjectMapper objectMapper;

    public LayoutAwareChunkTransformer(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    /**
     * 将 OCR 页面转换成 chunk 草稿。
     *
     * @param pages                Reader 生成的 OCR 页面
     * @param enableInterfaceAgg   是否启用接口级聚合；生产建议开启
     * @param enableTableSchema    是否为每张表单独生成 table_schema/code_reference chunk
     * @param ignoreDirectoryPages 是否忽略目录页
     * @param maxSectionTextChars  正文 chunk 最大字符数，超过后按段落 flush
     * @return 可直接入库的 chunk 草稿列表
     */
    public List<RagChunkDraft> transform(List<OcrPage> pages,
                                         boolean enableInterfaceAgg,
                                         boolean enableTableSchema,
                                         boolean ignoreDirectoryPages,
                                         int maxSectionTextChars) {
        TransformState state = new TransformState(enableInterfaceAgg, enableTableSchema, ignoreDirectoryPages,
                Math.max(maxSectionTextChars, 300));

        for (OcrPage page : pages) {
            for (OcrBlock block : page.blocks()) {
                handleBlock(state, page.pageNo(), block);
            }
        }

        flushSectionText(state);
        flushInterface(state);
        return state.chunks;
    }

    private void handleBlock(TransformState state, int pageNo, OcrBlock block) {
        String label = block.label();
        String content = normalize(block.content());

        if (shouldIgnoreBlock(state, label, content)) {
            return;
        }

        if ("doc_title".equals(label) || "paragraph_title".equals(label)) {
            handleHeading(state, pageNo, content, block.raw());
            return;
        }

        if ("figure_title".equals(label)) {
            state.pendingFigureTitle = content;
            state.pendingFigureRaw = block.raw();
            return;
        }

        if ("table".equals(label)) {
            handleTable(state, pageNo, block, content);
            return;
        }

        if ("image".equals(label)) {
            handleImage(state, pageNo, block);
            return;
        }

        if ("text".equals(label)) {
            appendText(state, pageNo, content, block.raw());
        }
    }

    private void handleHeading(TransformState state, int pageNo, String heading, JsonNode raw) {
        flushSectionText(state);

        Heading parsed = parseHeading(heading);
        state.currentSectionNo = parsed.sectionNo();
        state.currentSectionTitle = parsed.title();
        state.currentSectionLevel = parsed.level();
        state.currentSectionPath = updateSectionPath(state, parsed);

        // 第 1 步：接口章节开始时，先结束上一个接口聚合。
        // 第 2 步：如果新标题本身是 A/B 附录里的接口章节，就开启新的 interface_spec。
        // 这样可以把“业务描述 + 接口定义表 + 请求报文字段表”聚合进同一个 chunk。
        if (state.enableInterfaceAgg && isInterfaceHeading(parsed)) {
            flushInterface(state);
            state.currentInterface = new InterfaceAccumulator(pageNo, parsed.sectionNo(), parsed.title(),
                    state.currentSectionPath, raw);
        }
    }

    private void appendText(TransformState state, int pageNo, String text, JsonNode raw) {
        if (text.isBlank()) {
            return;
        }

        if (state.currentInterface != null) {
            state.currentInterface.appendText(text, pageNo, raw);
        }

        if (state.sectionText.isEmpty()) {
            state.sectionStartPage = pageNo;
        }
        state.sectionEndPage = pageNo;
        state.sectionText.add(text);
        state.sectionRaw.add(raw);

        if (state.sectionTextLength() >= state.maxSectionTextChars) {
            flushSectionText(state);
        }
    }

    private void handleTable(TransformState state, int pageNo, OcrBlock block, String tableHtml) {
        String tableTitle = state.pendingFigureTitle;
        String tableNo = extractTableNo(tableTitle);
        String plainTable = htmlToPlainText(tableHtml);

        if (state.currentInterface != null) {
            state.currentInterface.appendTable(tableNo, tableTitle, plainTable, tableHtml, pageNo, block.raw());
        }

        if (state.enableTableSchema) {
            String chunkType = isCodeReferenceTable(tableTitle) ? TYPE_CODE_REFERENCE : TYPE_TABLE_SCHEMA;
            ObjectNode raw = objectMapper.createObjectNode();
            raw.put("sourceBlockLabel", "table");
            raw.put("rawHtmlTable", tableHtml);
            raw.set("ocrBlock", block.raw());
            if (state.pendingFigureRaw != null) {
                raw.set("figureTitleBlock", state.pendingFigureRaw);
            }

            ObjectNode metadata = baseMetadata(state);
            metadata.put("tablePlainTextPreview", truncate(plainTable, 300));

            String content = buildTableContent(chunkType, tableNo, tableTitle, plainTable, state);
            state.chunks.add(new RagChunkDraft(
                    chunkType,
                    state.currentSectionNo,
                    state.currentSectionTitle,
                    state.currentSectionPath,
                    tableNo,
                    tableTitle,
                    extractInterfaceCode(plainTable),
                    extractUrl(plainTable),
                    extractHttpMethod(plainTable),
                    pageNo,
                    pageNo,
                    content,
                    raw,
                    metadata
            ));
        }

        state.pendingFigureTitle = null;
        state.pendingFigureRaw = null;
    }

    private void handleImage(TransformState state, int pageNo, OcrBlock block) {
        ObjectNode raw = objectMapper.createObjectNode();
        raw.put("sourceBlockLabel", "image");
        raw.set("ocrBlock", block.raw());
        if (state.pendingFigureRaw != null) {
            raw.set("figureTitleBlock", state.pendingFigureRaw);
        }

        ObjectNode metadata = baseMetadata(state);
        metadata.put("imageTitle", nullToEmpty(state.pendingFigureTitle));

        String content = """
                图片标题：%s
                所属章节：%s
                页码：%d
                说明：当前阶段保存图片上下文，图片本体后续可接多模态模型解析。
                """.formatted(nullToEmpty(state.pendingFigureTitle), nullToEmpty(state.currentSectionPath), pageNo);

        state.chunks.add(new RagChunkDraft(TYPE_IMAGE_CONTEXT, state.currentSectionNo, state.currentSectionTitle,
                state.currentSectionPath, null, state.pendingFigureTitle, null, null, null,
                pageNo, pageNo, content, raw, metadata));
        state.pendingFigureTitle = null;
        state.pendingFigureRaw = null;
    }

    private void flushSectionText(TransformState state) {
        if (state.sectionText.isEmpty() || state.currentSectionNo == null) {
            state.sectionText.clear();
            state.sectionRaw.removeAll();
            return;
        }

        ObjectNode raw = objectMapper.createObjectNode();
        ArrayNode rawBlocks = objectMapper.createArrayNode();
        state.sectionRaw.forEach(rawBlocks::add);
        raw.set("blocks", rawBlocks);

        ObjectNode metadata = baseMetadata(state);
        metadata.put("paragraphCount", state.sectionText.size());

        String content = """
                章节：%s %s
                章节路径：%s

                %s
                """.formatted(
                nullToEmpty(state.currentSectionNo),
                nullToEmpty(state.currentSectionTitle),
                nullToEmpty(state.currentSectionPath),
                String.join("\n\n", state.sectionText)
        ).trim();

        state.chunks.add(new RagChunkDraft(TYPE_SECTION_TEXT, state.currentSectionNo, state.currentSectionTitle,
                state.currentSectionPath, null, null, null, null, null,
                state.sectionStartPage, state.sectionEndPage, content, raw, metadata));

        state.sectionText.clear();
        state.sectionRaw.removeAll();
        state.sectionStartPage = 0;
        state.sectionEndPage = 0;
    }

    private void flushInterface(TransformState state) {
        InterfaceAccumulator acc = state.currentInterface;
        if (acc == null || acc.isEmpty()) {
            state.currentInterface = null;
            return;
        }

        ObjectNode raw = objectMapper.createObjectNode();
        raw.set("headingBlock", acc.headingRaw);
        raw.set("textBlocks", acc.textRaw);
        raw.set("tableBlocks", acc.tableRaw);

        ObjectNode metadata = baseMetadata(state);
        metadata.put("definitionTableNo", nullToEmpty(acc.definitionTableNo));
        metadata.put("requestTableNo", nullToEmpty(acc.requestTableNo));

        String content = acc.buildContent();
        state.chunks.add(new RagChunkDraft(TYPE_INTERFACE_SPEC, acc.sectionNo, acc.sectionTitle, acc.sectionPath,
                acc.joinedTableNos(), acc.joinedTableTitles(), acc.interfaceCode, acc.url, acc.httpMethod,
                acc.pageStart, acc.pageEnd, content, raw, metadata));

        state.currentInterface = null;
    }

    private boolean shouldIgnoreBlock(TransformState state, String label, String content) {
        if ("number".equals(label) || "header".equals(label) || "footer".equals(label) || "vision_footnote".equals(label)) {
            return true;
        }
        return state.ignoreDirectoryPages && "content".equals(label) && content.contains(".....");
    }

    private String buildTableContent(String chunkType, String tableNo, String tableTitle, String plainTable,
                                     TransformState state) {
        String prefix = TYPE_CODE_REFERENCE.equals(chunkType) ? "公共引用表" : "表格字段";
        return """
                %s：%s %s
                所属章节：%s %s
                章节路径：%s

                %s
                """.formatted(prefix, nullToEmpty(tableNo), nullToEmpty(tableTitle),
                nullToEmpty(state.currentSectionNo), nullToEmpty(state.currentSectionTitle),
                nullToEmpty(state.currentSectionPath), plainTable).trim();
    }

    private Heading parseHeading(String heading) {
        String cleaned = heading.replace("#", "").trim();
        Matcher matcher = HEADING_PATTERN.matcher(cleaned);
        if (!matcher.find()) {
            return new Heading(null, cleaned, 1);
        }
        String sectionNo = matcher.group(1).replaceAll("\\s+", "");
        String title = matcher.group(2) == null || matcher.group(2).isBlank() ? cleaned : matcher.group(2).trim();
        int level = sectionNo.split("\\.").length;
        return new Heading(sectionNo, title, level);
    }

    private String updateSectionPath(TransformState state, Heading heading) {
        while (state.headingStack.size() >= heading.level()) {
            state.headingStack.remove(state.headingStack.size() - 1);
        }
        String node = heading.sectionNo() == null ? heading.title() : heading.sectionNo() + " " + heading.title();
        state.headingStack.add(node);
        return String.join(" > ", state.headingStack);
    }

    private boolean isInterfaceHeading(Heading heading) {
        if (heading.sectionNo() == null) {
            return false;
        }
        String normalized = heading.sectionNo().replace(" ", "").toUpperCase(Locale.ROOT);
        return (normalized.startsWith("A.") || normalized.startsWith("B.")) && heading.title().contains("接口");
    }

    private boolean isCodeReferenceTable(String tableTitle) {
        if (tableTitle == null) {
            return false;
        }
        return tableTitle.contains("返回码") || tableTitle.contains("通用报文") || tableTitle.contains("基本功能配置");
    }

    private String extractTableNo(String tableTitle) {
        if (tableTitle == null) {
            return null;
        }
        Matcher matcher = TABLE_NO_PATTERN.matcher(tableTitle);
        return matcher.find() ? matcher.group(1).replace("—", "-") : null;
    }

    private String extractInterfaceCode(String plainTable) {
        Matcher matcher = INTERFACE_CODE_PATTERN.matcher(plainTable);
        return matcher.find() ? cleanupCell(matcher.group(1)) : null;
    }

    private String extractUrl(String plainTable) {
        Matcher matcher = URL_PATTERN.matcher(plainTable);
        return matcher.find() ? cleanupCell(matcher.group(1)) : null;
    }

    private String extractHttpMethod(String plainTable) {
        Matcher matcher = HTTP_METHOD_PATTERN.matcher(plainTable);
        return matcher.find() ? cleanupCell(matcher.group(1)).toUpperCase(Locale.ROOT) : null;
    }

    private String htmlToPlainText(String html) {
        return normalize(html
                .replaceAll("(?i)</tr>", "\n")
                .replaceAll("(?i)</td>", " ")
                .replaceAll("<[^>]+>", " ")
                .replace("&lt;", "<")
                .replace("&gt;", ">")
                .replace("&amp;", "&"));
    }

    private String cleanupCell(String value) {
        return value == null ? null : value.replace("\\n", "").replace("\n", "").trim();
    }

    private String normalize(String text) {
        return text == null ? "" : text.replace('\u00A0', ' ').replaceAll("[ \\t\\x0B\\f\\r]+", " ").trim();
    }

    private ObjectNode baseMetadata(TransformState state) {
        ObjectNode metadata = objectMapper.createObjectNode();
        metadata.put("sectionLevel", state.currentSectionLevel);
        metadata.put("source", "paddleocr-vl");
        return metadata;
    }

    private String truncate(String text, int maxLength) {
        if (text == null || text.length() <= maxLength) {
            return text;
        }
        return text.substring(0, maxLength) + "...";
    }

    private String nullToEmpty(String value) {
        return value == null ? "" : value;
    }

    private record Heading(String sectionNo, String title, int level) {
    }

    private final class TransformState {
        private final boolean enableInterfaceAgg;
        private final boolean enableTableSchema;
        private final boolean ignoreDirectoryPages;
        private final int maxSectionTextChars;
        private final List<RagChunkDraft> chunks = new ArrayList<>();
        private final List<String> headingStack = new ArrayList<>();
        private final List<String> sectionText = new ArrayList<>();
        private final ArrayNode sectionRaw = objectMapper.createArrayNode();

        private String currentSectionNo;
        private String currentSectionTitle;
        private String currentSectionPath;
        private int currentSectionLevel;
        private int sectionStartPage;
        private int sectionEndPage;
        private String pendingFigureTitle;
        private JsonNode pendingFigureRaw;
        private InterfaceAccumulator currentInterface;

        private TransformState(boolean enableInterfaceAgg, boolean enableTableSchema,
                               boolean ignoreDirectoryPages, int maxSectionTextChars) {
            this.enableInterfaceAgg = enableInterfaceAgg;
            this.enableTableSchema = enableTableSchema;
            this.ignoreDirectoryPages = ignoreDirectoryPages;
            this.maxSectionTextChars = maxSectionTextChars;
        }

        private int sectionTextLength() {
            return sectionText.stream().mapToInt(String::length).sum();
        }
    }

    private final class InterfaceAccumulator {
        private final int pageStart;
        private int pageEnd;
        private final String sectionNo;
        private final String sectionTitle;
        private final String sectionPath;
        private final JsonNode headingRaw;
        private final List<String> texts = new ArrayList<>();
        private final List<String> tableNos = new ArrayList<>();
        private final List<String> tableTitles = new ArrayList<>();
        private final List<String> tableTexts = new ArrayList<>();
        private final ArrayNode textRaw = objectMapper.createArrayNode();
        private final ArrayNode tableRaw = objectMapper.createArrayNode();
        private String definitionTableNo;
        private String requestTableNo;
        private String interfaceCode;
        private String url;
        private String httpMethod;

        private InterfaceAccumulator(int pageStart, String sectionNo, String sectionTitle, String sectionPath,
                                     JsonNode headingRaw) {
            this.pageStart = pageStart;
            this.pageEnd = pageStart;
            this.sectionNo = sectionNo;
            this.sectionTitle = sectionTitle;
            this.sectionPath = sectionPath;
            this.headingRaw = headingRaw;
        }

        private void appendText(String text, int pageNo, JsonNode raw) {
            texts.add(text);
            textRaw.add(raw);
            pageEnd = Math.max(pageEnd, pageNo);
        }

        private void appendTable(String tableNo, String tableTitle, String plainTable, String rawHtml,
                                 int pageNo, JsonNode raw) {
            if (tableNo != null) {
                tableNos.add(tableNo);
            }
            if (tableTitle != null) {
                tableTitles.add(tableTitle);
                if (tableTitle.contains("接口定义")) {
                    definitionTableNo = tableNo;
                }
                if (tableTitle.contains("请求报文格式")) {
                    requestTableNo = tableNo;
                }
            }
            tableTexts.add("## " + nullToEmpty(tableTitle) + "\n" + plainTable);

            ObjectNode tableRawNode = objectMapper.createObjectNode();
            tableRawNode.put("tableNo", nullToEmpty(tableNo));
            tableRawNode.put("tableTitle", nullToEmpty(tableTitle));
            tableRawNode.put("rawHtmlTable", rawHtml);
            tableRawNode.set("ocrBlock", raw);
            tableRaw.add(tableRawNode);

            interfaceCode = firstNonBlank(interfaceCode, extractInterfaceCode(plainTable));
            url = firstNonBlank(url, extractUrl(plainTable));
            httpMethod = firstNonBlank(httpMethod, extractHttpMethod(plainTable));
            pageEnd = Math.max(pageEnd, pageNo);
        }

        private boolean isEmpty() {
            return texts.isEmpty() && tableTexts.isEmpty();
        }

        private String buildContent() {
            StringBuilder sb = new StringBuilder();
            sb.append("# ").append(sectionNo).append(' ').append(sectionTitle).append('\n');
            sb.append("\n章节路径：").append(sectionPath).append('\n');
            if (interfaceCode != null) {
                sb.append("IPCType：").append(interfaceCode).append('\n');
            }
            if (url != null) {
                sb.append("URL：").append(url).append('\n');
            }
            if (httpMethod != null) {
                sb.append("HTTP 方法：").append(httpMethod).append('\n');
            }
            if (!texts.isEmpty()) {
                sb.append("\n## 业务说明\n").append(String.join("\n\n", texts)).append('\n');
            }
            if (!tableTexts.isEmpty()) {
                sb.append("\n## 接口与字段表\n").append(String.join("\n\n", tableTexts)).append('\n');
            }
            return sb.toString().trim();
        }

        private String joinedTableNos() {
            return tableNos.isEmpty() ? null : String.join(",", tableNos);
        }

        private String joinedTableTitles() {
            return tableTitles.isEmpty() ? null : String.join("; ", tableTitles);
        }

        private String firstNonBlank(String oldValue, String newValue) {
            return oldValue != null && !oldValue.isBlank() ? oldValue : newValue;
        }
    }
}
