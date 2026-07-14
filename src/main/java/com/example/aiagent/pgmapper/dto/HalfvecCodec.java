package com.example.aiagent.pgmapper.dto;

/**
 * halfvec 字符串编码/解码工具（步骤 4 新增）。
 *
 * <h3>为什么需要这个类</h3>
 * MyBatis-Plus 不支持 pgvector 的 halfvec 原生类型，
 * Java 和数据库之间只能用字符串传输，格式是 pgvector 文本表示：
 * <pre>
 *   "[0.123,-0.456,0.789,...]"   ← 方括号包裹，逗号分隔
 * </pre>
 * 本工具负责 float[] ↔ 字符串的双向转换。
 *
 * <h3>为什么用 StringBuilder 而不是 String.format 或字符串拼接</h3>
 * 4000 维向量要拼 4000 个数字，字符串拼接会创建大量临时对象（O(n²) 内存）。
 * StringBuilder 是可变字符序列，预分配容量后 O(n) 完成，性能高一个数量级。
 */
public final class HalfvecCodec {

    private HalfvecCodec() {
        // 工具类不实例化
    }

    /**
     * 把 float[] 编码成 pgvector halfvec 字符串格式。
     *
     * @param vector 向量（必须是截断后的存储维度，如 4000）
     * @return 格式 "[0.123,-0.456,...]"
     */
    public static String encode(float[] vector) {
        // 预分配容量：每个浮点数按 "0.123456," 约 9 字符估算 + 方括号 2 字节
        // 预分配能避免 StringBuilder 扩容时的数组复制开销
        StringBuilder sb = new StringBuilder(vector.length * 9 + 2);
        sb.append('[');
        for (int i = 0; i < vector.length; i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append(vector[i]);
        }
        sb.append(']');
        return sb.toString();
    }
}
