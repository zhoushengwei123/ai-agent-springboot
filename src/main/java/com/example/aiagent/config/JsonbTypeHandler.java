package com.example.aiagent.config;

import org.apache.ibatis.type.BaseTypeHandler;
import org.apache.ibatis.type.JdbcType;
import org.apache.ibatis.type.MappedJdbcTypes;
import org.apache.ibatis.type.MappedTypes;

import java.sql.CallableStatement;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;

/**
 * PostgreSQL JSONB 类型处理器。
 *
 * <h3>为什么需要这个类</h3>
 * PostgreSQL 的 jsonb 列类型检查很严格，不接受普通 String。
 * 直接用 MyBatis 插入会报：
 *   "column 'metadata' is of type jsonb but expression is of type character varying"
 *
 * <h3>实现思路</h3>
 * 用反射创建 org.postgresql.util.PGobject（避免编译期依赖 PG 驱动，
 * 因为 postgresql 驱动是 runtime scope，编译期不可见）。
 * 这种反射写法在企业项目里很常见——把可选依赖隔离在 runtime。
 */
@MappedJdbcTypes(JdbcType.OTHER)
@MappedTypes(String.class)
public class JsonbTypeHandler extends BaseTypeHandler<String> {

    @Override
    public void setNonNullParameter(PreparedStatement ps, int i, String parameter, JdbcType jdbcType)
            throws SQLException {
        try {
            // 反射创建 PGobject，避免编译期依赖
            Class<?> pgObjectClass = Class.forName("org.postgresql.util.PGobject");
            Object pgObject = pgObjectClass.getDeclaredConstructor().newInstance();
            pgObjectClass.getMethod("setType", String.class).invoke(pgObject, "jsonb");
            pgObjectClass.getMethod("setValue", String.class).invoke(pgObject, parameter);
            ps.setObject(i, pgObject);
        } catch (ReflectiveOperationException e) {
            // PG 驱动不在时降级为普通字符串（让其他数据库也能用这个 TypeHandler）
            ps.setObject(i, parameter, Types.OTHER);
        }
    }

    @Override
    public String getNullableResult(ResultSet rs, String columnName) throws SQLException {
        return rs.getString(columnName);
    }

    @Override
    public String getNullableResult(ResultSet rs, int columnIndex) throws SQLException {
        return rs.getString(columnIndex);
    }

    @Override
    public String getNullableResult(CallableStatement cs, int columnIndex) throws SQLException {
        return cs.getString(columnIndex);
    }
}
