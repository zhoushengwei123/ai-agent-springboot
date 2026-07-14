package com.example.aiagent.service;

import com.example.aiagent.config.SplitProperties;
import com.example.aiagent.dto.TextChunk;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;

/**
 * 递归字符切分器（RecursiveCharacterTextSplitter）。
 *
 * <h3>算法原理</h3>
 * 按一组分隔符的优先级递归切分：
 *   separators = ["\n\n", "\n", "。", "！", "？", "；", "，", " ", ""]
 *
 * 流程：
 *   1. 用第一个分隔符 "\n\n" 切文本
 *   2. 如果某段 > chunk_size，用下一个分隔符 "\n" 再切它
 *   3. 一直递归降级，直到每段 <= chunk_size
 *   4. 把相邻的小段合并成 chunk（带 overlap）
 *
 * <h3>为什么这样设计</h3>
 * - 优先在段落边界切（保持语义完整）
 * - 段落太长才退到句子级别
 * - 保证 chunk 语义尽可能完整
 *
 * <h3>企业实战要点</h3>
 * 这是 LangChain 的经典算法，几乎所有 RAG 框架都内置了这个切分器。
 * 面试被问"你们怎么切分文档"，答这个算法就是标准答案。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class RecursiveCharacterTextSplitter {

    private final SplitProperties splitProperties;

    /**
     * 切分文本。
     *
     * @param text 清洗后的纯文本
     * @return 切分后的 chunk 列表（带 index）
     */
    public List<TextChunk> split(String text) {
        int chunkSize = splitProperties.getChunkSize();
        int chunkOverlap = splitProperties.getChunkOverlap();
        String[] separators = splitProperties.getSeparators();

        log.info("开始切分：文本长度={}, chunkSize={}, overlap={}",
                text.length(), chunkSize, chunkOverlap);

        // 第 1 步：递归切分成小段（每段 <= chunkSize）
        List<String> segments = recursiveSplit(text, chunkSize, separators, 0);

        // 第 2 步：合并相邻小段 + 加 overlap
        List<String> merged = mergeSegments(segments, chunkSize, chunkOverlap);

        // 第 3 步：包装成 TextChunk，加 index
        List<TextChunk> chunks = new ArrayList<>();
        for (int i = 0; i < merged.size(); i++) {
            String content = merged.get(i).trim();
            if (!content.isEmpty()) {
                chunks.add(new TextChunk(content, chunks.size()));
            }
        }

        // 统计信息
        int minLen = chunks.stream().mapToInt(TextChunk::getCharCount).min().orElse(0);
        int maxLen = chunks.stream().mapToInt(TextChunk::getCharCount).max().orElse(0);
        double avgLen = chunks.stream().mapToInt(TextChunk::getCharCount).average().orElse(0);
        log.info("切分完成：{} 个 chunk，长度分布 min={} max={} avg={:.0f}",
                chunks.size(), minLen, maxLen, avgLen);

        return chunks;
    }

    /**
     * 递归切分核心算法。
     *
     * @param text       要切的文本
     * @param chunkSize  目标最大长度
     * @param separators 分隔符数组
     * @param sepIndex   当前使用的分隔符索引（从 0 开始）
     * @return 切分后的小段列表（每段 <= chunkSize）
     */
    private List<String> recursiveSplit(String text, int chunkSize, String[] separators, int sepIndex) {
        List<String> result = new ArrayList<>();

        // 文本已经 <= chunkSize，直接返回
        if (text.length() <= chunkSize) {
            result.add(text);
            return result;
        }

        // 所有分隔符都用完了，按字符硬切（兜底）
        if (sepIndex >= separators.length) {
            result.addAll(hardSplit(text, chunkSize));
            return result;
        }

        String separator = separators[sepIndex];

        // 用当前分隔符切
        String[] parts;
        if (separator.isEmpty()) {
            // 空字符串分隔符 = 按字符切
            parts = splitByChars(text, chunkSize);
        } else {
            parts = text.split(java.util.regex.Pattern.quote(separator), -1);
        }

        // 遍历切出来的每一段
        for (String part : parts) {
            if (part.isEmpty()) continue;

            if (part.length() <= chunkSize) {
                // 这段够小，直接收
                result.add(separator.isEmpty() ? part : separator + part);
            } else {
                // 这段还是太大，用下一个分隔符继续切（递归降级）
                result.addAll(recursiveSplit(part, chunkSize, separators, sepIndex + 1));
            }
        }

        return result;
    }

    /**
     * 合并相邻小段 + 加 overlap。
     *
     * <h3>合并的目的</h3>
     * 递归切分后，每段可能只有几十字（比如一个句子）。
     * 直接用这些小段做 chunk 太碎，需要合并相邻的段凑成接近 chunk_size。
     *
     * <h3>overlap 的实现</h3>
     * 合并时，前一个 chunk 的尾部 N 个字符会重复出现在下一个 chunk 的头部。
     * 这样关键信息即使被切断在边界，也会在两个 chunk 中都出现。
     *
     * @param segments    递归切分后的小段
     * @param chunkSize   每个 chunk 的目标最大长度
     * @param chunkOverlap 重叠字符数
     * @return 合并后的 chunk 列表
     */
    private List<String> mergeSegments(List<String> segments, int chunkSize, int chunkOverlap) {
        List<String> result = new ArrayList<>();
        if (segments.isEmpty()) return result;

        StringBuilder current = new StringBuilder();
        String overlapTail = "";  // 上一个 chunk 的尾部，作为下一个 chunk 的头部

        for (String segment : segments) {
            // 如果加上这段会超过 chunkSize，且当前 chunk 不为空 → 结算当前 chunk
            if (current.length() + segment.length() > chunkSize && current.length() > 0) {
                // 结算：保存当前 chunk
                String chunk = current.toString();
                result.add(chunk);

                // 保存尾部作为下一个 chunk 的 overlap
                overlapTail = chunk.length() > chunkOverlap ?
                        chunk.substring(chunk.length() - chunkOverlap) : chunk;

                // 开始新 chunk：头部加上 overlap
                current = new StringBuilder(overlapTail);
            }

            // 累加当前段
            current.append(segment);
        }

        // 处理最后一个 chunk
        if (current.length() > 0) {
            result.add(current.toString());
        }

        return result;
    }

    /**
     * 硬切（按字符数强制切分）。
     * 这是兜底方案——所有分隔符都切不动时（比如一串无标点的长文本），
     * 按 chunkSize 硬切。
     */
    private List<String> hardSplit(String text, int chunkSize) {
        List<String> result = new ArrayList<>();
        for (int i = 0; i < text.length(); i += chunkSize) {
            result.add(text.substring(i, Math.min(i + chunkSize, text.length())));
        }
        return result;
    }

    /**
     * 按字符数切（分隔符为空字符串时的处理）。
     * 和 hardSplit 类似，但每段稍微留一点余量。
     */
    private String[] splitByChars(String text, int chunkSize) {
        List<String> parts = new ArrayList<>();
        for (int i = 0; i < text.length(); i += chunkSize) {
            parts.add(text.substring(i, Math.min(i + chunkSize, text.length())));
        }
        return parts.toArray(new String[0]);
    }
}
