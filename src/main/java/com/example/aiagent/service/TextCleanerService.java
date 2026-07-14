package com.example.aiagent.service;

import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

/**
 * 文本清洗服务。
 *
 * <h3>为什么需要清洗</h3>
 * Tika 解析出来的原始文本是"脏的"：
 *   - 多余空行（PDF 翻页产生）
 *   - 零宽字符、不可见控制字符
 *   - Windows/Mac 换行符混用（\r\n vs \n）
 *   - PDF 表格被压成连续的乱文本
 *   - Markdown 的 HTML 注释、YAML front matter
 *
 * 不清洗直接用会污染检索质量：
 *   - 切分时按段落切（\n\n），多余空行会让 chunk 切得太碎
 *   - Embedding 时特殊字符会引入噪声
 *
 * <h3>清洗策略（按优先级）</h3>
 * <ol>
 *   <li>去 BOM 头（UTF-8 文件开头的 \uFEFF）</li>
 *   <li>统一换行符（\r\n → \n）</li>
 *   <li>去除零宽字符、不可见控制字符（保留换行和制表符）</li>
 *   <li>压缩连续空行（3+ 个换行 → 2 个）</li>
 *   <li>去除行首行尾多余空格</li>
 *   <li>剥离 Markdown 的 YAML front matter（--- 标记的开头）</li>
 * </ol>
 */
@Slf4j
@Service
public class TextCleanerService {

    /**
     * 主清洗入口。
     *
     * @param rawText Tika 解析出的原始文本
     * @return 清洗后的文本
     */
    public String clean(String rawText) {
        if (rawText == null || rawText.isEmpty()) {
            return "";
        }

        String text = rawText;

        // 1. 去 BOM 头（UTF-8 文件可能以 \uFEFF 开头）
        if (text.startsWith("\uFEFF")) {
            text = text.substring(1);
        }

        // 2. 统一换行符（Windows \r\n → \n，老 Mac \r → \n）
        text = text.replace("\r\n", "\n").replace("\r", "\n");

        // 3. 去除不可见控制字符（保留 \n 换行 和 \t 制表符）
        // \p{Cntrl} 匹配所有控制字符，用负向断言排除我们要保留的
        text = text.replaceAll("[\\p{Cntrl}&&[^\\n\\t]]", "");

        // 4. 去除零宽字符（零宽空格 U+200B、零宽连字 U+200C/D、BOM 类 U+FEFF）
        text = text.replaceAll("[\\u200B\\u200C\\u200D\\uFEFF]", "");

        // 5. 剥离 Markdown YAML front matter
        // 形如：
        //   ---
        //   title: xxx
        //   date: 2024-01-01
        //   ---
        // 后面跟正文
        text = stripYamlFrontMatter(text);

        // 6. 去除行首行尾多余空格（但要保留缩进，所以只去尾部）
        // 行首缩进对代码块很重要，不能动；行尾空格没意义
        text = text.replaceAll(" +\\n", "\n");

        // 7. 压缩连续空行：3 个及以上换行 → 2 个（段落分隔）
        // 这样切分时 \n\n 就是干净的段落边界
        text = text.replaceAll("\\n{3,}", "\n\n");

        // 8. 去除首尾空白
        return text.trim();
    }

    /**
     * 剥离 Markdown 的 YAML front matter。
     *
     * front matter 长这样（在文档最开头）：
     *   ---
     *   title: 标题
     *   tags: [a, b]
     *   ---
     *   正文内容...
     *
     * 为什么要剥离：
     *   front matter 是元数据，不是正文内容。
     *   如果不剥离，切分时 front matter 会被当成正文，污染 chunk。
     *   元数据应该单独提取存到 metadata 字段。
     *
     * 注意：只在文档开头才剥离（避免误删正文里的分割线 ---）
     */
    private String stripYamlFrontMatter(String text) {
        // 文档必须以 --- 开头（前面可以有空白）
        String trimmed = text;
        // 找第一个 ---
        if (!trimmed.startsWith("---")) {
            return text;
        }
        // 找第二个 ---（front matter 的结束标记）
        int endIdx = trimmed.indexOf("\n---", 3);
        if (endIdx < 0) {
            return text;  // 没找到结束标记，不是 front matter，原样返回
        }
        // 跳过结束标记的 --- 和后面的换行
        int contentStart = endIdx + 4;
        if (contentStart < trimmed.length() && trimmed.charAt(contentStart) == '\n') {
            contentStart++;
        }
        log.debug("剥离 YAML front matter，长度 {}", contentStart);
        return trimmed.substring(contentStart).trim();
    }
}
