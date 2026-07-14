package com.example.aiagent.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Positive;

/**
 * 文档切分配置。
 *
 * 对应 application.yml 的 knowledge.split 节点。
 *
 * <h3>为什么把切分参数外置</h3>
 * 切分参数（chunk_size / overlap）需要根据实际效果反复调优：
 *   - 检索精度不够 → 减小 chunk_size
 *   - 上下文丢失 → 增大 chunk_size 或 overlap
 *   - 切得太碎 → 增大 chunk_size
 *
 * 写在代码里每次调整都要重新编译，放 yml 里改完重启即可。
 * 生产环境还能用配置中心（Nacos / Apollo）热更新。
 */
@Validated
@ConfigurationProperties(prefix = "knowledge.split")
public class SplitProperties {

    /**
     * 每个 chunk 的目标最大字符数。
     *
     * 经验值：
     *   300-500 字：中文场景的最佳平衡点
     *   太小（< 100）：上下文丢失，检索到的 chunk 答非所问
     *   太大（> 1000）：语义稀释，Embedding 精度下降
     *
     * 为什么不按 token 切：
     *   中文 1 字 ≈ 1-2 token，按字切和按 token 切差异不大
     *   按字切实现简单（Java 的 String.length() 就是字数）
     *   按 token 切要加载分词器，复杂度高
     */
    @Positive
    @Max(value = 5000, message = "chunk-size 不能超过 5000")
    private int chunkSize = 400;

    /**
     * 相邻 chunk 之间的重叠字符数。
     *
     * 为什么需要 overlap（面试必问）：
     *   没有 overlap：
     *     chunk1: "...年假天数根据工龄确定：工作满"
     *     chunk2: "1 年不满 5 年，年假 5 天..."
     *     → 关键信息被切断！检索到 chunk1 不知道具体天数
     *
     *   有 overlap（50 字）：
     *     chunk1: "...年假天数根据工龄确定：工作满 1 年不满 5 年，年假 5 天"
     *     chunk2: "工作满 1 年不满 5 年，年假 5 天；工作满 5 年..."
     *     → 关键信息在两个 chunk 中都出现，不会丢失
     *
     * 经验值：chunk_overlap = chunk_size 的 10%-20%
     *   400 字 chunk → overlap 40-80 字
     */
    @Positive
    @Max(value = 1000, message = "chunk-overlap 不能超过 1000")
    private int chunkOverlap = 60;

    /**
     * 递归切分的分隔符优先级（从高到低）。
     *
     * 中文场景的分隔符顺序：
     *   \n\n  段落分隔（最优先保持段落完整）
     *   \n    换行
     *   。    中文句号
     *   ！    感叹号
     *   ？    问号
     *   ；    分号
     *   ，    逗号
     *   ' '   空格
     *   ''    空字符串（兜底，按字符硬切）
     *
     * 这个顺序是 LangChain 的标准做法，企业项目直接用。
     */
    private String[] separators = {"\n\n", "\n", "。", "！", "？", "；", "，", " ", ""};

    // ========== getter / setter ==========

    public int getChunkSize() { return chunkSize; }
    public void setChunkSize(int chunkSize) { this.chunkSize = chunkSize; }

    public int getChunkOverlap() { return chunkOverlap; }
    public void setChunkOverlap(int chunkOverlap) { this.chunkOverlap = chunkOverlap; }

    public String[] getSeparators() { return separators; }
    public void setSeparators(String[] separators) { this.separators = separators; }
}
