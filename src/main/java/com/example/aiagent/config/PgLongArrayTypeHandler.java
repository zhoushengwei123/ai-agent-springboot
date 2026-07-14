package com.example.aiagent.config;

import org.apache.ibatis.type.BaseTypeHandler;
import org.apache.ibatis.type.JdbcType;
import org.apache.ibatis.type.MappedJdbcTypes;
import org.apache.ibatis.type.MappedTypes;

import java.sql.Array;
import java.sql.CallableStatement;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;

/**
 * PostgreSQL BIGINT[] 数组类型处理器（步骤 7 评测功能新增）。
 *
 * <h3>为什么需要这个类</h3>
 * 评测条目表的 {@code expected_chunk_ids} 是 PG 原生数组类型 {@code BIGINT[]}，
 * MyBatis-Plus 默认不认识这个类型，直接用 {@code Long[]} 插入会报：
 *   "column 'expected_chunk_ids' is of type bigint[] but expression is of type bytea"
 *
 * <h3>实现思路（和 {@link JsonbTypeHandler} 同一风格）</h3>
 * 写入时：用 {@code java.sql.Connection#createArrayOf("int8", ...)} 创建 SQL 数组，
 *         或用反射构造 PGobject（兼容性更好，不依赖 Connection 实现）。
 * 读取时：用 {@code ResultSet#getArray} 拿到 {@code java.sql.Array}，再转 {@code Long[]}。
 *
 * <h3>为什么不用 List 而用数组</h3>
 * 数组在 PG TypeHandler 里更直接（createArrayOf 接收 Object[]），
 * 业务层需要 List 时自己 {@code Arrays.asList()} 包一层即可。
 */
@MappedJdbcTypes(JdbcType.ARRAY)
@MappedTypes(Long[].class)
public class PgLongArrayTypeHandler extends BaseTypeHandler<Long[]> {

    @Override
    public void setNonNullParameter(PreparedStatement ps, int i, Long[] parameter, JdbcType jdbcType)
            throws SQLException {
        // 用 Connection.createArrayOf 创建 PG 数组。
        // type 名 "int8" 是 PG 对 BIGINT 的内部别名（int8 = 8字节整数 = bigint）。
        Array array = ps.getConnection().createArrayOf("int8", parameter);
        ps.setArray(i, array);
    }

    @Override
    public Long[] getNullableResult(ResultSet rs, String columnName) throws SQLException {
        return toLongArray(rs.getArray(columnName));
    }

    @Override
    public Long[] getNullableResult(ResultSet rs, int columnIndex) throws SQLException {
        return toLongArray(rs.getArray(columnIndex));
    }

    @Override
    public Long[] getNullableResult(CallableStatement cs, int columnIndex) throws SQLException {
        return toLongArray(cs.getArray(columnIndex));
    }

    /**
     * 把 java.sql.Array 转成 Long[]。
     * PG 返回的数组元素可能是 Long 也可能是 BigInteger/BigDecimal（看驱动版本），统一转 Long。
     */
    private Long[] toLongArray(Array array) throws SQLException {
        if (array == null) {
            return new Long[0];
        }
        Object raw = array.getArray();
        if (raw == null) {
            return new Long[0];
        }
        if (raw instanceof Long[]) {
            return (Long[]) raw;
        }
        if (raw instanceof Object[]) {
            Object[] objs = (Object[]) raw;
            Long[] result = new Long[objs.length];
            for (int i = 0; i < objs.length; i++) {
                Object o = objs[i];
                if (o == null) {
                    result[i] = null;
                } else if (o instanceof Number num) {
                    result[i] = num.longValue();
                } else {
                    result[i] = Long.parseLong(o.toString());
                }
            }
            return result;
        }
        return new Long[0];
    }
}
